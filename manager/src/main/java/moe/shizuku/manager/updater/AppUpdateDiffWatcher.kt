package moe.shizuku.manager.updater

import android.app.Activity
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * App Update Diff Watcher:
 * Records per-app baselines (version, target SDK, signing certificate SHA-256,
 * requested permissions, exported components, installer source, debuggable flag)
 * and alerts whenever an update quietly expands privileges or changes signatures.
 */
object AppUpdateDiffWatcher {

    private const val BASELINES_FILE = "app_diff_baselines.json"
    private const val EVENTS_FILE = "app_diff_events.json"
    private const val MAX_EVENTS = 160

    enum class Severity(val label: String, val rank: Int) {
        INFO("Info", 0),
        MEDIUM("Medium", 1),
        HIGH("High", 2),
        CRITICAL("Critical", 3)
    }

    data class AppBaseline(
        val packageName: String,
        val versionCode: Long,
        val versionName: String,
        val targetSdk: Int,
        val signingCertSha256: String,
        val installerPackage: String,
        val permissions: Set<String>,
        val exportedComponents: Int,
        val debuggable: Boolean,
        val recordedAtMs: Long
    )

    data class AppDiffReport(
        val packageName: String,
        val appLabel: String,
        val oldVersion: String,
        val newVersion: String,
        val severity: Severity,
        val certChanged: Boolean,
        val debuggableFlippedOn: Boolean,
        val targetSdkDropped: Boolean,
        val addedPermissions: List<String>,
        val removedPermissions: List<String>,
        val addedSensitivePermissions: List<String>,
        val exportedDelta: Int,
        val oldTargetSdk: Int,
        val newTargetSdk: Int,
        val timestampMs: Long
    ) {
        fun summaryLine(): String = buildList {
            if (certChanged) add("SIGNING CERT CHANGED")
            if (debuggableFlippedOn) add("Debuggable enabled")
            if (targetSdkDropped) add("Target SDK dropped ($oldTargetSdk to $newTargetSdk)")
            if (addedSensitivePermissions.isNotEmpty()) {
                add("+${addedSensitivePermissions.size} sensitive perm(s)")
            } else if (addedPermissions.isNotEmpty()) {
                add("+${addedPermissions.size} perm(s)")
            }
            if (exportedDelta > 0) add("+$exportedDelta exported")
            if (oldVersion != newVersion) add("$oldVersion to $newVersion")
        }.joinToString(" · ").ifEmpty { "No changes since baseline" }
    }

    private val SENSITIVE_PERMISSIONS = setOf(
        "android.permission.READ_SMS",
        "android.permission.SEND_SMS",
        "android.permission.RECEIVE_SMS",
        "android.permission.READ_CALL_LOG",
        "android.permission.WRITE_CALL_LOG",
        "android.permission.CALL_PHONE",
        "android.permission.READ_CONTACTS",
        "android.permission.WRITE_CONTACTS",
        "android.permission.RECORD_AUDIO",
        "android.permission.CAMERA",
        "android.permission.ACCESS_FINE_LOCATION",
        "android.permission.ACCESS_BACKGROUND_LOCATION",
        "android.permission.SYSTEM_ALERT_WINDOW",
        "android.permission.REQUEST_INSTALL_PACKAGES",
        "android.permission.BIND_ACCESSIBILITY_SERVICE",
        "android.permission.BIND_NOTIFICATION_LISTENER_SERVICE",
        "android.permission.BIND_DEVICE_ADMIN",
        "android.permission.PACKAGE_USAGE_STATS",
        "android.permission.QUERY_ALL_PACKAGES",
        "android.permission.MANAGE_EXTERNAL_STORAGE",
        "android.permission.WRITE_SETTINGS",
        "android.permission.WRITE_SECURE_SETTINGS",
        "android.permission.READ_CLIPBOARD_IN_BACKGROUND",
        "android.permission.BODY_SENSORS",
        "android.permission.BODY_SENSORS_BACKGROUND"
    )

    private val lock = Any()

    private fun baselinesFile(context: Context) = File(context.filesDir, BASELINES_FILE)
    private fun eventsFile(context: Context) = File(context.filesDir, EVENTS_FILE)

    fun extractCertSha256(pkgInfo: PackageInfo?): String {
        if (pkgInfo == null) return ""
        val sigBytes = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val info = pkgInfo.signingInfo
            val sigs = when {
                info == null -> null
                info.hasMultipleSigners() -> info.apkContentsSigners
                else -> info.signingCertificateHistory
            }
            sigs?.firstOrNull()?.toByteArray()
        } else {
            @Suppress("DEPRECATION")
            pkgInfo.signatures?.firstOrNull()?.toByteArray()
        } ?: return ""
        return runCatching {
            val digest = MessageDigest.getInstance("SHA-256").digest(sigBytes)
            digest.joinToString(":") { "%02X".format(it) }
        }.getOrDefault("")
    }

    fun getDetailedPackageInfo(pm: PackageManager, packageName: String): PackageInfo? {
        val baseFlags = PackageManager.GET_PERMISSIONS or
            PackageManager.GET_ACTIVITIES or
            PackageManager.GET_SERVICES or
            PackageManager.GET_RECEIVERS or
            PackageManager.GET_PROVIDERS
        val sigFlag = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            @Suppress("DEPRECATION")
            PackageManager.GET_SIGNATURES
        }
        return runCatching {
            pm.getPackageInfo(packageName, baseFlags or sigFlag)
        }.getOrNull() ?: runCatching {
            pm.getPackageInfo(packageName, PackageManager.GET_PERMISSIONS or sigFlag)
        }.getOrNull()
    }

    fun snapshotFromPackageInfo(context: Context, pkgInfo: PackageInfo): AppBaseline {
        val pm = context.packageManager
        val versionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            pkgInfo.longVersionCode
        } else {
            @Suppress("DEPRECATION")
            pkgInfo.versionCode.toLong()
        }
        val appInfo = pkgInfo.applicationInfo
        val targetSdk = appInfo?.targetSdkVersion ?: 0
        val debuggable = appInfo != null && (appInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        val installer = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                pm.getInstallSourceInfo(pkgInfo.packageName).installingPackageName.orEmpty()
            } else {
                @Suppress("DEPRECATION")
                pm.getInstallerPackageName(pkgInfo.packageName).orEmpty()
            }
        }.getOrDefault("")
        val perms = pkgInfo.requestedPermissions?.toSet() ?: emptySet()
        val exported = countExportedComponents(pkgInfo)
        return AppBaseline(
            packageName = pkgInfo.packageName,
            versionCode = versionCode,
            versionName = pkgInfo.versionName ?: versionCode.toString(),
            targetSdk = targetSdk,
            signingCertSha256 = extractCertSha256(pkgInfo),
            installerPackage = installer,
            permissions = perms,
            exportedComponents = exported,
            debuggable = debuggable,
            recordedAtMs = System.currentTimeMillis()
        )
    }

    fun countExportedComponents(pkgInfo: PackageInfo): Int {
        var count = 0
        pkgInfo.activities?.forEach { if (it.exported) count++ }
        pkgInfo.services?.forEach { if (it.exported) count++ }
        pkgInfo.receivers?.forEach { if (it.exported) count++ }
        pkgInfo.providers?.forEach { if (it.exported) count++ }
        return count
    }

    fun isSensitivePermission(perm: String): Boolean = perm in SENSITIVE_PERMISSIONS

    fun computeDiff(appLabel: String, old: AppBaseline, current: AppBaseline): AppDiffReport {
        val added = (current.permissions - old.permissions).sorted()
        val removed = (old.permissions - current.permissions).sorted()
        val addedSensitive = added.filter { it in SENSITIVE_PERMISSIONS }
        val certChanged = old.signingCertSha256.isNotEmpty() &&
            current.signingCertSha256.isNotEmpty() &&
            old.signingCertSha256 != current.signingCertSha256
        val debuggableFlippedOn = !old.debuggable && current.debuggable
        val targetDropped = old.targetSdk > 0 && current.targetSdk in 1 until old.targetSdk
        val exportedDelta = current.exportedComponents - old.exportedComponents

        val severity = when {
            certChanged || debuggableFlippedOn -> Severity.CRITICAL
            addedSensitive.isNotEmpty() -> Severity.HIGH
            targetDropped || exportedDelta > 0 -> Severity.MEDIUM
            else -> Severity.INFO
        }

        return AppDiffReport(
            packageName = current.packageName,
            appLabel = appLabel,
            oldVersion = old.versionName,
            newVersion = current.versionName,
            severity = severity,
            certChanged = certChanged,
            debuggableFlippedOn = debuggableFlippedOn,
            targetSdkDropped = targetDropped,
            addedPermissions = added,
            removedPermissions = removed,
            addedSensitivePermissions = addedSensitive,
            exportedDelta = exportedDelta,
            oldTargetSdk = old.targetSdk,
            newTargetSdk = current.targetSdk,
            timestampMs = System.currentTimeMillis()
        )
    }

    fun loadBaselines(context: Context): Map<String, AppBaseline> = synchronized(lock) {
        val f = baselinesFile(context)
        if (!f.exists()) return emptyMap()
        return runCatching {
            val root = JSONObject(f.readText())
            val out = LinkedHashMap<String, AppBaseline>(root.length())
            val keys = root.keys()
            while (keys.hasNext()) {
                val pkg = keys.next()
                val o = root.optJSONObject(pkg) ?: continue
                val permsArr = o.optJSONArray("perms") ?: JSONArray()
                val perms = buildSet {
                    for (i in 0 until permsArr.length()) add(permsArr.getString(i))
                }
                out[pkg] = AppBaseline(
                    packageName = pkg,
                    versionCode = o.optLong("vc", 0L),
                    versionName = o.optString("vn", ""),
                    targetSdk = o.optInt("tsdk", 0),
                    signingCertSha256 = o.optString("cert", ""),
                    installerPackage = o.optString("inst", ""),
                    permissions = perms,
                    exportedComponents = o.optInt("exp", 0),
                    debuggable = o.optBoolean("dbg", false),
                    recordedAtMs = o.optLong("ts", 0L)
                )
            }
            out
        }.getOrDefault(emptyMap())
    }

    private fun saveBaselines(context: Context, map: Map<String, AppBaseline>) = synchronized(lock) {
        runCatching {
            val root = JSONObject()
            map.values.forEach { b ->
                val permsArr = JSONArray()
                b.permissions.sorted().forEach { permsArr.put(it) }
                root.put(
                    b.packageName,
                    JSONObject().apply {
                        put("vc", b.versionCode)
                        put("vn", b.versionName)
                        put("tsdk", b.targetSdk)
                        put("cert", b.signingCertSha256)
                        put("inst", b.installerPackage)
                        put("perms", permsArr)
                        put("exp", b.exportedComponents)
                        put("dbg", b.debuggable)
                        put("ts", b.recordedAtMs)
                    }
                )
            }
            baselinesFile(context).writeText(root.toString())
        }
    }

    fun loadRecentEvents(context: Context): List<AppDiffReport> = synchronized(lock) {
        val f = eventsFile(context)
        if (!f.exists()) return emptyList()
        return runCatching {
            val arr = JSONArray(f.readText())
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    fun readList(k: String): List<String> {
                        val a = o.optJSONArray(k) ?: return emptyList()
                        return List(a.length()) { idx -> a.getString(idx) }
                    }
                    add(
                        AppDiffReport(
                            packageName = o.optString("pkg"),
                            appLabel = o.optString("label"),
                            oldVersion = o.optString("ov"),
                            newVersion = o.optString("nv"),
                            severity = runCatching { Severity.valueOf(o.optString("sev")) }.getOrDefault(Severity.INFO),
                            certChanged = o.optBoolean("cert"),
                            debuggableFlippedOn = o.optBoolean("dbg"),
                            targetSdkDropped = o.optBoolean("tsdkDrop"),
                            addedPermissions = readList("added"),
                            removedPermissions = readList("removed"),
                            addedSensitivePermissions = readList("addedSens"),
                            exportedDelta = o.optInt("expDelta"),
                            oldTargetSdk = o.optInt("oSdk"),
                            newTargetSdk = o.optInt("nSdk"),
                            timestampMs = o.optLong("ts")
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun appendEvents(context: Context, newEvents: List<AppDiffReport>) {
        if (newEvents.isEmpty()) return
        synchronized(lock) {
        val combined = (newEvents + loadRecentEvents(context)).take(MAX_EVENTS)
        runCatching {
            val arr = JSONArray()
            combined.forEach { e ->
                arr.put(
                    JSONObject().apply {
                        put("pkg", e.packageName)
                        put("label", e.appLabel)
                        put("ov", e.oldVersion)
                        put("nv", e.newVersion)
                        put("sev", e.severity.name)
                        put("cert", e.certChanged)
                        put("dbg", e.debuggableFlippedOn)
                        put("tsdkDrop", e.targetSdkDropped)
                        put("added", JSONArray(e.addedPermissions))
                        put("removed", JSONArray(e.removedPermissions))
                        put("addedSens", JSONArray(e.addedSensitivePermissions))
                        put("expDelta", e.exportedDelta)
                        put("oSdk", e.oldTargetSdk)
                        put("nSdk", e.newTargetSdk)
                        put("ts", e.timestampMs)
                    }
                )
            }
            eventsFile(context).writeText(arr.toString())
        }
        }
    }

    fun clearEvents(context: Context) = synchronized(lock) {
        runCatching { eventsFile(context).delete() }
    }

    suspend fun saveBaselineForPackage(context: Context, packageName: String): AppBaseline? =
        withContext(Dispatchers.IO) {
            val info = getDetailedPackageInfo(context.packageManager, packageName) ?: return@withContext null
            val snap = snapshotFromPackageInfo(context, info)
            val map = loadBaselines(context).toMutableMap()
            map[packageName] = snap
            saveBaselines(context, map)
            snap
        }

    suspend fun auditPackageNow(context: Context, packageName: String): Pair<AppBaseline?, AppDiffReport?> =
        withContext(Dispatchers.IO) {
            val pm = context.packageManager
            val info = getDetailedPackageInfo(pm, packageName) ?: return@withContext null to null
            val current = snapshotFromPackageInfo(context, info)
            val label = runCatching { info.applicationInfo?.loadLabel(pm)?.toString() }.getOrNull() ?: packageName
            val map = loadBaselines(context).toMutableMap()
            val baseline = map[packageName]
            if (baseline == null) {
                map[packageName] = current
                saveBaselines(context, map)
                return@withContext current to null
            }
            val diff = computeDiff(label, baseline, current)
            if (diff.oldVersion != diff.newVersion || diff.severity != Severity.INFO ||
                diff.addedPermissions.isNotEmpty() || diff.removedPermissions.isNotEmpty() ||
                diff.exportedDelta != 0
            ) {
                appendEvents(context, listOf(diff))
            }
            baseline to diff
        }

    /**
     * Scans a set of installed packages (or all user apps when null), seeds missing baselines,
     * records any new version / permission / cert / component diffs, and returns detected changes.
     */
    suspend fun scanAndSeedAll(
        context: Context,
        packages: List<String>? = null,
        updateBaselinesOnChange: Boolean = true
    ): Pair<Int, List<AppDiffReport>> = withContext(Dispatchers.IO) {
        val pm = context.packageManager
        val targetPkgs = packages ?: runCatching {
            @Suppress("DEPRECATION")
            pm.getInstalledApplications(0)
                .filter { (it.flags and ApplicationInfo.FLAG_SYSTEM) == 0 }
                .map { it.packageName }
        }.getOrDefault(emptyList())

        val map = loadBaselines(context).toMutableMap()
        val found = mutableListOf<AppDiffReport>()
        var seeded = 0

        for (pkg in targetPkgs) {
            val info = getDetailedPackageInfo(pm, pkg) ?: continue
            val current = snapshotFromPackageInfo(context, info)
            val old = map[pkg]
            if (old == null) {
                map[pkg] = current
                seeded++
                continue
            }
            val changed = old.versionCode != current.versionCode ||
                old.signingCertSha256 != current.signingCertSha256 ||
                old.permissions != current.permissions ||
                old.exportedComponents != current.exportedComponents ||
                old.targetSdk != current.targetSdk ||
                old.debuggable != current.debuggable
            if (changed) {
                val label = runCatching { info.applicationInfo?.loadLabel(pm)?.toString() }.getOrNull() ?: pkg
                found.add(computeDiff(label, old, current))
                if (updateBaselinesOnChange) {
                    map[pkg] = current
                }
            }
        }
        saveBaselines(context, map)
        if (found.isNotEmpty()) {
            appendEvents(context, found)
        }
        seeded to found
    }

    fun showDiffAuditDialog(activity: Activity, packageName: String) {
        if (activity.isFinishing || activity.isDestroyed) return
        val pm = activity.packageManager
        val info = getDetailedPackageInfo(pm, packageName)
        if (info == null) {
            Toast.makeText(activity, "Could not read package details", Toast.LENGTH_SHORT).show()
            return
        }
        val label = runCatching { info.applicationInfo?.loadLabel(pm)?.toString() }.getOrNull() ?: packageName
        val current = snapshotFromPackageInfo(activity, info)
        val baseline = loadBaselines(activity)[packageName]
        val df = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)

        val message = buildString {
            appendLine("Package: $packageName")
            appendLine("Version: ${current.versionName} (${current.versionCode})")
            appendLine("Target SDK: ${current.targetSdk}")
            appendLine("Installer: ${current.installerPackage.ifBlank { "Unknown / Sideload" }}")
            appendLine("Exported components: ${current.exportedComponents}")
            appendLine("Debuggable: ${if (current.debuggable) "YES" else "No"}")
            appendLine("Permissions: ${current.permissions.size}")
            if (current.signingCertSha256.isNotEmpty()) {
                appendLine("Cert SHA-256: ${current.signingCertSha256.take(35)}…")
            }
            appendLine()
            if (baseline == null) {
                appendLine("No baseline saved yet. Tap Save Baseline to start watching updates for this app.")
            } else {
                val diff = computeDiff(label, baseline, current)
                appendLine("Baseline saved: ${df.format(Date(baseline.recordedAtMs))}")
                appendLine("Severity: ${diff.severity.label}")
                appendLine("Summary: ${diff.summaryLine()}")
                if (diff.addedSensitivePermissions.isNotEmpty()) {
                    appendLine()
                    appendLine("Added sensitive permissions:")
                    diff.addedSensitivePermissions.forEach { appendLine("  + ${it.substringAfterLast('.')}") }
                }
                val otherAdded = diff.addedPermissions - diff.addedSensitivePermissions.toSet()
                if (otherAdded.isNotEmpty()) {
                    appendLine()
                    appendLine("Added other permissions:")
                    otherAdded.take(12).forEach { appendLine("  + ${it.substringAfterLast('.')}") }
                }
                if (diff.removedPermissions.isNotEmpty()) {
                    appendLine()
                    appendLine("Removed permissions:")
                    diff.removedPermissions.take(12).forEach { appendLine("  - ${it.substringAfterLast('.')}") }
                }
            }
        }.trim()

        MaterialAlertDialogBuilder(activity)
            .setTitle("Update Diff Audit: $label")
            .setMessage(message)
            .setPositiveButton("Save Baseline") { _, _ ->
                val map = loadBaselines(activity).toMutableMap()
                map[packageName] = current
                saveBaselines(activity, map)
                Toast.makeText(activity, "Baseline snapshot saved for $label", Toast.LENGTH_SHORT).show()
            }
            .setNeutralButton("Check Updates") { _, _ ->
                AppUpdaterActivity.openForPackage(activity, packageName)
            }
            .setNegativeButton("Close", null)
            .show()
    }
}
