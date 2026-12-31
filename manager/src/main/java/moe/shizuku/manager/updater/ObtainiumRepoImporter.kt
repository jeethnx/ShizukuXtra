package moe.shizuku.manager.updater

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.protection.ThreatIntelRepository
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Obtainium-compatible repository importer & curated community feed catalog.
 *
 * Parses standard Obtainium export JSON (`{ "apps": [ { "id", "url", "name", "author" } ] }`
 * or plain JSON arrays), validates every URL through [AppSourceRegistry.checkUrlSafety] +
 * [ThreatIntelRepository], and merges verified FOSS apps directly into [AppSourceRegistry].
 */
object ObtainiumRepoImporter {

    private const val PREF_OBTAINIUM_FEEDS = "updater_obtainium_feed_urls"
    private const val PREF_LAST_SCRAPE_MS = "updater_auto_scraper_last_ms"
    private const val PREF_LAST_SCRAPE_SUMMARY = "updater_auto_scraper_last_summary"
    private const val PREF_AUTO_SCRAPER_ENABLED = "updater_auto_scraper_enabled"

    /**
     * Built-in curated Obtainium-compatible upstream GitHub repositories that stay fresh automatically.
     */
    val DEFAULT_OBTAINIUM_APPS: List<Triple<String, String, String>> = listOf(
        Triple("Obtainium", "https://github.com/ImranR98/Obtainium", "dev.imranr.obtainium"),
        Triple("LocalSend", "https://github.com/localsend/localsend", "org.localsend.localsend_app"),
        Triple("Seal", "https://github.com/JunkFood02/Seal", "com.junkfood.seal"),
        Triple("NewPipe", "https://github.com/TeamNewPipe/NewPipe", "org.schabi.newpipe"),
        Triple("AntennaPod", "https://github.com/AntennaPod/AntennaPod", "de.danoeh.antennapod"),
        Triple("OuterTune", "https://github.com/OuterTune/OuterTune", "com.dd3boh.outertune"),
        Triple("Mihon", "https://github.com/mihonapp/mihon", "app.mihon"),
        Triple("Breezy Weather", "https://github.com/breezy-weather/breezy-weather", "org.breezyweather"),
        Triple("Kvaesitso Launcher", "https://github.com/MM2-0/Kvaesitso", "de.mm20.launcher2.release"),
        Triple("Canta (Shizuku Debloater)", "https://github.com/samolego/Canta", "io.github.samolego.canta"),
        Triple("Hail (Shizuku Freezer)", "https://github.com/aistra0528/Hail", "com.aistra.hail"),
        Triple("InstallWithOptions", "https://github.com/zacharee/InstallWithOptions", "dev.zwander.installwithoptions"),
        Triple("App Manager", "https://github.com/MuntashirAkon/AppManager", "io.github.muntashirakon.AppManager"),
        Triple("RethinkDNS", "https://github.com/celzero/rethink-app", "com.celzero.bravedns"),
        Triple("AdAway", "https://github.com/AdAway/AdAway", "org.adaway"),
        Triple("Aegis Authenticator", "https://github.com/beemdevelopment/Aegis", "com.beemdevelopment.aegis"),
        Triple("KeePassDX", "https://github.com/Kunzisoft/KeePassDX", "com.kunzisoft.keepass.free"),
        Triple("Ente Auth", "https://github.com/ente-io/ente", "io.ente.auth"),
        Triple("Bitwarden", "https://github.com/bitwarden/android", "com.x8bit.bitwarden"),
        Triple("Nextcloud", "https://github.com/nextcloud/android", "com.nextcloud.client"),
        Triple("Syncthing-Fork", "https://github.com/Catfriend1/syncthing-android", "com.github.catfriend1.syncthingandroid"),
        Triple("KDE Connect", "https://github.com/KDE/kdeconnect-android", "org.kde.kdeconnect_tp"),
        Triple("Obtainium Pack Index", "https://github.com/ImranR98/Obtainium-Emporium", ""),
        Triple("Thunderbird Android", "https://github.com/thunderbird/thunderbird-android", "net.thunderbird.android"),
        Triple("FairEmail", "https://github.com/M66B/FairEmail", "eu.faircode.email"),
        Triple("LibreTube", "https://github.com/libre-tube/LibreTube", "com.github.libretube"),
        Triple("Read You", "https://github.com/Ashinch/ReadYou", "me.ash.reader"),
        Triple("Organic Maps", "https://github.com/organicmaps/organicmaps", "app.organicmaps"),
        Triple("Fossify Gallery", "https://github.com/FossifyOrg/Gallery", "org.fossify.gallery"),
        Triple("Fossify File Manager", "https://github.com/FossifyOrg/File-Manager", "org.fossify.filemanager")
    )

    data class ScrapeResult(
        val reposAdded: Int,
        val reposBlocked: Int,
        val blocklistsSynced: Int,
        val blocklistRules: Int,
        val feedsChecked: Int
    ) {
        val summary: String
            get() = "Added $reposAdded repo(s), blocked $reposBlocked unsafe, synced $blocklistsSynced blocklist(s) ($blocklistRules rules)"
    }

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    fun isAutoScraperEnabled(): Boolean =
        ShizukuSettings.getPreferences()?.getBoolean(PREF_AUTO_SCRAPER_ENABLED, true) ?: true

    fun setAutoScraperEnabled(enabled: Boolean) {
        ShizukuSettings.getPreferences()?.edit()?.putBoolean(PREF_AUTO_SCRAPER_ENABLED, enabled)?.apply()
    }

    fun getLastScrapeMs(): Long =
        ShizukuSettings.getPreferences()?.getLong(PREF_LAST_SCRAPE_MS, 0L) ?: 0L

    fun getLastScrapeSummary(): String =
        ShizukuSettings.getPreferences()?.getString(PREF_LAST_SCRAPE_SUMMARY, "Not scraped yet").orEmpty()

    fun getConfiguredFeedUrls(): List<String> {
        val raw = ShizukuSettings.getPreferences()?.getString(PREF_OBTAINIUM_FEEDS, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val u = arr.optString(i).trim()
                    if (u.startsWith("https://")) add(u)
                }
            }
        }.getOrDefault(emptyList())
    }

    fun addFeedUrl(url: String): Pair<Boolean, String> {
        val clean = url.trim()
        if (!clean.startsWith("https://", ignoreCase = true)) {
            return false to "Only HTTPS Obtainium JSON feed URLs are allowed"
        }
        val safety = AppSourceRegistry.checkUrlSafety(clean)
        if (safety != null) {
            return false to "Blocked feed URL: $safety"
        }
        val cur = getConfiguredFeedUrls().toMutableSet()
        cur.add(clean)
        val arr = JSONArray()
        cur.sorted().forEach { arr.put(it) }
        ShizukuSettings.getPreferences()?.edit()?.putString(PREF_OBTAINIUM_FEEDS, arr.toString())?.apply()
        return true to "Added Obtainium JSON feed for background scraping"
    }

    /**
     * Parses Obtainium export JSON text (either `{ "apps": [...] }` or `[...]`)
     * and adds safe HTTPS apps directly into [AppSourceRegistry].
     */
    fun importObtainiumJson(jsonText: String): Pair<Int, Int> {
        val appsArray = runCatching {
            val trimmed = jsonText.trim()
            if (trimmed.startsWith("[")) JSONArray(trimmed)
            else JSONObject(trimmed).optJSONArray("apps") ?: JSONArray()
        }.getOrNull() ?: return 0 to 0

        val existingUrls = AppSourceRegistry.getAllSources().map { it.url.trimEnd('/').lowercase() }.toMutableSet()
        var added = 0
        var blocked = 0

        for (i in 0 until appsArray.length().coerceAtMost(250)) {
            val obj = appsArray.optJSONObject(i) ?: continue
            val url = obj.optString("url").trim()
            if (url.isEmpty() || !url.startsWith("https://", ignoreCase = true)) continue
            val norm = url.trimEnd('/').lowercase()
            if (norm in existingUrls) continue

            val safety = AppSourceRegistry.checkUrlSafety(url)
            if (safety != null) {
                blocked++
                continue
            }
            val name = obj.optString("name").ifBlank {
                obj.optString("id").substringAfterLast('.').ifBlank {
                    url.substringAfter("://").substringAfter('/')
                }
            }
            val author = obj.optString("author").ifBlank { "Obtainium Feed" }
            val (ok, _) = AppSourceRegistry.addCustomSource(
                name = name,
                rawUrl = url,
                description = "Imported via Obtainium ($author)"
            )
            if (ok) {
                existingUrls.add(norm)
                added++
            }
        }
        return added to blocked
    }

    /**
     * Full background scrape pass:
     * 1. Seeds curated Obtainium FOSS repositories (idempotent — skips already present URLs)
     * 2. Pulls any user-configured Obtainium JSON feed URLs
     * 3. Refreshes Threat-Intel & danger-repository blocklists
     */
    suspend fun runFullScrape(context: android.content.Context): ScrapeResult = withContext(Dispatchers.IO) {
        var added = 0
        var blocked = 0
        var feedsChecked = 0

        val existingUrls = AppSourceRegistry.getAllSources().map { it.url.trimEnd('/').lowercase() }.toMutableSet()

        // 1. Ensure curated Obtainium FOSS catalog entries are registered
        for ((name, url, pkg) in DEFAULT_OBTAINIUM_APPS) {
            if (!url.startsWith("https://")) continue
            val norm = url.trimEnd('/').lowercase()
            if (norm in existingUrls) continue
            if (AppSourceRegistry.checkUrlSafety(url) != null) {
                blocked++
                continue
            }
            val desc = if (pkg.isNotBlank()) "Curated Obtainium FOSS repo · $pkg" else "Curated Obtainium repo index"
            val (ok, _) = AppSourceRegistry.addCustomSource(name, url, desc)
            if (ok) {
                existingUrls.add(norm)
                added++
            }
        }

        // 2. Scrape user-configured Obtainium JSON feeds
        val feeds = getConfiguredFeedUrls()
        for (feedUrl in feeds) {
            feedsChecked++
            val body = runCatching {
                val req = Request.Builder().url(feedUrl).header("User-Agent", "ShizukuXtra-RepoScraper/1.0").build()
                client.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) resp.body?.string() else null
                }
            }.getOrNull()
            if (!body.isNullOrBlank()) {
                val (a, b) = importObtainiumJson(body)
                added += a
                blocked += b
            }
        }

        // 3. Refresh Threat Intel & danger-repository blocklists
        val (okFeeds, totalRules) = runCatching {
            ThreatIntelRepository.syncEnabledRepositories(context)
        }.getOrDefault(0 to ThreatIntelRepository.getTotalLoadedDomains())

        val result = ScrapeResult(
            reposAdded = added,
            reposBlocked = blocked,
            blocklistsSynced = okFeeds,
            blocklistRules = totalRules,
            feedsChecked = feedsChecked
        )
        ShizukuSettings.getPreferences()?.edit()
            ?.putLong(PREF_LAST_SCRAPE_MS, System.currentTimeMillis())
            ?.putString(PREF_LAST_SCRAPE_SUMMARY, result.summary)
            ?.apply()
        result
    }
}
