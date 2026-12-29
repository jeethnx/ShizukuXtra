package moe.shizuku.manager.apk

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.utils.DiagnosticsLogStore
import moe.shizuku.manager.utils.ShizukuShell
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipFile

/**
 * Unified Shizuku-powered streaming APK & Split-APK installer + Plugin helper.
 *
 * Streams APK bytes directly over Shizuku Binder stdin (`pm install -S <size>` /
 * `pm install-create` + `pm install-write` + `pm install-commit`), eliminating the
 * Android 10–17 private-cache / FUSE permission failures that broke path-based `pm install`.
 */
object ShizukuPackageInstaller {

    private const val TAG = "ShizukuInstaller"
    private const val INSTALLER_ALIAS = "moe.shizuku.manager.updater.AppUpdaterInstallerAlias"
    private const val PREF_DEFAULT_ANDROID_INSTALLER = "plugin_default_android_installer"
    private const val PREF_PLUGIN_INSTALLED = "plugin_shizuku_installer_installed"
    private val SESSION_ID_REGEX = Regex("\\[(\\d+)]")

    private const val NATIVE_PLUGIN_REPO = "vvb2060/PackageInstaller"
    private const val NATIVE_PLUGIN_FALLBACK_APK =
        "https://github.com/vvb2060/PackageInstaller/releases/download/2.1/PackageInstaller-v2.1.apk"
    private val NATIVE_PLUGIN_KNOWN_PKGS = listOf(
        "io.github.vvb2060.packageinstaller",
        "rikka.packageinstaller",
        "com.vvb2060.packageinstaller"
    )

    data class InstallOptions(
        val replaceExisting: Boolean = true,
        val allowDowngrade: Boolean = false,
        val autoGrantPermissions: Boolean = ShizukuSettings.getApkInstallAutoGrant(),
        val allowTestPackages: Boolean = true,
        val bypassLowTargetSdk: Boolean = true,
        val targetUserId: Int = -1
    )

    data class ApkPreviewInfo(
        val fileName: String,
        val packageName: String,
        val appLabel: String,
        val versionName: String,
        val versionCode: Long,
        val targetSdk: Int,
        val totalSizeBytes: Long,
        val apkCount: Int,
        val isSplitBundle: Boolean,
        val requestedPermissions: List<String>
    )

    fun isBuiltInInstallerPluginEnabled(context: Context): Boolean {
        val cn = ComponentName(context, INSTALLER_ALIAS)
        val state = runCatching { context.packageManager.getComponentEnabledSetting(cn) }
            .getOrDefault(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT)
        return state == PackageManager.COMPONENT_ENABLED_STATE_ENABLED
    }

    fun setBuiltInInstallerPluginEnabled(context: Context, enabled: Boolean) {
        val cn = ComponentName(context, INSTALLER_ALIAS)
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

    fun isDefaultAndroidInstallerEnabled(context: Context): Boolean {
        val pref = ShizukuSettings.getPreferences()?.getBoolean(PREF_DEFAULT_ANDROID_INSTALLER, false) ?: false
        return pref && isBuiltInInstallerPluginEnabled(context)
    }

    /**
     * Toggles Shizuku Installer as the default Android APK installer:
     * - When enabled: enables the system APK intent handler and clears stock installer preferred locks
     *   via Shizuku so Android immediately routes APK installs to Shizuku Installer (tap "Always" once).
     * - When disabled: disables the system handler so Android reverts to the stock package installer.
     */
    fun isPluginInstalled(context: Context): Boolean {
        val prefInstalled = ShizukuSettings.getPreferences()?.getBoolean(PREF_PLUGIN_INSTALLED, false) ?: false
        return prefInstalled || findInstalledNativePluginPkg(context) != null || isDefaultAndroidInstallerEnabled(context)
    }

    fun setPluginInstalled(installed: Boolean) {
        ShizukuSettings.getPreferences()?.edit()?.putBoolean(PREF_PLUGIN_INSTALLED, installed)?.apply()
    }

    suspend fun setDefaultAndroidInstaller(context: Context, enabled: Boolean): String = withContext(Dispatchers.IO) {
        ShizukuSettings.getPreferences()?.edit()?.putBoolean(PREF_DEFAULT_ANDROID_INSTALLER, enabled)?.apply()
        if (enabled) setPluginInstalled(true)
        setBuiltInInstallerPluginEnabled(context, enabled)
        if (enabled && ShizukuShell.isAvailable()) {
            // Clear cached "Always" locks on OEM/Google stock package installers so Shizuku Installer is prompted
            ShizukuShell.exec(
                "pm clear-package-preferred-activities com.google.android.packageinstaller 2>/dev/null; " +
                    "pm clear-package-preferred-activities com.android.packageinstaller 2>/dev/null; " +
                    "pm clear-package-preferred-activities com.samsung.android.packageinstaller 2>/dev/null || true",
                timeoutMs = 8_000L
            )
            "Shizuku Installer set as default — choose 'Always' on your next APK install"
        } else if (enabled) {
            "Shizuku Installer enabled — choose 'Shizuku Installer → Always' when opening an APK"
        } else {
            "Reverted to Android's default package installer"
        }
    }

    /**
     * Cleanly uninstalls the native Shizuku Installer plugin:
     * - Reverts default Android installer handler back to stock
     * - Uninstalls the companion APK (silently via Shizuku or via Android uninstall dialog)
     * - Removes the Shizuku Installer card from the Home screen
     */
    suspend fun uninstallNativePlugin(context: Context): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        ShizukuSettings.getPreferences()?.edit()
            ?.putBoolean(PREF_DEFAULT_ANDROID_INSTALLER, false)
            ?.putBoolean(PREF_PLUGIN_INSTALLED, false)
            ?.apply()
        setBuiltInInstallerPluginEnabled(context, false)

        val pkg = findInstalledNativePluginPkg(context)
        if (pkg == null) {
            return@withContext true to "Shizuku Installer plugin uninstalled"
        }
        if (ShizukuShell.isAvailable()) {
            val spaceId = moe.shizuku.manager.cloner.AppSpaceEngine.getSavedSpaceUserId()
            if (spaceId > 0) {
                ShizukuShell.exec("pm uninstall --user $spaceId $pkg 2>/dev/null || true", timeoutMs = 6_000L)
            }
            val res = ShizukuShell.exec("pm uninstall $pkg", timeoutMs = 15_000L)
            if (res.isSuccess || findInstalledNativePluginPkg(context) == null) {
                return@withContext true to "Uninstalled Shizuku Installer plugin"
            }
        }
        val launched = runCatching {
            val intent = Intent(Intent.ACTION_DELETE, Uri.parse("package:$pkg")).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            true
        }.getOrDefault(false)
        if (launched) {
            true to "Confirm uninstalling Shizuku Installer plugin in Android prompt"
        } else {
            false to "Could not launch uninstall for $pkg"
        }
    }

    fun findInstalledNativePluginPkg(context: Context): String? {
        val pm = context.packageManager
        return NATIVE_PLUGIN_KNOWN_PKGS.firstOrNull { pkg ->
            runCatching { pm.getPackageInfo(pkg, 0) }.isSuccess
        }
    }

    /**
     * Stages a [Uri] (single `.apk` or split `.apks`/`.xapk`/`.apkm`/`.zip`) into private cache
     * and inspects its manifest metadata + split count.
     */
    suspend fun stageAndInspectUri(
        context: Context,
        uri: Uri,
        displayName: String
    ): Pair<File?, ApkPreviewInfo?> = withContext(Dispatchers.IO) {
        val stageDir = File(context.cacheDir, "shizuku_installer_stage").apply { mkdirs() }
        val safeName = displayName.replace(Regex("[^a-zA-Z0-9._-]"), "_").ifBlank { "package.apk" }
        val stagedFile = File(stageDir, "${System.currentTimeMillis()}_$safeName")

        val copied = runCatching {
            context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(stagedFile).use { output -> input.copyTo(output) }
            } != null
        }.getOrDefault(false)

        if (!copied || stagedFile.length() <= 0L) {
            runCatching { stagedFile.delete() }
            return@withContext null to null
        }

        val info = inspectStagedFile(context, stagedFile, displayName)
        stagedFile to info
    }

    fun inspectStagedFile(context: Context, file: File, displayName: String = file.name): ApkPreviewInfo {
        val pm = context.packageManager
        val lower = displayName.lowercase()
        val isBundle = lower.endsWith(".apks") || lower.endsWith(".xapk") || lower.endsWith(".apkm") ||
            (lower.endsWith(".zip") && containsNestedApks(file))

        var inspectTarget: File = file
        var tempExtract: File? = null
        var apkCount = 1

        if (isBundle) {
            val extracted = extractApksFromBundle(file, File(context.cacheDir, "inspect_${System.currentTimeMillis()}"))
            if (extracted.isNotEmpty()) {
                apkCount = extracted.size
                inspectTarget = extracted.firstOrNull { it.name.contains("base", ignoreCase = true) }
                    ?: extracted.maxByOrNull { it.length() }
                    ?: extracted.first()
                tempExtract = inspectTarget.parentFile
            }
        }

        @Suppress("DEPRECATION")
        val pi = runCatching {
            pm.getPackageArchiveInfo(
                inspectTarget.absolutePath,
                PackageManager.GET_PERMISSIONS
            )?.also {
                it.applicationInfo?.sourceDir = inspectTarget.absolutePath
                it.applicationInfo?.publicSourceDir = inspectTarget.absolutePath
            }
        }.getOrNull()

        val label = runCatching { pi?.applicationInfo?.loadLabel(pm)?.toString() }.getOrNull()
            ?.takeIf { it.isNotBlank() } ?: displayName
        val vc = if (pi == null) 0L else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            pi.longVersionCode
        } else {
            @Suppress("DEPRECATION")
            pi.versionCode.toLong()
        }
        val perms = pi?.requestedPermissions?.toList().orEmpty()
        tempExtract?.deleteRecursively()

        return ApkPreviewInfo(
            fileName = displayName,
            packageName = pi?.packageName.orEmpty(),
            appLabel = label,
            versionName = pi?.versionName ?: "?",
            versionCode = vc,
            targetSdk = pi?.applicationInfo?.targetSdkVersion ?: 0,
            totalSizeBytes = file.length(),
            apkCount = apkCount,
            isSplitBundle = isBundle && apkCount > 1,
            requestedPermissions = perms
        )
    }

    suspend fun installUri(
        context: Context,
        uri: Uri,
        displayName: String = "package.apk",
        options: InstallOptions = InstallOptions(),
        onProgress: ((String) -> Unit)? = null
    ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        onProgress?.invoke("Reading package…")
        val (staged, _) = stageAndInspectUri(context, uri, displayName)
        if (staged == null) {
            return@withContext false to "Unable to open selected APK file"
        }
        try {
            installFile(context, staged, options, onProgress)
        } finally {
            runCatching { staged.delete() }
        }
    }

    /**
     * Installs a single `.apk` or a split bundle (`.apks`/`.xapk`/`.apkm`/`.zip`) directly
     * via Shizuku Binder stdin streaming (`pm install -S` or `pm install-create/write/commit`).
     */
    suspend fun installFile(
        context: Context,
        file: File,
        options: InstallOptions = InstallOptions(),
        onProgress: ((String) -> Unit)? = null
    ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        if (!file.exists() || file.length() <= 0L) {
            return@withContext false to "APK file is missing or empty"
        }
        if (!ShizukuShell.isAvailable()) {
            return@withContext false to "Shizuku is not running — start Shizuku or use Android's installer"
        }

        val lower = file.name.lowercase()
        val isBundle = lower.endsWith(".apks") || lower.endsWith(".xapk") || lower.endsWith(".apkm") ||
            (lower.endsWith(".zip") && containsNestedApks(file))

        if (isBundle) {
            val workDir = File(context.cacheDir, "shz_split_${System.currentTimeMillis()}").apply { mkdirs() }
            return@withContext try {
                onProgress?.invoke("Extracting split APKs…")
                val splits = extractApksFromBundle(file, workDir)
                if (splits.isEmpty()) {
                    false to "No .apk files found inside split bundle"
                } else {
                    installApkFilesList(splits, options, onProgress)
                }
            } finally {
                workDir.deleteRecursively()
            }
        }

        installApkFilesList(listOf(file), options, onProgress)
    }

    private suspend fun installApkFilesList(
        apks: List<File>,
        options: InstallOptions,
        onProgress: ((String) -> Unit)?
    ): Pair<Boolean, String> {
        val baseFlags = buildList {
            if (options.replaceExisting) add("-r")
            if (options.allowTestPackages) add("-t")
            if (options.allowDowngrade) add("-d")
            if (options.autoGrantPermissions) add("-g")
            if (options.bypassLowTargetSdk && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                add("--bypass-low-target-sdk-block")
            }
            if (options.targetUserId >= 0) {
                add("--user")
                add(options.targetUserId.toString())
            }
        }.joinToString(" ")

        if (apks.size == 1) {
            val apk = apks[0]
            val size = apk.length()
            onProgress?.invoke("Streaming ${formatSize(size)} via Shizuku…")
            var res = ShizukuShell.execWithFileInput("pm install $baseFlags -S $size", apk, timeoutMs = 120_000L)
            if (res.isSuccess && res.stdout.contains("Success", ignoreCase = true)) {
                DiagnosticsLogStore.record(TAG, "Installed ${apk.name} (${size} B) flags=[$baseFlags]")
                return true to "Installed successfully via Shizuku"
            }

            // Retry with minimal flags if OEM/Android rejected an optional flag (e.g., -d on non-debuggable or -g)
            val err1 = res.combined.trim()
            val retryFlags = buildList {
                if (options.replaceExisting) add("-r")
                if (options.bypassLowTargetSdk && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    add("--bypass-low-target-sdk-block")
                }
                if (options.targetUserId >= 0) {
                    add("--user")
                    add(options.targetUserId.toString())
                }
            }.joinToString(" ")
            if (retryFlags != baseFlags) {
                onProgress?.invoke("Retrying with standard install flags…")
                res = ShizukuShell.execWithFileInput("pm install $retryFlags -S $size", apk, timeoutMs = 120_000L)
                if (res.isSuccess && res.stdout.contains("Success", ignoreCase = true)) {
                    DiagnosticsLogStore.record(TAG, "Installed ${apk.name} on standard retry")
                    return true to "Installed successfully via Shizuku"
                }
            }
            val finalErr = res.combined.trim().ifEmpty { err1.ifEmpty { "Exit code ${res.exitCode}" } }
            DiagnosticsLogStore.record(TAG, "Install failed (${apk.name}): ${finalErr.take(140)}")
            return false to finalErr
        }

        // Split APK session install
        onProgress?.invoke("Creating install session for ${apks.size} splits…")
        var createRes = ShizukuShell.exec("pm install-create $baseFlags 2>&1", timeoutMs = 20_000L)
        var sessionId = SESSION_ID_REGEX.find(createRes.combined)?.groupValues?.get(1)
        if (sessionId == null) {
            val fallbackFlags = buildList {
                if (options.replaceExisting) add("-r")
                if (options.targetUserId >= 0) {
                    add("--user")
                    add(options.targetUserId.toString())
                }
            }.joinToString(" ")
            createRes = ShizukuShell.exec("pm install-create $fallbackFlags 2>&1", timeoutMs = 20_000L)
            sessionId = SESSION_ID_REGEX.find(createRes.combined)?.groupValues?.get(1)
                ?: return false to "Session create failed: ${createRes.combined.trim()}"
        }

        apks.forEachIndexed { idx, apk ->
            onProgress?.invoke("Streaming split ${idx + 1}/${apks.size} (${formatSize(apk.length())})…")
            val wr = ShizukuShell.execWithFileInput(
                "pm install-write -S ${apk.length()} $sessionId split_$idx.apk -",
                apk,
                timeoutMs = 120_000L
            )
            if (!wr.isSuccess && !wr.stdout.contains("Success", ignoreCase = true)) {
                ShizukuShell.exec("pm install-abandon $sessionId 2>/dev/null || true")
                return false to "Split $idx write failed: ${wr.combined.trim()}"
            }
        }

        onProgress?.invoke("Committing split install…")
        val commitRes = ShizukuShell.exec("pm install-commit $sessionId 2>&1", timeoutMs = 120_000L)
        return if (commitRes.isSuccess && commitRes.stdout.contains("Success", ignoreCase = true)) {
            DiagnosticsLogStore.record(TAG, "Installed ${apks.size} split APKs cleanly")
            true to "Installed ${apks.size} split APKs successfully via Shizuku"
        } else {
            false to commitRes.combined.trim().ifEmpty { "Split install commit failed" }
        }
    }

    /**
     * Fallback to standard Android system package installer via FileProvider URI.
     */
    fun launchAndroidSystemInstaller(context: Context, apkFile: File): Boolean = runCatching {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apkFile)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        true
    }.getOrDefault(false)

    /**
     * Downloads and installs the native standalone Shizuku Package Installer plugin.
     */
    suspend fun downloadAndInstallNativePlugin(
        context: Context,
        onProgress: ((String) -> Unit)? = null
    ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        onProgress?.invoke("Fetching latest Shizuku Installer plugin…")
        val downloadUrl = resolveLatestPluginApkUrl() ?: NATIVE_PLUGIN_FALLBACK_APK
        onProgress?.invoke("Downloading native installer plugin…")
        val outDir = File(context.cacheDir, "plugin_downloads").apply { mkdirs() }
        val outFile = File(outDir, "shizuku_native_installer_plugin.apk")
        var conn: HttpURLConnection? = null
        try {
            conn = (URL(downloadUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 12_000
                readTimeout = 30_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "ShizukuXtra-Installer/1.0")
            }
            if (conn.responseCode !in 200..299) {
                return@withContext false to "Download failed (HTTP ${conn.responseCode})"
            }
            conn.inputStream.use { input ->
                FileOutputStream(outFile).use { output -> input.copyTo(output) }
            }
        } catch (t: Throwable) {
            runCatching { outFile.delete() }
            return@withContext false to "Download error: ${t.message ?: "Network error"}"
        } finally {
            conn?.disconnect()
        }

        if (!outFile.exists() || outFile.length() < 1024L) {
            runCatching { outFile.delete() }
            return@withContext false to "Downloaded plugin APK was invalid or empty"
        }

        // Officially bake the transparent arrow + line icon directly onto the plugin APK before installing
        val rebrandedFile = File(outDir, "shizuku_native_installer_rebranded.apk")
        var installTarget = outFile
        runCatching {
            onProgress?.invoke("Applying official Shizuku Installer icon…")
            val (flatIcon, fgIcon) = renderOfficialInstallerIconBitmaps(context)
            if (flatIcon != null && moe.shizuku.manager.cloner.AppSpaceEngine.rebrandApkIconAndSign(
                    context = context,
                    inputApk = outFile,
                    outputApk = rebrandedFile,
                    iconBitmap = flatIcon,
                    adaptiveFgBitmap = fgIcon
                )
            ) {
                installTarget = rebrandedFile
            }
        }

        return@withContext try {
            if (ShizukuShell.isAvailable()) {
                // Install strictly for primary User 0 so it never appears inside XtraSpace / Private Space
                val (ok, msg) = installFile(
                    context,
                    installTarget,
                    InstallOptions(replaceExisting = true, targetUserId = 0),
                    onProgress
                )
                if (ok) {
                    setPluginInstalled(true)
                    val spaceId = moe.shizuku.manager.cloner.AppSpaceEngine.getSavedSpaceUserId()
                    if (spaceId > 0) {
                        NATIVE_PLUGIN_KNOWN_PKGS.forEach { pkg ->
                            ShizukuShell.exec("pm uninstall --user $spaceId $pkg 2>/dev/null || true", timeoutMs = 6_000L)
                        }
                    }
                    true to "Installed native Shizuku Installer plugin!"
                } else {
                    false to msg
                }
            } else {
                val launched = launchAndroidSystemInstaller(context, installTarget)
                if (launched) {
                    setPluginInstalled(true)
                    true to "Opened Android installer for native Shizuku Installer plugin"
                } else {
                    false to "Start Shizuku to install silently"
                }
            }
        } finally {
            if (ShizukuShell.isAvailable()) {
                runCatching { outFile.delete() }
                runCatching { rebrandedFile.delete() }
            }
        }
    }

    private fun renderOfficialInstallerIconBitmaps(context: Context): Pair<android.graphics.Bitmap?, android.graphics.Bitmap?> {
        val drawable = androidx.core.content.ContextCompat.getDrawable(
            context,
            moe.shizuku.manager.R.drawable.ic_plugin_shizuku_installer
        )?.mutate() ?: return null to null

        fun renderAt(size: Int, padFrac: Float): android.graphics.Bitmap {
            val bmp = android.graphics.Bitmap.createBitmap(size, size, android.graphics.Bitmap.Config.ARGB_8888)
            val canvas = android.graphics.Canvas(bmp)
            val pad = (size * padFrac).toInt()
            drawable.setTint(android.graphics.Color.WHITE)
            drawable.setBounds(pad, pad, size - pad, size - pad)
            drawable.draw(canvas)
            return bmp
        }

        val flat = renderAt(512, 0.12f)
        val fg = renderAt(512, 0.24f)
        return flat to fg
    }

    private fun resolveLatestPluginApkUrl(): String? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL("https://api.github.com/repos/$NATIVE_PLUGIN_REPO/releases/latest")
                .openConnection() as HttpURLConnection).apply {
                connectTimeout = 8_000
                readTimeout = 10_000
                setRequestProperty("User-Agent", "ShizukuXtra-Installer/1.0")
                setRequestProperty("Accept", "application/vnd.github+json")
            }
            if (conn.responseCode !in 200..299) return null
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val assets = JSONObject(body).optJSONArray("assets") ?: return null
            for (i in 0 until assets.length()) {
                val a = assets.optJSONObject(i) ?: continue
                val name = a.optString("name")
                val url = a.optString("browser_download_url")
                if (name.endsWith(".apk", ignoreCase = true) && url.startsWith("https://")) {
                    return url
                }
            }
            null
        } catch (_: Throwable) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun containsNestedApks(file: File): Boolean = runCatching {
        ZipFile(file).use { z ->
            val entries = z.entries()
            while (entries.hasMoreElements()) {
                val n = entries.nextElement().name
                if (n.endsWith(".apk", ignoreCase = true)) return@use true
            }
            false
        }
    }.getOrDefault(false)

    private fun extractApksFromBundle(bundle: File, outDir: File): List<File> = runCatching {
        outDir.mkdirs()
        val results = mutableListOf<File>()
        ZipFile(bundle).use { z ->
            var idx = 0
            val entries = z.entries()
            while (entries.hasMoreElements()) {
                val e = entries.nextElement()
                if (e.isDirectory || !e.name.endsWith(".apk", ignoreCase = true)) continue
                val safe = e.name.substringAfterLast('/').replace(Regex("[^a-zA-Z0-9._-]"), "_")
                val target = File(outDir, "${idx++}_$safe")
                z.getInputStream(e).use { input ->
                    FileOutputStream(target).use { output -> input.copyTo(output) }
                }
                if (target.length() > 0L) results.add(target)
            }
        }
        results
    }.getOrDefault(emptyList())

    fun formatSize(bytes: Long): String = when {
        bytes >= 1_048_576L -> String.format("%.1f MB", bytes / 1_048_576.0)
        bytes >= 1024L -> String.format("%.1f KB", bytes / 1024.0)
        else -> "$bytes B"
    }
}
