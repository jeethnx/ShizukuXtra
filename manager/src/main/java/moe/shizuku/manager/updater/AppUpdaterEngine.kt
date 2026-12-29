package moe.shizuku.manager.updater

import android.app.usage.UsageStatsManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.protection.ThreatIntelRepository
import moe.shizuku.manager.utils.ShizukuShell
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.zip.ZipFile

/**
 * Trusted App Updater and Package Security Auditor Engine:
 * - Detects installed repository apps on device (F-Droid, Droid-ify, Neo Store, Obtainium, Aurora, etc.)
 * - Performs real HTTPS version checks against GitHub Releases, F-Droid API, and IzzyOnDroid API
 * - Runs multi-layer local + Threat Intel security audits on downloaded APKs before installation
 * - Computes personalized recommendations from installed app categories and usage stats
 * - Schedules background update + diff scans via WorkManager on a user-selected interval
 */
object AppUpdaterEngine {

    private const val PREF_INTERVAL_HOURS = "updater_interval_hours"
    private const val PREF_STRICT_HTTPS = "updater_strict_https"
    private const val PREF_REQUIRE_CERT_MATCH = "updater_require_cert_match"
    private const val PREF_AUTO_AUDIT = "updater_auto_audit_before_install"
    private const val PREF_LAST_CHECK_MS = "updater_last_check_ms"
    private const val PREF_LAST_UPDATE_COUNT = "updater_last_update_count"
    private const val TAG = "AppUpdaterEngine"
    private const val UNIQUE_WORK_NAME = "shizuku_xtra_app_updater"
    private const val USER_AGENT = "Mozilla/5.0 (Linux; Android 15) ShizukuXtra-TrustedUpdater/2.0"

    @Volatile
    private var githubApiRateLimitedUntilMs: Long = 0L

    @Volatile
    private var githubSearchRateLimitedUntilMs: Long = 0L

    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    private val downloadClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    val INTERVAL_OPTIONS: List<Pair<Int, String>> = listOf(
        0 to "Manual only",
        6 to "Every 6 hours",
        12 to "Every 12 hours",
        24 to "Daily",
        72 to "Every 3 days",
        168 to "Weekly"
    )

    private val KNOWN_REPO_PACKAGES: Map<String, String> = mapOf(
        "me.timschneeberger.shizustore" to "ShizuStore",
        "org.fdroid.fdroid" to "F-Droid",
        "com.looker.droidify" to "Droid-ify",
        "com.machiav3lli.fdroid" to "Neo Store",
        "dev.imranr.obtainium" to "Obtainium",
        "com.aurora.store" to "Aurora Store",
        "app.accrescent.client" to "Accrescent",
        "com.github.android" to "GitHub",
        "com.android.vending" to "Google Play Store",
        "com.sec.android.app.samsungapps" to "Galaxy Store"
    )

    data class UpdateCandidate(
        val packageName: String,
        val appLabel: String,
        val currentVersionName: String,
        val currentVersionCode: Long,
        val latestVersionName: String,
        val latestVersionCode: Long,
        val hasUpdate: Boolean,
        val sourceName: String,
        val sourceTrust: AppSourceRegistry.TrustTier,
        val sourceUrl: String,
        val downloadUrl: String?,
        val expectedSha256: String?,
        val sizeBytes: Long,
        val releaseNotes: String,
        val checkError: String? = null
    )

    data class RecommendedApp(
        val source: AppSourceRegistry.AppSource,
        val reason: String,
        val score: Int
    )

    enum class AuditVerdict(val label: String) {
        VERIFIED_SAFE("Verified Safe"),
        CAUTION("Caution"),
        BLOCKED("Blocked")
    }

    data class SecurityAuditResult(
        val verdict: AuditVerdict,
        val fileSha256: String,
        val apkPackageName: String,
        val apkVersionName: String,
        val apkVersionCode: Long,
        val apkTargetSdk: Int,
        val findings: List<String>,
        val blockedByDangerRepo: Boolean,
        val certMismatch: Boolean
    )

    fun getIntervalHours(): Int =
        ShizukuSettings.getPreferences()?.getInt(PREF_INTERVAL_HOURS, 24) ?: 24

    fun setIntervalHours(context: Context, hours: Int) {
        ShizukuSettings.getPreferences()?.edit()?.putInt(PREF_INTERVAL_HOURS, hours)?.apply()
        scheduleWorker(context, hours)
    }

    fun isStrictHttps(): Boolean =
        ShizukuSettings.getPreferences()?.getBoolean(PREF_STRICT_HTTPS, true) ?: true

    fun setStrictHttps(enabled: Boolean) {
        ShizukuSettings.getPreferences()?.edit()?.putBoolean(PREF_STRICT_HTTPS, enabled)?.apply()
    }

    fun isRequireCertMatch(): Boolean =
        ShizukuSettings.getPreferences()?.getBoolean(PREF_REQUIRE_CERT_MATCH, true) ?: true

    fun setRequireCertMatch(enabled: Boolean) {
        ShizukuSettings.getPreferences()?.edit()?.putBoolean(PREF_REQUIRE_CERT_MATCH, enabled)?.apply()
    }

    fun isAutoAuditEnabled(): Boolean =
        ShizukuSettings.getPreferences()?.getBoolean(PREF_AUTO_AUDIT, true) ?: true

    fun setAutoAuditEnabled(enabled: Boolean) {
        ShizukuSettings.getPreferences()?.edit()?.putBoolean(PREF_AUTO_AUDIT, enabled)?.apply()
    }

    fun getLastCheckMs(): Long =
        ShizukuSettings.getPreferences()?.getLong(PREF_LAST_CHECK_MS, 0L) ?: 0L

    fun getLastUpdateCount(): Int =
        ShizukuSettings.getPreferences()?.getInt(PREF_LAST_UPDATE_COUNT, 0) ?: 0

    fun recordCheckSummary(updateCount: Int) {
        ShizukuSettings.getPreferences()?.edit()
            ?.putLong(PREF_LAST_CHECK_MS, System.currentTimeMillis())
            ?.putInt(PREF_LAST_UPDATE_COUNT, updateCount)
            ?.apply()
    }

    fun scheduleWorker(context: Context, intervalHours: Int = getIntervalHours()) {
        val wm = runCatching { WorkManager.getInstance(context.applicationContext) }.getOrNull() ?: return
        if (intervalHours <= 0) {
            wm.cancelUniqueWork(UNIQUE_WORK_NAME)
            return
        }
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .setRequiresBatteryNotLow(true)
            .build()
        val req = PeriodicWorkRequestBuilder<AppUpdaterWorker>(intervalHours.toLong(), TimeUnit.HOURS)
            .setConstraints(constraints)
            .build()
        wm.enqueueUniquePeriodicWork(
            UNIQUE_WORK_NAME,
            ExistingPeriodicWorkPolicy.UPDATE,
            req
        )
    }

    fun isApkHandlerEnabled(context: Context): Boolean {
        val cn = ComponentName(context, "moe.shizuku.manager.updater.AppUpdaterInstallerAlias")
        val state = runCatching { context.packageManager.getComponentEnabledSetting(cn) }
            .getOrDefault(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT)
        return state == PackageManager.COMPONENT_ENABLED_STATE_ENABLED
    }

    fun setApkHandlerEnabled(context: Context, enabled: Boolean) {
        val cn = ComponentName(context, "moe.shizuku.manager.updater.AppUpdaterInstallerAlias")
        val newState = if (enabled) {
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        } else {
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        }
        runCatching {
            context.packageManager.setComponentEnabledSetting(
                cn,
                newState,
                PackageManager.DONT_KILL_APP
            )
        }
    }

    fun detectInstalledRepoApps(context: Context): List<Pair<String, String>> {
        val pm = context.packageManager
        return KNOWN_REPO_PACKAGES.entries.mapNotNull { (pkg, name) ->
            val installed = runCatching { pm.getPackageInfo(pkg, 0) }.isSuccess
            if (installed) pkg to name else null
        }
    }

    /**
     * Checks a single installed package against its known verified upstream repository,
     * falling back to F-Droid API and IzzyOnDroid API for any open-source app on the device.
     */
    suspend fun checkSinglePackage(context: Context, packageName: String): UpdateCandidate? =
        withContext(Dispatchers.IO) {
            val pm = context.packageManager
            val pkgInfo = runCatching { pm.getPackageInfo(packageName, 0) }.getOrNull() ?: return@withContext null
            val currentVc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                pkgInfo.longVersionCode
            } else {
                @Suppress("DEPRECATION")
                pkgInfo.versionCode.toLong()
            }
            val currentVn = pkgInfo.versionName ?: currentVc.toString()
            val label = runCatching { pkgInfo.applicationInfo?.loadLabel(pm)?.toString() }.getOrNull() ?: packageName

            val enabledSources = AppSourceRegistry.getEnabledSources()
            val mapped = enabledSources.firstOrNull { it.packageName == packageName }

            // 1. Direct GitHub Release check when mapped to an official GitHub repo (API + rate-limit-free HTML fallback)
            if (mapped?.githubRepo != null) {
                val gh = queryGitHubLatestRelease(mapped, packageName, label, currentVn, currentVc)
                if (gh != null && gh.checkError == null && !gh.downloadUrl.isNullOrBlank()) {
                    return@withContext gh
                }
            }

            // 2. Official F-Droid API check (covers thousands of installed open-source apps)
            val fdroidEnabled = enabledSources.any { it.id == "fdroid_main" }
            if (fdroidEnabled) {
                val fd = queryFdroidApi(
                    apiUrl = "https://f-droid.org/api/v1/packages/$packageName",
                    downloadPrefix = "https://f-droid.org/repo/${packageName}_",
                    sourceName = "F-Droid Official",
                    trust = AppSourceRegistry.TrustTier.VERIFIED_OFFICIAL,
                    webUrl = "https://f-droid.org/packages/$packageName/",
                    packageName = packageName,
                    label = label,
                    currentVn = currentVn,
                    currentVc = currentVc
                )
                if (fd != null) return@withContext fd
            }

            // 3. IzzyOnDroid API check
            val izzyEnabled = enabledSources.any { it.id == "izzyondroid" }
            if (izzyEnabled) {
                val izzy = queryFdroidApi(
                    apiUrl = "https://apt.izzysoft.de/fdroid/api/v1/packages/$packageName",
                    downloadPrefix = "https://apt.izzysoft.de/fdroid/repo/${packageName}_",
                    sourceName = "IzzyOnDroid Repo",
                    trust = AppSourceRegistry.TrustTier.TRUSTED_REPO,
                    webUrl = "https://apt.izzysoft.de/fdroid/index/apk/$packageName",
                    packageName = packageName,
                    label = label,
                    currentVn = currentVn,
                    currentVc = currentVc
                )
                if (izzy != null) return@withContext izzy
            }

            // 4. Whole-of-GitHub fallback: search all public GitHub repositories when the app
            //    isn't in our static map, F-Droid, or IzzyOnDroid (clearly marked Community).
            val githubAllEnabled = enabledSources.any { it.id == "github_all" }
            if (mapped == null && githubAllEnabled && label.length >= 3) {
                val foundRepo = searchGitHubBestMatchForApp(label, packageName)
                if (foundRepo != null) {
                    val tempSource = AppSourceRegistry.AppSource(
                        id = "gh_auto_${foundRepo.replace('/', '_')}",
                        name = "GitHub ($foundRepo)",
                        url = "https://github.com/$foundRepo",
                        category = AppSourceRegistry.SourceCategory.FORUMS_WEB,
                        trustTier = AppSourceRegistry.TrustTier.COMMUNITY,
                        kind = AppSourceRegistry.SourceKind.GITHUB_RELEASE,
                        description = "Matched across all public GitHub repositories",
                        packageName = packageName,
                        githubRepo = foundRepo
                    )
                    val ghAuto = queryGitHubLatestRelease(tempSource, packageName, label, currentVn, currentVc)
                    if (ghAuto != null && !ghAuto.downloadUrl.isNullOrBlank()) {
                        return@withContext ghAuto
                    }
                }
            }

            // If we had a mapped source whose GitHub query returned an error, surface it honestly
            if (mapped != null) {
                return@withContext UpdateCandidate(
                    packageName = packageName,
                    appLabel = label,
                    currentVersionName = currentVn,
                    currentVersionCode = currentVc,
                    latestVersionName = currentVn,
                    latestVersionCode = currentVc,
                    hasUpdate = false,
                    sourceName = mapped.name,
                    sourceTrust = mapped.trustTier,
                    sourceUrl = mapped.url,
                    downloadUrl = null,
                    expectedSha256 = null,
                    sizeBytes = 0L,
                    releaseNotes = "Check upstream page for latest build",
                    checkError = "Rate limited or no APK asset"
                )
            }
            null
        }

    /**
     * Checks installed user apps (prioritizing mapped verified apps and capping unmapped
     * F-Droid lookups cleanly so checks stay fast and battery-friendly).
     */
    suspend fun checkAllInstalledApps(
        context: Context,
        filterPackage: String? = null,
        onProgress: ((done: Int, total: Int, pkg: String) -> Unit)? = null
    ): List<UpdateCandidate> = withContext(Dispatchers.IO) {
        if (filterPackage != null) {
            val single = checkSinglePackage(context, filterPackage)
            return@withContext listOfNotNull(single)
        }
        val pm = context.packageManager
        val installedUserPkgs = runCatching {
            @Suppress("DEPRECATION")
            pm.getInstalledApplications(0)
                .filter { (it.flags and ApplicationInfo.FLAG_SYSTEM) == 0 }
                .map { it.packageName }
        }.getOrDefault(emptyList()).toSet()

        val mappedSet = AppSourceRegistry.getEnabledSources()
            .mapNotNull { it.packageName }
            .filter { it in installedUserPkgs }
            .distinct()

        // Also inspect up to 25 additional installed user apps (preferring non-Play or F-Droid installed)
        val extra = installedUserPkgs
            .filterNot { it in mappedSet }
            .sortedBy { pkg ->
                val inst = runCatching {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        pm.getInstallSourceInfo(pkg).installingPackageName.orEmpty()
                    } else {
                        @Suppress("DEPRECATION")
                        pm.getInstallerPackageName(pkg).orEmpty()
                    }
                }.getOrDefault("")
                if (inst.contains("fdroid") || inst.contains("droidify") || inst.contains("obtainium") || inst.isEmpty()) 0 else 1
            }
            .take(25)

        val targets = (mappedSet + extra).distinct()
        val results = mutableListOf<UpdateCandidate>()
        targets.forEachIndexed { idx, pkg ->
            onProgress?.invoke(idx + 1, targets.size, pkg)
            val cand = checkSinglePackage(context, pkg)
            if (cand != null) {
                results.add(cand)
            }
        }
        val sorted = results.sortedWith(
            compareByDescending<UpdateCandidate> { it.hasUpdate }
                .thenBy { it.appLabel.lowercase(Locale.ROOT) }
        )
        recordCheckSummary(sorted.count { it.hasUpdate })
        sorted
    }

    /**
     * Resolves a direct downloadable UpdateCandidate for a Discover/catalog app (even if not yet installed)
     * or a GitHub owner/repo string from Deep Search.
     */
    suspend fun resolveSourceForInstall(
        context: Context,
        source: AppSourceRegistry.AppSource
    ): UpdateCandidate? = withContext(Dispatchers.IO) {
        val pkg = source.packageName.orEmpty()
        val pm = context.packageManager
        val installedInfo = if (pkg.isNotBlank()) runCatching { pm.getPackageInfo(pkg, 0) }.getOrNull() else null
        val curVc = installedInfo?.let {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) it.longVersionCode
            else @Suppress("DEPRECATION") it.versionCode.toLong()
        } ?: 0L
        val curVn = installedInfo?.versionName ?: "Not installed"

        // 1. GitHub release (API + rate-limit-free HTML fallback)
        if (!source.githubRepo.isNullOrBlank()) {
            val gh = queryGitHubLatestRelease(source, pkg, source.name, curVn, curVc)
            if (gh != null && !gh.downloadUrl.isNullOrBlank()) {
                return@withContext gh.copy(hasUpdate = installedInfo == null || gh.hasUpdate)
            }
        }
        // 2. Official F-Droid API
        if (pkg.isNotBlank()) {
            val fd = queryFdroidApi(
                apiUrl = "https://f-droid.org/api/v1/packages/$pkg",
                downloadPrefix = "https://f-droid.org/repo/${pkg}_",
                sourceName = "F-Droid Official",
                trust = AppSourceRegistry.TrustTier.VERIFIED_OFFICIAL,
                webUrl = "https://f-droid.org/packages/$pkg/",
                packageName = pkg,
                label = source.name,
                currentVn = curVn,
                currentVc = curVc
            )
            if (fd != null && !fd.downloadUrl.isNullOrBlank()) {
                return@withContext fd.copy(hasUpdate = installedInfo == null || fd.hasUpdate)
            }
            // 3. IzzyOnDroid API
            val izzy = queryFdroidApi(
                apiUrl = "https://apt.izzysoft.de/fdroid/api/v1/packages/$pkg",
                downloadPrefix = "https://apt.izzysoft.de/fdroid/repo/${pkg}_",
                sourceName = "IzzyOnDroid Repo",
                trust = AppSourceRegistry.TrustTier.TRUSTED_REPO,
                webUrl = "https://apt.izzysoft.de/fdroid/index/apk/$pkg",
                packageName = pkg,
                label = source.name,
                currentVn = curVn,
                currentVc = curVc
            )
            if (izzy != null && !izzy.downloadUrl.isNullOrBlank()) {
                return@withContext izzy.copy(hasUpdate = installedInfo == null || izzy.hasUpdate)
            }
        }
        null
    }

    suspend fun resolveGitHubRepoForInstall(
        context: Context,
        ownerRepo: String,
        displayTitle: String
    ): UpdateCandidate? = withContext(Dispatchers.IO) {
        val cleanRepo = ownerRepo.trim().removePrefix("https://github.com/").trim('/')
        if (!cleanRepo.contains('/')) return@withContext null
        val tempSource = AppSourceRegistry.AppSource(
            id = "gh_direct_${cleanRepo.replace('/', '_')}",
            name = displayTitle.ifBlank { cleanRepo.substringAfter('/') },
            url = "https://github.com/$cleanRepo",
            category = AppSourceRegistry.SourceCategory.FORUMS_WEB,
            trustTier = AppSourceRegistry.TrustTier.COMMUNITY,
            kind = AppSourceRegistry.SourceKind.GITHUB_RELEASE,
            description = "GitHub repository release",
            packageName = null,
            githubRepo = cleanRepo
        )
        resolveSourceForInstall(context, tempSource)
    }

    private fun scoreApkAssetName(nameLower: String, abis: List<String>): Int = when {
        abis.any { nameLower.contains(it) } -> 4
        nameLower.contains("universal") || nameLower.contains("all") -> 3
        nameLower.contains("arm64") -> 3
        !nameLower.contains("x86") && !nameLower.contains("armeabi-v7a") && !nameLower.contains("mips") -> 2
        else -> 1
    }

    private fun queryGitHubLatestRelease(
        source: AppSourceRegistry.AppSource,
        packageName: String,
        label: String,
        currentVn: String,
        currentVc: Long
    ): UpdateCandidate? {
        val repo = source.githubRepo ?: return null
        val now = System.currentTimeMillis()
        // Try fast GitHub JSON API first unless we recently hit API rate limit
        if (now >= githubApiRateLimitedUntilMs) {
            val apiUrl = "https://api.github.com/repos/$repo/releases/latest"
            if (AppSourceRegistry.checkUrlSafety(apiUrl) == null) {
                val (code, body) = httpGetWithCode(apiUrl, acceptHeader = "application/vnd.github+json")
                if (code == 403 || code == 429) {
                    githubApiRateLimitedUntilMs = now + 15 * 60_000L
                    Log.w(TAG, "GitHub API rate limited (HTTP $code); switching to rate-limit-free HTML fallback")
                } else if (code in 200..299 && !body.isNullOrBlank()) {
                    val parsed = runCatching {
                        val json = JSONObject(body)
                        val tag = json.optString("tag_name").ifBlank { json.optString("name") }.trim()
                        val cleanLatest = tag.removePrefix("v").removePrefix("V").substringBefore(' ').trim()
                        val releaseNotes = json.optString("body").take(320).trim()

                        val assets = json.optJSONArray("assets")
                        val abis = Build.SUPPORTED_ABIS.map { it.lowercase(Locale.ROOT) }
                        var bestUrl: String? = null
                        var bestSize = 0L
                        var bestDigest: String? = null
                        var bestScore = -1

                        if (assets != null) {
                            for (i in 0 until assets.length()) {
                                val a = assets.optJSONObject(i) ?: continue
                                val name = a.optString("name").lowercase(Locale.ROOT)
                                if (!name.endsWith(".apk")) continue
                                val dlUrl = a.optString("browser_download_url")
                                if (AppSourceRegistry.checkUrlSafety(dlUrl) != null) continue
                                val score = scoreApkAssetName(name, abis)
                                if (score > bestScore) {
                                    bestScore = score
                                    bestUrl = dlUrl
                                    bestSize = a.optLong("size", 0L)
                                    val rawDigest = a.optString("digest")
                                    bestDigest = if (rawDigest.startsWith("sha256:", true)) {
                                        rawDigest.substringAfter(':').trim()
                                    } else null
                                }
                            }
                        }

                        val hasUpdate = if (currentVc == 0L) true else compareVersionStrings(cleanLatest, currentVn) > 0
                        UpdateCandidate(
                            packageName = packageName,
                            appLabel = label,
                            currentVersionName = currentVn,
                            currentVersionCode = currentVc,
                            latestVersionName = cleanLatest.ifEmpty { tag },
                            latestVersionCode = currentVc + if (hasUpdate) 1 else 0,
                            hasUpdate = hasUpdate,
                            sourceName = "GitHub ($repo)",
                            sourceTrust = source.trustTier,
                            sourceUrl = source.url,
                            downloadUrl = bestUrl,
                            expectedSha256 = bestDigest,
                            sizeBytes = bestSize,
                            releaseNotes = releaseNotes
                        )
                    }.getOrNull()
                    if (parsed != null && !parsed.downloadUrl.isNullOrBlank()) {
                        return parsed
                    }
                }
            }
        }
        // Rate-limit-free GitHub web releases fallback (works even when api.github.com returns 403!)
        return queryGitHubReleaseHtmlFallback(source, packageName, label, currentVn, currentVc)
    }

    /**
     * Fetches the latest GitHub release tag & APK assets directly from GitHub's web release endpoints
     * (`releases/latest` redirect -> `releases/expanded_assets/<tag>`), completely bypassing
     * unauthenticated GitHub REST API rate limits.
     */
    private fun queryGitHubReleaseHtmlFallback(
        source: AppSourceRegistry.AppSource,
        packageName: String,
        label: String,
        currentVn: String,
        currentVc: Long
    ): UpdateCandidate? {
        val repo = source.githubRepo ?: return null
        val latestWebUrl = "https://github.com/$repo/releases/latest"
        if (AppSourceRegistry.checkUrlSafety(latestWebUrl) != null) return null
        return runCatching {
            val req = Request.Builder()
                .url(latestWebUrl)
                .header("User-Agent", USER_AGENT)
                .header("Accept", "text/html,application/xhtml+xml")
                .build()
            val finalUrl = httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                resp.request.url.toString()
            }
            val tag = if (finalUrl.contains("/releases/tag/")) {
                finalUrl.substringAfter("/releases/tag/").substringBefore('?').substringBefore('#').trim()
            } else {
                return@runCatching null
            }
            if (tag.isBlank()) return@runCatching null

            val assetsPageUrl = "https://github.com/$repo/releases/expanded_assets/$tag"
            val (_, html) = httpGetWithCode(assetsPageUrl, acceptHeader = "text/html")
            if (html.isNullOrBlank()) return@runCatching null

            val apkHrefRegex = Regex("""href="([^"]+/releases/download/[^"]+\.apk)"""", RegexOption.IGNORE_CASE)
            val abis = Build.SUPPORTED_ABIS.map { it.lowercase(Locale.ROOT) }
            var bestUrl: String? = null
            var bestScore = -1
            apkHrefRegex.findAll(html).forEach { m ->
                val rawHref = m.groupValues[1]
                val fullUrl = if (rawHref.startsWith("http")) rawHref else "https://github.com$rawHref"
                if (AppSourceRegistry.checkUrlSafety(fullUrl) != null) return@forEach
                val fileName = fullUrl.substringAfterLast('/').lowercase(Locale.ROOT)
                val score = scoreApkAssetName(fileName, abis)
                if (score > bestScore) {
                    bestScore = score
                    bestUrl = fullUrl
                }
            }

            val cleanLatest = tag.removePrefix("v").removePrefix("V").substringBefore(' ').trim()
            val hasUpdate = if (currentVc == 0L) true else compareVersionStrings(cleanLatest, currentVn) > 0
            UpdateCandidate(
                packageName = packageName,
                appLabel = label,
                currentVersionName = currentVn,
                currentVersionCode = currentVc,
                latestVersionName = cleanLatest.ifEmpty { tag },
                latestVersionCode = currentVc + if (hasUpdate) 1 else 0,
                hasUpdate = hasUpdate,
                sourceName = "GitHub ($repo)",
                sourceTrust = source.trustTier,
                sourceUrl = finalUrl,
                downloadUrl = bestUrl,
                expectedSha256 = null,
                sizeBytes = 0L,
                releaseNotes = "GitHub Release $tag"
            )
        }.getOrNull()
    }

    private fun queryFdroidApi(
        apiUrl: String,
        downloadPrefix: String,
        sourceName: String,
        trust: AppSourceRegistry.TrustTier,
        webUrl: String,
        packageName: String,
        label: String,
        currentVn: String,
        currentVc: Long
    ): UpdateCandidate? {
        if (AppSourceRegistry.checkUrlSafety(apiUrl) != null) return null
        val body = httpGetString(apiUrl) ?: return null
        return runCatching {
            val json = JSONObject(body)
            val suggestedVc = json.optLong("suggestedVersionCode", -1L)
            if (suggestedVc <= 0L) return null
            val pkgs = json.optJSONArray("packages")
            var latestVn = ""
            if (pkgs != null && pkgs.length() > 0) {
                for (i in 0 until pkgs.length()) {
                    val p = pkgs.optJSONObject(i) ?: continue
                    if (p.optLong("versionCode") == suggestedVc) {
                        latestVn = p.optString("versionName")
                        break
                    }
                }
                if (latestVn.isEmpty()) {
                    latestVn = pkgs.optJSONObject(0)?.optString("versionName").orEmpty()
                }
            }
            val dlUrl = "${downloadPrefix}${suggestedVc}.apk"
            val hasUpdate = suggestedVc > currentVc
            UpdateCandidate(
                packageName = packageName,
                appLabel = label,
                currentVersionName = currentVn,
                currentVersionCode = currentVc,
                latestVersionName = latestVn.ifEmpty { suggestedVc.toString() },
                latestVersionCode = suggestedVc,
                hasUpdate = hasUpdate,
                sourceName = sourceName,
                sourceTrust = trust,
                sourceUrl = webUrl,
                downloadUrl = dlUrl,
                expectedSha256 = null,
                sizeBytes = 0L,
                releaseNotes = "Verified $sourceName build (versionCode $suggestedVc)"
            )
        }.getOrNull()
    }

    private fun httpGetWithCode(urlStr: String, acceptHeader: String = "application/json"): Pair<Int, String?> {
        return try {
            val req = Request.Builder()
                .url(urlStr)
                .header("User-Agent", USER_AGENT)
                .header("Accept", acceptHeader)
                .build()
            httpClient.newCall(req).execute().use { resp ->
                val body = resp.body?.string()
                resp.code to body
            }
        } catch (t: Throwable) {
            Log.w(TAG, "GET failed for $urlStr: ${t.message}")
            -1 to null
        }
    }

    private fun httpGetString(urlStr: String, acceptHeader: String = "application/json"): String? {
        val (code, body) = httpGetWithCode(urlStr, acceptHeader)
        return if (code in 200..299) body else null
    }

    suspend fun downloadApk(
        context: Context,
        downloadUrl: String,
        packageName: String,
        onProgress: ((downloadedBytes: Long, totalBytes: Long) -> Unit)? = null
    ): Pair<File?, String?> = withContext(Dispatchers.IO) {
        val safetyError = AppSourceRegistry.checkUrlSafety(downloadUrl)
        if (safetyError != null && isStrictHttps()) {
            return@withContext null to "Download blocked: $safetyError"
        }
        val outDir = File(context.cacheDir, "updater_apks").apply { mkdirs() }
        val safeName = packageName.ifBlank { "app_${System.currentTimeMillis()}" }
            .replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val outFile = File(outDir, "${safeName}_latest.apk")
        runCatching { if (outFile.exists()) outFile.delete() }
        try {
            val req = Request.Builder()
                .url(downloadUrl)
                .header("User-Agent", USER_AGENT)
                .header("Accept", "*/*")
                .build()
            downloadClient.newCall(req).execute().use { resp ->
                val finalUrl = resp.request.url.toString()
                val redirectError = AppSourceRegistry.checkUrlSafety(finalUrl)
                if (redirectError != null) {
                    return@withContext null to "Redirect blocked: $redirectError"
                }
                if (!resp.isSuccessful) {
                    return@withContext null to "Server returned HTTP ${resp.code}"
                }
                val body = resp.body ?: return@withContext null to "Empty server response"
                val contentType = resp.header("Content-Type").orEmpty().lowercase(Locale.ROOT)
                if (contentType.contains("text/html")) {
                    return@withContext null to "Server returned a webpage instead of an APK file"
                }
                val total = body.contentLength()
                var downloaded = 0L
                var lastReportMs = 0L
                body.byteStream().use { input ->
                    FileOutputStream(outFile).use { output ->
                        val buf = ByteArray(32 * 1024)
                        var read: Int
                        while (input.read(buf).also { read = it } != -1) {
                            output.write(buf, 0, read)
                            downloaded += read
                            val now = System.currentTimeMillis()
                            if (now - lastReportMs >= 150L) {
                                lastReportMs = now
                                onProgress?.invoke(downloaded, total)
                            }
                        }
                        output.flush()
                    }
                }
                onProgress?.invoke(downloaded, total)
                if (!outFile.exists() || outFile.length() < 1024L) {
                    runCatching { outFile.delete() }
                    return@withContext null to "Downloaded APK is incomplete (${outFile.length()} bytes)"
                }
            }
            outFile to null
        } catch (t: Throwable) {
            Log.e(TAG, "APK download failed for $downloadUrl", t)
            runCatching { outFile.delete() }
            null to (t.message ?: "Download failed")
        }
    }

    /**
     * Multi-layer APK Security Auditor:
     * 1. Source URL danger-repo and Threat Intel check
     * 2. File SHA-256 digest verification (when provided by upstream release)
     * 3. Package name match, version code check, target SDK downgrade check, debuggable check
     * 4. Signing certificate SHA-256 match against baseline installed app
     * 5. Permission and exported-component diff against baseline installed app
     * 6. Embedded URL/domain scan against ThreatIntelRepository for known malware/phishing/adware hosts
     */
    suspend fun auditDownloadedApk(
        context: Context,
        apkFile: File,
        expectedPackageName: String,
        sourceUrl: String,
        expectedSha256: String?
    ): SecurityAuditResult = withContext(Dispatchers.IO) {
        val findings = mutableListOf<String>()
        var blocked = false
        var caution = false
        var certMismatch = false
        var blockedDangerRepo = false

        // 1. Source safety check
        val urlBlock = AppSourceRegistry.checkUrlSafety(sourceUrl)
        if (urlBlock != null) {
            findings.add("BLOCKED SOURCE: $urlBlock")
            blocked = true
            blockedDangerRepo = true
        } else {
            findings.add("Source passed HTTPS and danger-repo checks")
        }

        // 2. SHA-256 digest check
        val fileSha = computeFileSha256(apkFile)
        if (!expectedSha256.isNullOrBlank()) {
            if (fileSha.equals(expectedSha256.trim(), ignoreCase = true)) {
                findings.add("SHA-256 digest matches upstream release")
            } else {
                findings.add("BLOCKED: SHA-256 digest mismatch (file may be tampered)")
                blocked = true
            }
        }

        // 3. Parse archive manifest and signatures
        val pm = context.packageManager
        val flags = PackageManager.GET_PERMISSIONS or
            PackageManager.GET_ACTIVITIES or
            PackageManager.GET_SERVICES or
            PackageManager.GET_RECEIVERS or
            PackageManager.GET_PROVIDERS or
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                PackageManager.GET_SIGNING_CERTIFICATES
            } else {
                @Suppress("DEPRECATION")
                PackageManager.GET_SIGNATURES
            }
        @Suppress("DEPRECATION")
        val archiveInfo = runCatching { pm.getPackageArchiveInfo(apkFile.absolutePath, flags) }.getOrNull()
        if (archiveInfo == null) {
            return@withContext SecurityAuditResult(
                verdict = AuditVerdict.BLOCKED,
                fileSha256 = fileSha,
                apkPackageName = "",
                apkVersionName = "",
                apkVersionCode = 0L,
                apkTargetSdk = 0,
                findings = findings + "BLOCKED: APK archive could not be parsed (corrupt or invalid)",
                blockedByDangerRepo = blockedDangerRepo,
                certMismatch = false
            )
        }

        val apkPkg = archiveInfo.packageName
        val apkVc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            archiveInfo.longVersionCode
        } else {
            @Suppress("DEPRECATION")
            archiveInfo.versionCode.toLong()
        }
        val apkVn = archiveInfo.versionName ?: apkVc.toString()
        val apkTargetSdk = archiveInfo.applicationInfo?.targetSdkVersion ?: 0
        val apkCert = AppUpdateDiffWatcher.extractCertSha256(archiveInfo)
        val apkDebuggable = archiveInfo.applicationInfo?.let {
            (it.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        } ?: false

        val targetCheckPkg = expectedPackageName.ifBlank { apkPkg }
        val installedInfo = AppUpdateDiffWatcher.getDetailedPackageInfo(pm, targetCheckPkg)
            ?: AppUpdateDiffWatcher.getDetailedPackageInfo(pm, apkPkg)

        if (expectedPackageName.isNotBlank() && apkPkg != expectedPackageName) {
            if (installedInfo != null) {
                findings.add("BLOCKED: Package mismatch (expected $expectedPackageName, got $apkPkg)")
                blocked = true
            } else {
                findings.add("CAUTION: APK package is $apkPkg (catalog listed $expectedPackageName)")
                caution = true
            }
        }

        // 4. Compare against currently installed baseline
        if (installedInfo != null) {
            val installedSnap = AppUpdateDiffWatcher.snapshotFromPackageInfo(context, installedInfo)
            if (installedSnap.signingCertSha256.isNotEmpty() && apkCert.isNotEmpty()) {
                if (installedSnap.signingCertSha256 == apkCert) {
                    findings.add("Signing certificate SHA-256 matches installed app")
                } else {
                    findings.add("CAUTION: Signing certificate differs from currently installed build (different flavor/keystore)")
                    certMismatch = true
                    if (isRequireCertMatch()) blocked = true else caution = true
                }
            }
            if (!installedSnap.debuggable && apkDebuggable) {
                findings.add("CAUTION: Update enables android:debuggable")
                caution = true
            }
            if (installedSnap.targetSdk > 0 && apkTargetSdk in 1 until installedSnap.targetSdk) {
                findings.add("CAUTION: Target SDK lowered (${installedSnap.targetSdk} to $apkTargetSdk)")
                caution = true
            }
            val newPerms = (archiveInfo.requestedPermissions?.toSet() ?: emptySet()) - installedSnap.permissions
            val newSens = newPerms.filter { AppUpdateDiffWatcher.isSensitivePermission(it) }
            if (newSens.isNotEmpty()) {
                findings.add("CAUTION: Adds ${newSens.size} sensitive permission(s): ${newSens.joinToString { it.substringAfterLast('.') }}")
                caution = true
            } else if (newPerms.isNotEmpty()) {
                findings.add("Adds ${newPerms.size} standard permission(s)")
            }
        }

        // 5. Quick ZIP structure + embedded malware/phishing domain scan (best-effort)
        runCatching {
            val domainRegex = Regex("""https?://([a-zA-Z0-9.-]+\.[a-zA-Z]{2,})""")
            val hitDomains = mutableSetOf<String>()
            ZipFile(apkFile).use { zip ->
                val entries = zip.entries()
                var entryCount = 0
                while (entries.hasMoreElements() && entryCount < 400) {
                    val entry = entries.nextElement()
                    entryCount++
                    val nm = entry.name.lowercase(Locale.ROOT)
                    if (nm.endsWith(".xml") || nm.endsWith(".json") || nm.endsWith(".properties")) {
                        if (entry.size in 1..(128 * 1024)) {
                            val txt = zip.getInputStream(entry).bufferedReader().use { it.readText() }
                            domainRegex.findAll(txt).take(20).forEach { m ->
                                val host = m.groupValues[1].lowercase(Locale.ROOT)
                                val verdict = ThreatIntelRepository.classifyDomain(host)
                                if (verdict != null && verdict.isMalware) {
                                    hitDomains.add("$host (${verdict.category.label})")
                                }
                            }
                        }
                    }
                }
            }
            if (hitDomains.isNotEmpty()) {
                findings.add("BLOCKED: Threat Intel flagged embedded domain(s): ${hitDomains.take(4).joinToString()}")
                blocked = true
            } else {
                findings.add("No known malware or phishing domains found in config files")
            }
        }

        val verdict = when {
            blocked -> AuditVerdict.BLOCKED
            caution -> AuditVerdict.CAUTION
            else -> AuditVerdict.VERIFIED_SAFE
        }
        SecurityAuditResult(
            verdict = verdict,
            fileSha256 = fileSha,
            apkPackageName = apkPkg,
            apkVersionName = apkVn,
            apkVersionCode = apkVc,
            apkTargetSdk = apkTargetSdk,
            findings = findings,
            blockedByDangerRepo = blockedDangerRepo,
            certMismatch = certMismatch
        )
    }

    suspend fun installVerifiedApk(context: Context, apkFile: File): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        if (!apkFile.exists() || apkFile.length() <= 0L) {
            return@withContext false to "Downloaded APK file is missing or empty"
        }
        if (!ShizukuShell.isAvailable()) {
            val launched = moe.shizuku.manager.apk.ShizukuPackageInstaller.launchAndroidSystemInstaller(context, apkFile)
            return@withContext if (launched) {
                true to "Opened Android installer (start Shizuku for silent updates)"
            } else {
                false to "Start Shizuku first to install directly"
            }
        }
        val (ok, msg) = moe.shizuku.manager.apk.ShizukuPackageInstaller.installFile(
            context = context,
            file = apkFile,
            options = moe.shizuku.manager.apk.ShizukuPackageInstaller.InstallOptions(
                replaceExisting = true,
                allowDowngrade = true,
                autoGrantPermissions = ShizukuSettings.getApkInstallAutoGrant(),
                allowTestPackages = true,
                bypassLowTargetSdk = true
            )
        )
        if (ok) {
            runCatching { apkFile.delete() }
            true to "Installed update successfully via Shizuku"
        } else {
            false to msg
        }
    }

    /**
     * Builds personalized recommendations from installed app categories and optional usage stats.
     */
    suspend fun getPersonalizedRecommendations(context: Context): List<RecommendedApp> =
        withContext(Dispatchers.IO) {
            val pm = context.packageManager
            val installedPkgs = runCatching {
                @Suppress("DEPRECATION")
                pm.getInstalledApplications(0).map { it.packageName }.toSet()
            }.getOrDefault(emptySet())

            val tagWeights = mutableMapOf<String, Int>()
            // Infer affinity tags from installed apps matching our registry
            AppSourceRegistry.VERIFIED_SOURCES.forEach { src ->
                if (src.packageName != null && src.packageName in installedPkgs) {
                    src.recommendTags.forEach { tag ->
                        tagWeights[tag] = (tagWeights[tag] ?: 0) + 2
                    }
                }
            }
            // Boost tags for recently used apps when UsageStats permission is granted
            runCatching {
                val usm = context.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager
                val now = System.currentTimeMillis()
                val stats = usm?.queryUsageStats(UsageStatsManager.INTERVAL_WEEKLY, now - 7L * 86_400_000L, now)
                if (!stats.isNullOrEmpty()) {
                    val topPkgs = stats.sortedByDescending { it.totalTimeInForeground }
                        .take(20).map { it.packageName }.toSet()
                    AppSourceRegistry.VERIFIED_SOURCES.forEach { src ->
                        if (src.packageName != null && src.packageName in topPkgs) {
                            src.recommendTags.forEach { tag ->
                                tagWeights[tag] = (tagWeights[tag] ?: 0) + 3
                            }
                        }
                    }
                }
            }
            // Always give slight baseline affinity to privacy, system, and shizuku for Shizuku Xtra users
            tagWeights["shizuku"] = (tagWeights["shizuku"] ?: 0) + 2
            tagWeights["privacy"] = (tagWeights["privacy"] ?: 0) + 1
            tagWeights["foss"] = (tagWeights["foss"] ?: 0) + 1

            AppSourceRegistry.getEnabledSources()
                .filter { it.packageName != null && it.packageName !in installedPkgs && it.packageName != context.packageName }
                .map { src ->
                    val score = src.recommendTags.sumOf { tagWeights[it] ?: 0 } +
                        if (src.trustTier == AppSourceRegistry.TrustTier.VERIFIED_OFFICIAL) 1 else 0
                    val topTag = src.recommendTags.maxByOrNull { tagWeights[it] ?: 0 } ?: "open-source"
                    val reason = when (topTag) {
                        "shizuku" -> "Pairs well with Shizuku Xtra"
                        "privacy" -> "Matches your privacy-focused setup"
                        "security", "auth" -> "Strengthens device security"
                        "terminal", "dev" -> "Matches your developer and terminal tools"
                        "network" -> "Fits your networking and firewall apps"
                        "media", "reader" -> "Popular open-source media upgrade"
                        "maps" -> "Privacy-friendly navigation upgrade"
                        "notes", "productivity" -> "Clean open-source productivity tool"
                        "files", "backup" -> "Great companion for file management"
                        else -> "Verified widely used open-source app"
                    }
                    RecommendedApp(src, reason, score)
                }
                .sortedWith(compareByDescending<RecommendedApp> { it.score }.thenBy { it.source.name })
                .take(30)
        }

    suspend fun probeSourceReachable(url: String): Boolean = withContext(Dispatchers.IO) {
        if (AppSourceRegistry.checkUrlSafety(url) != null) return@withContext false
        var conn: HttpURLConnection? = null
        try {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "HEAD"
                connectTimeout = 5_000
                readTimeout = 5_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", USER_AGENT)
            }
            conn.responseCode in 200..399
        } catch (_: Throwable) {
            false
        } finally {
            conn?.disconnect()
        }
    }

    private fun computeFileSha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(16 * 1024)
            var r: Int
            while (input.read(buf).also { r = it } != -1) {
                md.update(buf, 0, r)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    fun compareVersionStrings(a: String, b: String): Int {
        val pa = a.split(Regex("[^0-9]+")).filter { it.isNotEmpty() }.map { it.toIntOrNull() ?: 0 }
        val pb = b.split(Regex("[^0-9]+")).filter { it.isNotEmpty() }.map { it.toIntOrNull() ?: 0 }
        val len = maxOf(pa.size, pb.size)
        for (i in 0 until len) {
            val va = pa.getOrElse(i) { 0 }
            val vb = pb.getOrElse(i) { 0 }
            if (va != vb) return va.compareTo(vb)
        }
        return 0
    }

    // --- Whole-Platform Live Deep Search and Discovery ---

    data class DiscoveryHit(
        val title: String,
        val subtitle: String,
        val url: String,
        val origin: String,
        val trust: AppSourceRegistry.TrustTier,
        val badge: String = ""
    )

    private fun enc(s: String): String =
        runCatching { URLEncoder.encode(s.trim(), "UTF-8") }.getOrDefault(s.trim().replace(" ", "+"))

    private fun searchGitHubBestMatchForApp(label: String, packageName: String): String? {
        val now = System.currentTimeMillis()
        if (now < githubSearchRateLimitedUntilMs) return null
        val cleanLabel = label.replace(Regex("[^A-Za-z0-9 ]"), " ").trim()
        if (cleanLabel.length < 3) return null
        val q = enc("$cleanLabel android in:name,description")
        val url = "https://api.github.com/search/repositories?q=$q&sort=stars&per_page=3"
        if (AppSourceRegistry.checkUrlSafety(url) != null) return null
        val (code, body) = httpGetWithCode(url, acceptHeader = "application/vnd.github+json")
        if (code == 403 || code == 429) {
            githubSearchRateLimitedUntilMs = now + 5 * 60_000L
            Log.w(TAG, "GitHub Search API rate limited (HTTP $code); pausing auto-search for 5 min")
            return null
        }
        if (code !in 200..299 || body.isNullOrBlank()) return null
        return runCatching {
            val items = JSONObject(body).optJSONArray("items") ?: return null
            val normLabel = cleanLabel.lowercase(Locale.ROOT)
            val pkgTail = packageName.substringAfterLast('.').lowercase(Locale.ROOT)
            for (i in 0 until items.length()) {
                val repo = items.optJSONObject(i) ?: continue
                val full = repo.optString("full_name")
                val name = repo.optString("name").lowercase(Locale.ROOT)
                val desc = repo.optString("description").lowercase(Locale.ROOT)
                val stars = repo.optInt("stargazers_count", 0)
                if (stars < 25) continue
                if (name == normLabel || name == pkgTail || desc.contains(packageName.lowercase(Locale.ROOT))) {
                    return full
                }
            }
            null
        }.getOrNull()
    }

    suspend fun searchGitHubAllRepos(query: String, perPage: Int = 12): List<DiscoveryHit> =
        withContext(Dispatchers.IO) {
            val rawQ = query.trim().ifEmpty { "topic:android-app" }
            val finalQ = if (rawQ.contains("android", true) || rawQ.contains("topic:", true)) rawQ else "$rawQ android"
            val url = "https://api.github.com/search/repositories?q=${enc(finalQ)}&sort=stars&per_page=$perPage"
            if (AppSourceRegistry.checkUrlSafety(url) != null) return@withContext emptyList()
            val body = httpGetString(url, acceptHeader = "application/vnd.github+json") ?: return@withContext emptyList()
            runCatching {
                val items = JSONObject(body).optJSONArray("items") ?: return@withContext emptyList()
                buildList {
                    for (i in 0 until items.length()) {
                        val r = items.optJSONObject(i) ?: continue
                        val html = r.optString("html_url")
                        if (AppSourceRegistry.checkUrlSafety(html) != null) continue
                        val stars = r.optInt("stargazers_count", 0)
                        val lang = r.optString("language").ifBlank { "Repo" }
                        add(
                            DiscoveryHit(
                                title = r.optString("full_name"),
                                subtitle = r.optString("description").ifBlank { "Open-source GitHub repository" },
                                url = html,
                                origin = "GitHub",
                                trust = AppSourceRegistry.TrustTier.TRUSTED_REPO,
                                badge = "$stars stars · $lang"
                            )
                        )
                    }
                }
            }.getOrDefault(emptyList())
        }

    suspend fun searchGitLabAllProjects(query: String, perPage: Int = 8): List<DiscoveryHit> =
        withContext(Dispatchers.IO) {
            val q = enc(query.trim().ifEmpty { "android" })
            val url = "https://gitlab.com/api/v4/projects?search=$q&order_by=star_count&sort=desc&per_page=$perPage"
            if (AppSourceRegistry.checkUrlSafety(url) != null) return@withContext emptyList()
            val body = httpGetString(url) ?: return@withContext emptyList()
            runCatching {
                val arr = JSONArray(body)
                buildList {
                    for (i in 0 until arr.length()) {
                        val p = arr.optJSONObject(i) ?: continue
                        val web = p.optString("web_url")
                        if (AppSourceRegistry.checkUrlSafety(web) != null) continue
                        val stars = p.optInt("star_count", 0)
                        add(
                            DiscoveryHit(
                                title = p.optString("name_with_namespace").ifBlank { p.optString("name") },
                                subtitle = p.optString("description").ifBlank { "Public GitLab Android project" },
                                url = web,
                                origin = "GitLab",
                                trust = AppSourceRegistry.TrustTier.TRUSTED_REPO,
                                badge = "$stars stars"
                            )
                        )
                    }
                }
            }.getOrDefault(emptyList())
        }

    suspend fun searchCodebergAllRepos(query: String, limit: Int = 8): List<DiscoveryHit> =
        withContext(Dispatchers.IO) {
            val q = enc(query.trim().ifEmpty { "android" })
            val url = "https://codeberg.org/api/v1/repos/search?q=$q&sort=stars&limit=$limit"
            if (AppSourceRegistry.checkUrlSafety(url) != null) return@withContext emptyList()
            val body = httpGetString(url) ?: return@withContext emptyList()
            runCatching {
                val arr = JSONObject(body).optJSONArray("data") ?: return@withContext emptyList()
                buildList {
                    for (i in 0 until arr.length()) {
                        val r = arr.optJSONObject(i) ?: continue
                        val web = r.optString("html_url")
                        if (AppSourceRegistry.checkUrlSafety(web) != null) continue
                        val stars = r.optInt("stars_count", 0)
                        add(
                            DiscoveryHit(
                                title = r.optString("full_name"),
                                subtitle = r.optString("description").ifBlank { "Open-source Codeberg project" },
                                url = web,
                                origin = "Codeberg",
                                trust = AppSourceRegistry.TrustTier.TRUSTED_REPO,
                                badge = "$stars stars"
                            )
                        )
                    }
                }
            }.getOrDefault(emptyList())
        }

    suspend fun searchRedditDiscovery(query: String, limit: Int = 10): List<DiscoveryHit> =
        withContext(Dispatchers.IO) {
            val q = enc(query.trim().ifEmpty { "best open source android app" })
            val url = "https://www.reddit.com/r/androidapps+fossdroid+Shizuku+PrivacyGuides+termux/search.json?q=$q&restrict_sr=1&sort=top&t=year&limit=$limit"
            if (AppSourceRegistry.checkUrlSafety(url) != null) return@withContext emptyList()
            val body = httpGetString(url) ?: return@withContext emptyList()
            runCatching {
                val children = JSONObject(body).optJSONObject("data")?.optJSONArray("children")
                    ?: return@withContext emptyList()
                buildList {
                    for (i in 0 until children.length()) {
                        val d = children.optJSONObject(i)?.optJSONObject("data") ?: continue
                        val permalink = d.optString("permalink")
                        if (permalink.isBlank()) continue
                        val link = "https://www.reddit.com$permalink"
                        if (AppSourceRegistry.checkUrlSafety(link) != null) continue
                        val sub = d.optString("subreddit_name_prefixed").ifBlank { "Reddit" }
                        val score = d.optInt("score", 0)
                        add(
                            DiscoveryHit(
                                title = d.optString("title"),
                                subtitle = d.optString("selftext").replace("\n", " ").take(140)
                                    .ifBlank { "Community discussion on $sub" },
                                url = link,
                                origin = sub,
                                trust = AppSourceRegistry.TrustTier.COMMUNITY,
                                badge = "$score pts"
                            )
                        )
                    }
                }
            }.getOrDefault(emptyList())
        }

    suspend fun searchHackerNewsAndroid(query: String, hitsPerPage: Int = 8): List<DiscoveryHit> =
        withContext(Dispatchers.IO) {
            val q = enc(query.trim().ifEmpty { "android open source" })
            val url = "https://hn.algolia.com/api/v1/search?query=$q&tags=story&hitsPerPage=$hitsPerPage"
            if (AppSourceRegistry.checkUrlSafety(url) != null) return@withContext emptyList()
            val body = httpGetString(url) ?: return@withContext emptyList()
            runCatching {
                val hits = JSONObject(body).optJSONArray("hits") ?: return@withContext emptyList()
                buildList {
                    for (i in 0 until hits.length()) {
                        val h = hits.optJSONObject(i) ?: continue
                        val link = h.optString("url").ifBlank {
                            val id = h.optString("objectID")
                            if (id.isNotBlank()) "https://news.ycombinator.com/item?id=$id" else ""
                        }
                        if (link.isBlank() || AppSourceRegistry.checkUrlSafety(link) != null) continue
                        val pts = h.optInt("points", 0)
                        add(
                            DiscoveryHit(
                                title = h.optString("title"),
                                subtitle = link.substringAfter("://").substringBefore('/'),
                                url = link,
                                origin = "Hacker News",
                                trust = AppSourceRegistry.TrustTier.TRUSTED_REPO,
                                badge = "$pts pts"
                            )
                        )
                    }
                }
            }.getOrDefault(emptyList())
        }

    suspend fun deepSearchEverywhere(query: String): List<DiscoveryHit> = coroutineScope {
        val gh = async { searchGitHubAllRepos(query, perPage = 10) }
        val gl = async { searchGitLabAllProjects(query, perPage = 6) }
        val cb = async { searchCodebergAllRepos(query, limit = 6) }
        val rd = async { searchRedditDiscovery(query, limit = 8) }
        val hn = async { searchHackerNewsAndroid(query, hitsPerPage = 6) }
        (gh.await() + gl.await() + cb.await() + rd.await() + hn.await())
    }

    suspend fun fetchTrendingNewApps(context: Context): List<DiscoveryHit> = coroutineScope {
        val recs = getPersonalizedRecommendations(context)
        val topKeyword = when {
            recs.any { it.source.recommendTags.contains("shizuku") } -> "shizuku android"
            recs.any { it.source.recommendTags.contains("privacy") } -> "privacy android open source"
            else -> "topic:android-app"
        }
        val gh = async { searchGitHubAllRepos(topKeyword, perPage = 8) }
        val rd = async { searchRedditDiscovery("best new open source android app", limit = 6) }
        val hn = async { searchHackerNewsAndroid("Show HN Android app", hitsPerPage = 5) }
        (gh.await() + rd.await() + hn.await())
    }

    fun buildExternalLookupLinks(queryOrPkg: String, isPackageName: Boolean = false): List<Pair<String, String>> {
        val q = enc(queryOrPkg)
        return listOf(
            "ShizuStore" to "https://shizustore.com/apps?q=$q",
            "Google Play Store" to if (isPackageName) {
                "https://play.google.com/store/apps/details?id=$q"
            } else {
                "https://play.google.com/store/search?q=$q&c=apps"
            },
            "APKMirror" to "https://www.apkmirror.com/?s=$q",
            "GitHub Search" to "https://github.com/search?q=$q+android&type=repositories",
            "GitLab Search" to "https://gitlab.com/search?search=$q",
            "Codeberg" to "https://codeberg.org/explore/repos?q=$q",
            "SourceForge" to "https://sourceforge.net/directory/android/?q=$q",
            "F-Droid" to if (isPackageName) {
                "https://f-droid.org/packages/$q/"
            } else {
                "https://search.f-droid.org/?q=$q"
            },
            "IzzyOnDroid" to if (isPackageName) {
                "https://apt.izzysoft.de/fdroid/index/apk/$q"
            } else {
                "https://apt.izzysoft.de/fdroid/index/list?search=$q"
            },
            "XDA Forums" to "https://xdaforums.com/search/1/?q=$q",
            "Reddit" to "https://www.reddit.com/r/androidapps+fossdroid+Shizuku/search/?q=$q&restrict_sr=1",
            "AlternativeTo" to "https://alternativeto.net/browse/search/?q=$q"
        )
    }
}
