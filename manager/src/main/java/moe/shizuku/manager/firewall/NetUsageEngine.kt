package moe.shizuku.manager.firewall

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.shizuku.manager.utils.ShizukuShell
import java.util.Locale

/**
 * Parses per-UID Wi-Fi and Mobile data usage from `dumpsys netstats` so users can
 * immediately identify data-hungry apps and toggle Firewall blocks in one tap.
 */
object NetUsageEngine {

    data class AppDataUsage(
        val uid: Int,
        val packageName: String,
        val appLabel: String,
        val wifiBytes: Long,
        val mobileBytes: Long,
        val totalBytes: Long,
        val isBlocked: Boolean
    )

    suspend fun loadTopDataConsumers(context: Context, limit: Int = 50): List<AppDataUsage> =
        withContext(Dispatchers.IO) {
            val out = ShizukuShell.exec("dumpsys netstats --uid 2>/dev/null || dumpsys netstats 2>/dev/null").stdout
            if (out.isBlank()) return@withContext emptyList()

            val wifiByUid = HashMap<Int, Long>()
            val mobileByUid = HashMap<Int, Long>()

            var currentNetworkType = ""
            val uidRegex = Regex("""uid=(\d+)""")
            val rbRegex = Regex("""rb=(\d+)""")
            val tbRegex = Regex("""tb=(\d+)""")
            val identTypeRegex = Regex("""type=(WIFI|MOBILE|\w+)""", RegexOption.IGNORE_CASE)

            for (rawLine in out.lineSequence()) {
                val line = rawLine.trim()
                if (line.startsWith("ident=") || line.contains("ident=[")) {
                    val m = identTypeRegex.find(line)
                    currentNetworkType = m?.groupValues?.get(1)?.uppercase(Locale.ROOT) ?: ""
                    continue
                }
                if (!line.contains("rb=") || !line.contains("tb=")) continue
                val uid = uidRegex.find(line)?.groupValues?.get(1)?.toIntOrNull() ?: continue
                if (uid < 10000) continue
                val rb = rbRegex.find(line)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
                val tb = tbRegex.find(line)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
                val bytes = rb + tb
                if (bytes <= 0L) continue

                when (currentNetworkType) {
                    "WIFI" -> wifiByUid[uid] = (wifiByUid[uid] ?: 0L) + bytes
                    "MOBILE" -> mobileByUid[uid] = (mobileByUid[uid] ?: 0L) + bytes
                    else -> wifiByUid[uid] = (wifiByUid[uid] ?: 0L) + bytes
                }
            }

            val allUids = (wifiByUid.keys + mobileByUid.keys)
            if (allUids.isEmpty()) return@withContext emptyList()

            val pm = context.packageManager
            val blocked = FirewallManager.getBlockedPackages()

            allUids.mapNotNull { uid ->
                val wifi = wifiByUid[uid] ?: 0L
                val mobile = mobileByUid[uid] ?: 0L
                val total = wifi + mobile
                if (total <= 0L) return@mapNotNull null

                val pkgs = runCatching { pm.getPackagesForUid(uid) }.getOrNull().orEmpty()
                val primaryPkg = pkgs.firstOrNull() ?: "uid:$uid"
                val label = if (pkgs.isNotEmpty()) {
                    runCatching {
                        val ai = pm.getApplicationInfo(primaryPkg, 0)
                        ai.loadLabel(pm).toString()
                    }.getOrDefault(primaryPkg)
                } else {
                    "UID $uid"
                }

                AppDataUsage(
                    uid = uid,
                    packageName = primaryPkg,
                    appLabel = label,
                    wifiBytes = wifi,
                    mobileBytes = mobile,
                    totalBytes = total,
                    isBlocked = pkgs.any { it in blocked }
                )
            }
                .sortedByDescending { it.totalBytes }
                .take(limit)
        }

    fun formatBytes(bytes: Long): String {
        if (bytes < 1024L) return "$bytes B"
        val kb = bytes / 1024.0
        if (kb < 1024.0) return String.format(Locale.US, "%.1f KB", kb)
        val mb = kb / 1024.0
        if (mb < 1024.0) return String.format(Locale.US, "%.1f MB", mb)
        val gb = mb / 1024.0
        return String.format(Locale.US, "%.2f GB", gb)
    }
}
