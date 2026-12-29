package moe.shizuku.manager.plugins.linkinterceptor

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.core.net.toUri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.protection.ThreatIntelRepository
import moe.shizuku.manager.updater.AppSourceRegistry
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLDecoder
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Native Shizuku Link Interceptor Engine:
 * - Strips 70+ advertising, analytics, referral, and social tracking query parameters
 * - Unwraps redirect wrappers (Facebook, Instagram, Google, Reddit, Outlook SafeLinks, YouTube)
 * - Optionally expands shortlinks (t.co, bit.ly, tinyurl, amzn.to, etc.) via safe HEAD trace
 * - Screens destination domains against ThreatIntelRepository & danger-repo blocklists
 * - Persists lightweight local history & stats, and forwards cleanly to the user's chosen browser
 */
object LinkInterceptorEngine {

    private const val ALIAS_CLASS = "moe.shizuku.manager.plugins.linkinterceptor.LinkInterceptorAlias"
    private const val PREF_PLUGIN_INSTALLED = "plugin_link_interceptor_installed"
    private const val PREF_TARGET_BROWSER = "link_interceptor_target_browser"
    private const val PREF_SILENT_TOAST = "link_interceptor_silent_toast"
    private const val PREF_UNWRAP_SHORTLINKS = "link_interceptor_unwrap_shortlinks"
    private const val PREF_BLOCK_THREATS = "link_interceptor_block_threats"
    private const val PREF_UPGRADE_HTTPS = "link_interceptor_upgrade_https"
    private const val PREF_HISTORY_JSON = "link_interceptor_history_json"
    private const val PREF_STAT_CLEANED = "link_interceptor_stat_cleaned"
    private const val PREF_STAT_TRACKERS = "link_interceptor_stat_trackers"
    private const val PREF_STAT_BLOCKED = "link_interceptor_stat_blocked"

    const val TARGET_BROWSER_ASK = "ASK"

    enum class LinkVerdict(val label: String) {
        SAFE("Safe"),
        CAUTION("Caution"),
        DANGER("Threat Blocked")
    }

    data class BrowserOption(
        val packageName: String,
        val label: String
    )

    data class ProcessedLink(
        val originalUrl: String,
        val cleanedUrl: String,
        val strippedParams: List<String>,
        val redirectHops: List<String>,
        val verdict: LinkVerdict,
        val verdictReason: String,
        val finalHost: String,
        val upgradedToHttps: Boolean
    )

    data class HistoryEntry(
        val timestampMs: Long,
        val originalUrl: String,
        val cleanedUrl: String,
        val strippedCount: Int,
        val verdict: LinkVerdict,
        val reason: String
    )

    private val EXACT_TRACKER_PARAMS = setOf(
        "fbclid", "gclid", "gbraid", "wbraid", "dclid", "msclkid", "yclid", "twclid", "ttclid",
        "li_fat_id", "epik", "rb_clickid", "wickedid", "igshid", "igsh", "si", "mc_cid", "mc_eid",
        "mkt_tok", "_hsenc", "_hsmi", "hsctatracking", "vero_id", "vero_conv", "oly_enc_id",
        "oly_anon_id", "ref_src", "ref_url", "ref", "referrer", "source_ve_path", "ab_channel",
        "feature", "pp", "spm", "scm", "trk", "trackingid", "tracking_id", "share_id", "share_from",
        "share_token", "share_link_id", "share_app_id", "sharer_id", "s_cid", "cid", "icid",
        "ncid", "ocid", "sr_share", "ito", "cmpid", "campaign_id", "ad_id", "adset_id",
        "clickid", "click_id", "irclickid", "irgwc", "gclsrc", "zanpid", "awc", "aff_id",
        "affiliate_id", "partner_id", "subid", "sub_id", "scid", "sscid", "sref", "s_kwcid",
        "ef_id", "elqtrackid", "elq", "elqaid", "elqat", "elqcampaignid", "piwik_campaign",
        "piwik_kwd", "pk_campaign", "pk_kwd", "pk_source", "pk_medium", "pk_content",
        "mtm_campaign", "mtm_kwd", "mtm_source", "mtm_medium", "mtm_content", "mtm_group",
        "hsa_acc", "hsa_cam", "hsa_grp", "hsa_ad", "hsa_src", "hsa_net", "hsa_ver", "hsa_la",
        "hsa_ol", "hsa_kw", "hsa_mt", "hsa_tgt", "guccounter", "guce_referrer", "guce_referrer_sig",
        "ck_subscriber_id", "_openstat", "ymclid", "ysclid", "frommarket", "wt_mc",
        "wt_zmc", "ns_mchannel", "ns_source", "ns_campaign", "ns_linkname", "ns_fee",
        "__twitter_impression", "cxt", "cn", "t", "s", "st", "dib", "dib_tag", "psc", "qid", "sr",
        "tag", "linkcode", "linkid", "ascsubtag", "th", "crid", "sprefix", "content-id"
    )

    private val TRACKER_PREFIXES = listOf(
        "utm_", "pf_rd_", "pd_rd_", "hsa_", "mtm_", "pk_", "mc_", "fb_", "ig_", "ga_", "wt_",
        "ns_", "oly_", "vero_", "stm_", "itm_", "sc_", "smid", "cm_mmc", "cm_sp"
    )

    private val SHORTLINK_HOSTS = setOf(
        "t.co", "bit.ly", "bitly.com", "tinyurl.com", "goo.gl", "ow.ly", "buff.ly",
        "is.gd", "v.gd", "rb.gy", "cutt.ly", "shorturl.at", "tiny.cc", "rebrand.ly",
        "amzn.to", "a.co", "youtu.be", "redd.it", "vm.tiktok.com", "vt.tiktok.com",
        "fb.me", "lnkd.in", "dlvr.it", "ift.tt", "trib.al", "spr.ly", "shr.lc", "kutt.it"
    )

    private val REDIRECT_WRAPPERS: Map<String, List<String>> = mapOf(
        "l.facebook.com" to listOf("u"),
        "lm.facebook.com" to listOf("u"),
        "m.facebook.com" to listOf("u"),
        "l.instagram.com" to listOf("u"),
        "www.google.com" to listOf("q", "url"),
        "google.com" to listOf("q", "url"),
        "out.reddit.com" to listOf("url"),
        "www.youtube.com" to listOf("q"),
        "youtube.com" to listOf("q"),
        "click.redditmail.com" to listOf("url"),
        "nam01.safelinks.protection.outlook.com" to listOf("url"),
        "eur01.safelinks.protection.outlook.com" to listOf("url"),
        "apc01.safelinks.protection.outlook.com" to listOf("url"),
        "statics.teams.cdn.office.net" to listOf("url"),
        "slack-redir.net" to listOf("url"),
        "vk.com" to listOf("to")
    )

    private val noRedirectClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }

    fun isPluginInstalled(context: Context): Boolean {
        val pref = ShizukuSettings.getPreferences()?.getBoolean(PREF_PLUGIN_INSTALLED, false) ?: false
        return pref || isInterceptorEnabled(context)
    }

    fun installPlugin() {
        ShizukuSettings.getPreferences()?.edit()?.putBoolean(PREF_PLUGIN_INSTALLED, true)?.apply()
    }

    fun uninstallPlugin(context: Context) {
        setInterceptorEnabled(context, false)
        ShizukuSettings.getPreferences()?.edit()?.putBoolean(PREF_PLUGIN_INSTALLED, false)?.apply()
    }

    fun isInterceptorEnabled(context: Context): Boolean {
        val cn = ComponentName(context, ALIAS_CLASS)
        val state = runCatching { context.packageManager.getComponentEnabledSetting(cn) }
            .getOrDefault(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT)
        return state == PackageManager.COMPONENT_ENABLED_STATE_ENABLED
    }

    fun setInterceptorEnabled(context: Context, enabled: Boolean): Boolean {
        if (enabled) installPlugin()
        val cn = ComponentName(context, ALIAS_CLASS)
        val newState = if (enabled) {
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        } else {
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        }
        return runCatching {
            context.packageManager.setComponentEnabledSetting(
                cn,
                newState,
                PackageManager.DONT_KILL_APP
            )
            true
        }.getOrDefault(false)
    }

    fun getTargetBrowser(): String =
        ShizukuSettings.getPreferences()?.getString(PREF_TARGET_BROWSER, "").orEmpty()

    fun setTargetBrowser(pkg: String) {
        ShizukuSettings.getPreferences()?.edit()?.putString(PREF_TARGET_BROWSER, pkg)?.apply()
    }

    fun isSilentToastMode(): Boolean =
        ShizukuSettings.getPreferences()?.getBoolean(PREF_SILENT_TOAST, true) ?: true

    fun setSilentToastMode(enabled: Boolean) {
        ShizukuSettings.getPreferences()?.edit()?.putBoolean(PREF_SILENT_TOAST, enabled)?.apply()
    }

    fun isUnwrapShortlinks(): Boolean =
        ShizukuSettings.getPreferences()?.getBoolean(PREF_UNWRAP_SHORTLINKS, true) ?: true

    fun setUnwrapShortlinks(enabled: Boolean) {
        ShizukuSettings.getPreferences()?.edit()?.putBoolean(PREF_UNWRAP_SHORTLINKS, enabled)?.apply()
    }

    fun isBlockThreats(): Boolean =
        ShizukuSettings.getPreferences()?.getBoolean(PREF_BLOCK_THREATS, true) ?: true

    fun setBlockThreats(enabled: Boolean) {
        ShizukuSettings.getPreferences()?.edit()?.putBoolean(PREF_BLOCK_THREATS, enabled)?.apply()
    }

    fun isUpgradeHttps(): Boolean =
        ShizukuSettings.getPreferences()?.getBoolean(PREF_UPGRADE_HTTPS, false) ?: false

    fun setUpgradeHttps(enabled: Boolean) {
        ShizukuSettings.getPreferences()?.edit()?.putBoolean(PREF_UPGRADE_HTTPS, enabled)?.apply()
    }

    fun getTotalCleanedCount(): Int =
        ShizukuSettings.getPreferences()?.getInt(PREF_STAT_CLEANED, 0) ?: 0

    fun getTotalTrackersStripped(): Int =
        ShizukuSettings.getPreferences()?.getInt(PREF_STAT_TRACKERS, 0) ?: 0

    fun getTotalThreatsBlocked(): Int =
        ShizukuSettings.getPreferences()?.getInt(PREF_STAT_BLOCKED, 0) ?: 0

    fun openDefaultBrowserSettings(context: Context): Boolean {
        return runCatching {
            context.startActivity(
                Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            )
            true
        }.getOrDefault(false)
    }

    /**
     * Lists installed web browsers on the device, strictly excluding Shizuku Xtra itself.
     */
    fun getInstalledBrowsers(context: Context): List<BrowserOption> {
        val pm = context.packageManager
        val probe = Intent(Intent.ACTION_VIEW, "https://example.com".toUri()).apply {
            addCategory(Intent.CATEGORY_BROWSABLE)
        }
        val flags = PackageManager.MATCH_ALL
        val resolved = runCatching { pm.queryIntentActivities(probe, flags) }.getOrDefault(emptyList())
        return resolved
            .mapNotNull { ri ->
                val pkg = ri.activityInfo?.packageName ?: return@mapNotNull null
                if (pkg == context.packageName) return@mapNotNull null
                val label = runCatching { ri.loadLabel(pm).toString() }.getOrDefault(pkg)
                BrowserOption(pkg, label)
            }
            .distinctBy { it.packageName }
            .sortedBy { it.label.lowercase(Locale.ROOT) }
    }

    /**
     * Extracts the first http(s) URL from freeform shared text or returns trimmed raw URL.
     */
    fun extractUrlFromText(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val regex = Regex("""https?://[^\s<>"]+""", RegexOption.IGNORE_CASE)
        val found = regex.find(trimmed)?.value?.trimEnd('.', ',', ')', ']', ';')
        if (found != null) return found
        if (!trimmed.contains(' ') && trimmed.contains('.') && !trimmed.contains("://")) {
            return "https://$trimmed"
        }
        return null
    }

    /**
     * Fast synchronous local tracker stripping + redirect wrapper unwrapping (no network).
     * Used by both Link Interceptor and Clipboard Guardian's auto-scrub feature.
     */
    fun stripTrackersLocally(rawUrl: String, upgradeHttps: Boolean = isUpgradeHttps()): Pair<String, List<String>> {
        var current = rawUrl.trim()
        val stripped = mutableListOf<String>()

        // Unwrap known redirect wrapper URLs (up to 3 nested layers)
        repeat(3) {
            val uri = runCatching { current.toUri() }.getOrNull() ?: return@repeat
            val host = uri.host?.lowercase(Locale.ROOT).orEmpty()
            val candidateParams = REDIRECT_WRAPPERS[host]
                ?: if (host.endsWith(".safelinks.protection.outlook.com")) listOf("url") else null
            if (candidateParams != null) {
                val path = uri.path.orEmpty().lowercase(Locale.ROOT)
                val isWrapperPath = when {
                    host.contains("google.") -> path == "/url" || path == "/amp/s"
                    host.contains("youtube.") -> path == "/redirect"
                    host == "vk.com" -> path == "/away.php"
                    else -> true
                }
                if (isWrapperPath) {
                    val inner = candidateParams.firstNotNullOfOrNull { p -> uri.getQueryParameter(p) }
                    if (!inner.isNullOrBlank() && (inner.startsWith("http://", true) || inner.startsWith("https://", true))) {
                        stripped.add("wrapper:$host")
                        current = runCatching { URLDecoder.decode(inner, "UTF-8") }.getOrDefault(inner)
                        return@repeat
                    }
                }
            }
        }

        val uri = runCatching { current.toUri() }.getOrNull() ?: return current to stripped
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: "https"
        val finalScheme = if (upgradeHttps && scheme == "http") "https" else scheme
        val host = uri.host?.lowercase(Locale.ROOT).orEmpty()

        val rawQueryNames = runCatching { uri.queryParameterNames }.getOrDefault(emptySet())
        if (rawQueryNames.isEmpty() && finalScheme == scheme) {
            return current to stripped
        }

        val builder = uri.buildUpon().scheme(finalScheme).clearQuery()
        for (name in rawQueryNames) {
            val lower = name.lowercase(Locale.ROOT)
            val isTwitterSpecific = (lower == "s" || lower == "t") &&
                (host.contains("twitter.com") || host.contains("x.com"))
            val isAmazonSpecific = (lower == "tag" || lower == "th" || lower == "psc" || lower == "qid" || lower == "sr") &&
                host.contains("amazon.")
            val isGenericTracker = when {
                lower == "s" || lower == "t" -> isTwitterSpecific
                lower == "tag" || lower == "th" || lower == "psc" || lower == "qid" || lower == "sr" -> isAmazonSpecific
                lower in EXACT_TRACKER_PARAMS -> true
                TRACKER_PREFIXES.any { lower.startsWith(it) } -> true
                else -> false
            }
            if (isGenericTracker) {
                stripped.add(name)
            } else {
                uri.getQueryParameters(name).forEach { value ->
                    builder.appendQueryParameter(name, value)
                }
            }
        }
        return builder.build().toString() to stripped
    }

    /**
     * Full async pipeline: wrapper unwrap -> optional shortlink redirect expansion ->
     * tracker stripping -> ThreatIntel & danger-repo safety check.
     */
    suspend fun processUrl(
        rawUrl: String,
        expandShortlinks: Boolean = isUnwrapShortlinks(),
        recordHistory: Boolean = true
    ): ProcessedLink = withContext(Dispatchers.IO) {
        val original = rawUrl.trim()
        val hops = mutableListOf(original)
        var working = original

        val (afterWrap, wrapStripped) = stripTrackersLocally(working, upgradeHttps = false)
        if (afterWrap != working) {
            working = afterWrap
            hops.add(working)
        }

        // Expand known shortlinks safely via HEAD (no body downloaded, max 5 hops)
        if (expandShortlinks) {
            var current = working
            var hopCount = 0
            while (hopCount < 5) {
                val host = runCatching { current.toUri().host?.lowercase(Locale.ROOT).orEmpty() }.getOrDefault("")
                if (host !in SHORTLINK_HOSTS && hopCount == 0) break
                val nextUrl = resolveSingleRedirect(current) ?: break
                if (nextUrl == current) break
                current = nextUrl
                hops.add(current)
                hopCount++
                val nextHost = runCatching { current.toUri().host?.lowercase(Locale.ROOT).orEmpty() }.getOrDefault("")
                if (nextHost !in SHORTLINK_HOSTS) break
            }
            working = current
        }

        val wasHttp = working.startsWith("http://", ignoreCase = true)
        val upgrade = isUpgradeHttps()
        val (cleaned, finalStripped) = stripTrackersLocally(working, upgradeHttps = upgrade)
        val allStripped = (wrapStripped + finalStripped).distinct()
        val upgraded = wasHttp && cleaned.startsWith("https://", ignoreCase = true)

        val finalHost = runCatching { cleaned.toUri().host?.lowercase(Locale.ROOT).orEmpty() }.getOrDefault("")

        // Multi-layer threat assessment
        var verdict = LinkVerdict.SAFE
        var reason = if (allStripped.isNotEmpty()) {
            "Clean destination · stripped ${allStripped.size} tracker(s)"
        } else {
            "Clean destination · no threats detected"
        }

        val threatHit = if (finalHost.isNotBlank()) ThreatIntelRepository.classifyDomain(finalHost) else null
        val dangerRepoHit = AppSourceRegistry.checkUrlSafety(cleaned)

        when {
            threatHit != null && (threatHit.isMalware || threatHit.category.name.contains("PHISH", true)) -> {
                verdict = LinkVerdict.DANGER
                reason = "Flagged by Threat Intel (${threatHit.category.label}): $finalHost"
            }
            dangerRepoHit != null && !dangerRepoHit.contains("HTTPS", ignoreCase = true) -> {
                verdict = LinkVerdict.DANGER
                reason = dangerRepoHit
            }
            threatHit != null -> {
                verdict = LinkVerdict.CAUTION
                reason = "Ad/Tracker domain (${threatHit.category.label}): $finalHost"
            }
            finalHost.startsWith("xn--") || finalHost.contains(".xn--") -> {
                verdict = LinkVerdict.CAUTION
                reason = "Punycode internationalized domain ($finalHost) — verify spelling carefully"
            }
            cleaned.startsWith("http://", ignoreCase = true) -> {
                verdict = LinkVerdict.CAUTION
                reason = "Unencrypted HTTP link (not HTTPS)"
            }
        }

        val result = ProcessedLink(
            originalUrl = original,
            cleanedUrl = cleaned,
            strippedParams = allStripped,
            redirectHops = hops.distinct(),
            verdict = verdict,
            verdictReason = reason,
            finalHost = finalHost,
            upgradedToHttps = upgraded
        )

        if (recordHistory) {
            saveHistoryEntry(
                HistoryEntry(
                    timestampMs = System.currentTimeMillis(),
                    originalUrl = original,
                    cleanedUrl = cleaned,
                    strippedCount = allStripped.size,
                    verdict = verdict,
                    reason = reason
                )
            )
            val prefs = ShizukuSettings.getPreferences()
            if (prefs != null) {
                prefs.edit()
                    .putInt(PREF_STAT_CLEANED, getTotalCleanedCount() + 1)
                    .putInt(PREF_STAT_TRACKERS, getTotalTrackersStripped() + allStripped.size)
                    .putInt(
                        PREF_STAT_BLOCKED,
                        getTotalThreatsBlocked() + if (verdict == LinkVerdict.DANGER) 1 else 0
                    )
                    .apply()
            }
        }

        result
    }

    private fun resolveSingleRedirect(urlStr: String): String? {
        return runCatching {
            val req = Request.Builder()
                .url(urlStr)
                .head()
                .header("User-Agent", "Mozilla/5.0 (Linux; Android 15) AppleWebKit/537.36")
                .build()
            noRedirectClient.newCall(req).execute().use { resp ->
                if (resp.code in 300..399) {
                    val loc = resp.header("Location") ?: return null
                    if (loc.startsWith("http://", true) || loc.startsWith("https://", true)) {
                        loc
                    } else {
                        resp.request.url.resolve(loc)?.toString()
                    }
                } else {
                    null
                }
            }
        }.getOrNull()
    }

    /**
     * Forwards a cleaned URL directly to the user's preferred real browser (never looping back into Shizuku Xtra).
     * Returns the browser label opened, or null on failure.
     */
    fun forwardToBrowser(context: Context, cleanUrl: String): String? {
        val browsers = getInstalledBrowsers(context)
        val preferredPkg = getTargetBrowser()
        val chosen = when {
            preferredPkg == TARGET_BROWSER_ASK -> null
            preferredPkg.isNotBlank() -> browsers.firstOrNull { it.packageName == preferredPkg }
                ?: browsers.firstOrNull()
            else -> browsers.firstOrNull()
        }

        val viewIntent = Intent(Intent.ACTION_VIEW, cleanUrl.toUri()).apply {
            addCategory(Intent.CATEGORY_BROWSABLE)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

        if (chosen != null) {
            viewIntent.setPackage(chosen.packageName)
            val ok = runCatching { context.startActivity(viewIntent); true }.getOrDefault(false)
            if (ok) return chosen.label
        }

        // Fallback: chooser excluding Shizuku Xtra (or first available browser)
        val fallback = browsers.firstOrNull()
        if (fallback != null && preferredPkg != TARGET_BROWSER_ASK) {
            viewIntent.setPackage(fallback.packageName)
            if (runCatching { context.startActivity(viewIntent); true }.getOrDefault(false)) {
                return fallback.label
            }
        }

        val chooser = Intent.createChooser(
            Intent(Intent.ACTION_VIEW, cleanUrl.toUri()).apply { addCategory(Intent.CATEGORY_BROWSABLE) },
            "Open clean link with"
        ).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return if (runCatching { context.startActivity(chooser); true }.getOrDefault(false)) {
            "Browser"
        } else {
            null
        }
    }

    fun getHistory(): List<HistoryEntry> {
        val raw = ShizukuSettings.getPreferences()?.getString(PREF_HISTORY_JSON, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val verdict = runCatching { LinkVerdict.valueOf(o.optString("verdict")) }
                        .getOrDefault(LinkVerdict.SAFE)
                    add(
                        HistoryEntry(
                            timestampMs = o.optLong("ts"),
                            originalUrl = o.optString("orig"),
                            cleanedUrl = o.optString("clean"),
                            strippedCount = o.optInt("stripped"),
                            verdict = verdict,
                            reason = o.optString("reason")
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun saveHistoryEntry(entry: HistoryEntry) {
        val list = (listOf(entry) + getHistory()).take(50)
        val arr = JSONArray()
        list.forEach { e ->
            arr.put(
                JSONObject()
                    .put("ts", e.timestampMs)
                    .put("orig", e.originalUrl)
                    .put("clean", e.cleanedUrl)
                    .put("stripped", e.strippedCount)
                    .put("verdict", e.verdict.name)
                    .put("reason", e.reason)
            )
        }
        ShizukuSettings.getPreferences()?.edit()?.putString(PREF_HISTORY_JSON, arr.toString())?.apply()
    }

    fun clearHistory() {
        ShizukuSettings.getPreferences()?.edit()?.remove(PREF_HISTORY_JSON)?.apply()
    }
}
