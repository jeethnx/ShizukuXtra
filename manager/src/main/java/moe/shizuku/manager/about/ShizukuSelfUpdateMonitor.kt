package moe.shizuku.manager.about

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.shizuku.manager.BuildConfig
import moe.shizuku.manager.apk.ShizukuPackageInstaller
import moe.shizuku.manager.utils.ShizukuShell
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Lightweight GitHub Release Repository Monitor for Shizuku Xtra.
 *
 * Triggered by press-and-holding the 3-dots About popup card.
 * Parses only bullet lines explicitly tagged with `New:` from the release body
 * so the "Check Update Features" dropdown displays solely the new additions.
 */
object ShizukuSelfUpdateMonitor {

    private const val REPO_LATEST_URL = "https://api.github.com/repos/jeethnx/ShizukuXtra/releases/latest"

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    data class UpdateInfo(
        val tagName: String,
        val title: String,
        val versionClean: String,
        val buildCode: Int?,
        val htmlUrl: String,
        val apkUrl: String?,
        val apkName: String?,
        val apkSizeBytes: Long,
        val newFeatures: List<String>,
        val isNewer: Boolean
    )

    suspend fun checkLatestRelease(): Result<UpdateInfo> = withContext(Dispatchers.IO) {
        runCatching {
            val req = Request.Builder()
                .url(REPO_LATEST_URL)
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "ShizukuXtra/${BuildConfig.VERSION_NAME}")
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    error("GitHub returned HTTP ${resp.code}")
                }
                val raw = resp.body?.string().orEmpty()
                val json = JSONObject(raw)
                val tag = json.optString("tag_name").trim()
                val title = json.optString("name", tag).trim()
                val body = json.optString("body", "")
                val htmlUrl = json.optString("html_url", "https://github.com/jeethnx/ShizukuXtra/releases")

                val versionClean = normalizeVersion(tag)
                val remoteBuild = Regex("""\bBuild\s+(\d+)\b""", RegexOption.IGNORE_CASE)
                    .find("$title $body")
                    ?.groupValues?.getOrNull(1)
                    ?.toIntOrNull()

                val assets = json.optJSONArray("assets")
                var chosenUrl: String? = null
                var chosenName: String? = null
                var chosenSize = 0L
                if (assets != null) {
                    var fallbackUrl: String? = null
                    var fallbackName: String? = null
                    var fallbackSize = 0L
                    for (i in 0 until assets.length()) {
                        val a = assets.optJSONObject(i) ?: continue
                        val name = a.optString("name")
                        val url = a.optString("browser_download_url")
                        val size = a.optLong("size", 0L)
                        if (!name.endsWith(".apk", ignoreCase = true) || url.isBlank()) continue
                        if (name.contains("release", ignoreCase = true)) {
                            chosenUrl = url
                            chosenName = name
                            chosenSize = size
                            break
                        } else if (fallbackUrl == null) {
                            fallbackUrl = url
                            fallbackName = name
                            fallbackSize = size
                        }
                    }
                    if (chosenUrl == null && fallbackUrl != null) {
                        chosenUrl = fallbackUrl
                        chosenName = fallbackName
                        chosenSize = fallbackSize
                    }
                }

                val isNewer = isRemoteNewer(
                    remoteVersion = versionClean,
                    remoteBuild = remoteBuild,
                    localVersion = normalizeVersion(BuildConfig.VERSION_NAME),
                    localBuild = BuildConfig.VERSION_CODE
                )

                val newFeatures = extractNewFeatures(body)
                UpdateInfo(
                    tagName = tag,
                    title = title,
                    versionClean = versionClean,
                    buildCode = remoteBuild,
                    htmlUrl = htmlUrl,
                    apkUrl = chosenUrl,
                    apkName = chosenName,
                    apkSizeBytes = chosenSize,
                    newFeatures = newFeatures,
                    isNewer = isNewer
                )
            }
        }
    }

    /**
     * Extracts ONLY lines containing the `New:` marker from the release body.
     * Supports formats like:
     * - New: AI Agent Bridge plugin
     * • New: Clipboard Peeping-Tom blocker
     * * **New:** Repository update monitor
     * New: Feature description
     */
    fun extractNewFeatures(releaseBody: String): List<String> {
        val markerRegex = Regex("""^\s*(?:[-*•]\s*)?(?:\*{1,2})?New:(?:\*{1,2})?\s*(.+)$""", RegexOption.IGNORE_CASE)
        return releaseBody
            .lineSequence()
            .mapNotNull { line ->
                val trimmed = line.trim()
                val match = markerRegex.matchEntire(trimmed) ?: return@mapNotNull null
                val content = match.groupValues[1]
                    .replace("**", "")
                    .trim()
                content.takeIf { it.isNotEmpty() }
            }
            .toList()
    }

    private fun normalizeVersion(raw: String): String {
        return raw.trim()
            .removePrefix("v")
            .removePrefix("V")
            .substringBefore("-")
            .trim()
    }

    private fun isRemoteNewer(
        remoteVersion: String,
        remoteBuild: Int?,
        localVersion: String,
        localBuild: Int
    ): Boolean {
        val rParts = remoteVersion.split('.').mapNotNull { it.toIntOrNull() }
        val lParts = localVersion.split('.').mapNotNull { it.toIntOrNull() }
        val maxLen = maxOf(rParts.size, lParts.size)
        for (i in 0 until maxLen) {
            val r = rParts.getOrElse(i) { 0 }
            val l = lParts.getOrElse(i) { 0 }
            if (r > l) return true
            if (r < l) return false
        }
        if (remoteBuild != null && remoteBuild > localBuild) return true
        return false
    }

    suspend fun downloadApk(
        context: Context,
        info: UpdateInfo,
        onProgress: (Int) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val url = info.apkUrl ?: error("No APK asset attached to ${info.tagName}")
            val safeName = (info.apkName ?: "shizuku-${info.tagName}.apk")
                .replace(Regex("""[^A-Za-z0-9._-]"""), "_")
            val dir = File(context.cacheDir, "self_update").apply { mkdirs() }
            dir.listFiles()?.forEach { old -> runCatching { old.delete() } }
            val target = File(dir, safeName)

            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "ShizukuXtra/${BuildConfig.VERSION_NAME}")
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("Download failed (HTTP ${resp.code})")
                val body = resp.body ?: error("Empty download response")
                val total = if (body.contentLength() > 0L) body.contentLength() else info.apkSizeBytes
                var downloaded = 0L
                var lastPct = -1
                body.byteStream().use { input ->
                    FileOutputStream(target).use { output ->
                        val buf = ByteArray(16 * 1024)
                        while (true) {
                            val read = input.read(buf)
                            if (read <= 0) break
                            output.write(buf, 0, read)
                            downloaded += read
                            if (total > 0L) {
                                val pct = ((downloaded * 100L) / total).toInt().coerceIn(0, 100)
                                if (pct != lastPct) {
                                    lastPct = pct
                                    withContext(Dispatchers.Main) { onProgress(pct) }
                                }
                            }
                        }
                    }
                }
            }
            target
        }
    }

    suspend fun installApk(context: Context, apkFile: File): Pair<Boolean, String> =
        withContext(Dispatchers.IO) {
            if (ShizukuShell.isAvailable()) {
                val (ok, msg) = ShizukuPackageInstaller.installFile(context, apkFile)
                if (ok) {
                    return@withContext true to msg.ifBlank { "Update installed via Shizuku Installer!" }
                }
            }
            // Fallback to standard Android package installer via FileProvider
            val ok = runCatching {
                val uri = FileProvider.getUriForFile(
                    context,
                    "${context.packageName}.fileprovider",
                    apkFile
                )
                val intent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, "application/vnd.android.package-archive")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                context.startActivity(intent)
                true
            }.getOrDefault(false)
            if (ok) {
                true to "Opened Android package installer"
            } else {
                false to "Could not launch installer for ${apkFile.name}"
            }
        }

    fun formatBytes(bytes: Long): String {
        if (bytes <= 0L) return ""
        val mb = bytes / (1024.0 * 1024.0)
        return String.format(Locale.US, "%.1f MB", mb)
    }
}
