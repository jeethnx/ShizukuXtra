package moe.shizuku.manager.lab

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL
import java.nio.charset.Charset
import java.util.Locale

/**
 * Zero-scroll browser URL detector & lightweight HTML text extractor for Screen X-Ray.
 *
 * When X-Ray detects a website URL in a browser's address bar, this fetches the HTML
 * directly in one shot (no scrolling required) and parses readable text, title, and headings.
 * If a page requires authentication, JS rendering, or fails to load, returns null so X-Ray
 * seamlessly falls back to fast Accessibility auto-scroll capture.
 */
object XrayWebFetcher {

    private const val CONNECT_TIMEOUT_MS = 5_000
    private const val READ_TIMEOUT_MS = 7_000
    private const val MAX_BYTES = 2 * 1024 * 1024 // 2 MB cap
    private const val MAX_REDIRECTS = 5
    private const val USER_AGENT =
        "Mozilla/5.0 (Linux; Android 15; Pixel 9) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Mobile Safari/537.36"

    private val BROWSER_URL_ID_HINTS = setOf(
        "url_bar",
        "mozac_browser_toolbar_url_view",
        "location_bar_edit_text",
        "url_field",
        "omnibox_text_field",
        "address_bar",
        "url_edit_text",
        "edit_url",
        "location_bar_text",
        "url_text",
        "search_box_text",
        "toolbar_url",
        "addressbar_url"
    )

    private val KNOWN_BROWSER_PACKAGES = setOf(
        "com.android.chrome",
        "com.chrome.beta",
        "com.chrome.dev",
        "com.chrome.canary",
        "org.chromium.chrome",
        "org.mozilla.firefox",
        "org.mozilla.firefox_beta",
        "org.mozilla.fenix",
        "org.mozilla.focus",
        "com.sec.android.app.sbrowser",
        "com.sec.android.app.sbrowser.beta",
        "com.brave.browser",
        "com.brave.browser_beta",
        "com.microsoft.emmx",
        "com.opera.browser",
        "com.opera.mini.native",
        "com.opera.gx",
        "com.vivaldi.browser",
        "com.duckduckgo.mobile.android",
        "com.kiwibrowser.browser",
        "app.vanadium.browser",
        "org.bromite.bromite",
        "com.cromite.cromite",
        "com.ecosia.android",
        "company.thebrowser.arc",
        "com.cloudmosa.puffinFree",
        "com.yandex.browser",
        "org.torproject.torbrowser"
    )

    private val FULL_URL_REGEX = Regex("""^https?://[^\s<>"']{3,2048}$""", RegexOption.IGNORE_CASE)
    private val BARE_DOMAIN_REGEX = Regex(
        """^(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z]{2,24}(?::\d{2,5})?(?:/[^\s<>"']*)?$""",
        RegexOption.IGNORE_CASE
    )
    private val NODE_TAG_REGEX = Regex("""<node [^>]+>""")
    private val RES_ID_ATTR_REGEX = Regex("""resource-id="([^"]+)"""")
    private val TEXT_ATTR_REGEX = Regex("""text="([^"]+)"""")

    private val STRIP_BLOCK_REGEX = Regex(
        """<(script|style|noscript|svg|template|iframe|canvas|head)\b[^>]*>[\s\S]*?</\1>""",
        RegexOption.IGNORE_CASE
    )
    private val COMMENT_REGEX = Regex("""<!--[\s\S]*?-->""")
    private val TITLE_REGEX = Regex("""<title\b[^>]*>([\s\S]*?)</title>""", RegexOption.IGNORE_CASE)
    private val META_DESC_REGEX = Regex(
        """<meta\b[^>]*name=["']description["'][^>]*content=["']([^"']+)["'][^>]*>""",
        RegexOption.IGNORE_CASE
    )
    private val BLOCK_TAG_REGEX = Regex(
        """</?(?:p|div|section|article|main|header|footer|aside|nav|h[1-6]|li|ul|ol|tr|td|th|br|hr|blockquote|pre|code|figure|figcaption|dd|dt)\b[^>]*>""",
        RegexOption.IGNORE_CASE
    )
    private val ANY_TAG_REGEX = Regex("""<[^>]+>""")
    private val MULTI_SPACE_REGEX = Regex("""[ \t\r\f\u00A0]+""")
    private val NUMERIC_ENTITY_REGEX = Regex("""&#(\d{1,7});""")
    private val HEX_ENTITY_REGEX = Regex("""&#x([0-9a-fA-F]{1,6});""")

    data class WebFetchResult(
        val url: String,
        val title: String,
        val lines: List<String>,
        val summary: String
    )

    fun isBrowserPackage(pkg: String): Boolean =
        pkg in KNOWN_BROWSER_PACKAGES ||
            pkg.contains("browser", ignoreCase = true) ||
            pkg.contains("chrome", ignoreCase = true) ||
            pkg.contains("firefox", ignoreCase = true) ||
            pkg.contains("fenix", ignoreCase = true)

    fun isAddressBarViewId(viewId: String?): Boolean {
        if (viewId.isNullOrBlank()) return false
        val shortId = viewId.substringAfterLast('/').lowercase(Locale.US)
        return shortId in BROWSER_URL_ID_HINTS ||
            (shortId.contains("url") && !shortId.contains("button") && !shortId.contains("icon") && !shortId.contains("menu"))
    }

    /**
     * Normalizes an address-bar string to a valid http(s) URL, or returns null if it's
     * a search phrase, internal scheme (chrome://, about:), or non-URL label.
     */
    fun normalizeUrl(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val trimmed = raw.trim().replace("\u200E", "").replace("\u200F", "")
        if (trimmed.isEmpty() || trimmed.contains(' ') || trimmed.contains('\n')) return null
        val lower = trimmed.lowercase(Locale.US)
        if (lower.startsWith("chrome://") ||
            lower.startsWith("about:") ||
            lower.startsWith("edge://") ||
            lower.startsWith("brave://") ||
            lower.startsWith("file://") ||
            lower.startsWith("content://") ||
            lower.startsWith("javascript:") ||
            lower.startsWith("data:") ||
            lower.startsWith("vivaldi://") ||
            lower.startsWith("opera://")
        ) return null

        val candidate = when {
            FULL_URL_REGEX.matches(trimmed) -> trimmed
            BARE_DOMAIN_REGEX.matches(trimmed) -> "https://$trimmed"
            else -> return null
        }

        return runCatching {
            val u = URL(candidate)
            val protocol = u.protocol.lowercase(Locale.US)
            if (protocol != "http" && protocol != "https") return null
            val host = u.host.lowercase(Locale.US)
            if (host.isBlank() || !host.contains('.')) return null
            if (host == "localhost" || host.endsWith(".local")) return null
            candidate
        }.getOrNull()
    }

    /**
     * Fallback URL detector for `uiautomator dump` XML when AccessibilityService is off.
     */
    fun detectBrowserUrlFromXml(xml: String, foregroundPackage: String): String? {
        if (xml.isBlank()) return null
        val isBrowser = isBrowserPackage(foregroundPackage)
        NODE_TAG_REGEX.findAll(xml).forEach { m ->
            val tag = m.value
            val rid = RES_ID_ATTR_REGEX.find(tag)?.groupValues?.getOrNull(1).orEmpty()
            val txt = TEXT_ATTR_REGEX.find(tag)?.groupValues?.getOrNull(1)
                ?.replace("&amp;", "&")
                ?.replace("&lt;", "<")
                ?.replace("&gt;", ">")
                ?.replace("&quot;", "\"")
                ?.replace("&apos;", "'")
                .orEmpty()
            if (txt.isBlank()) return@forEach
            if (isAddressBarViewId(rid)) {
                normalizeUrl(txt)?.let { return it }
            }
            if (isBrowser && FULL_URL_REGEX.matches(txt.trim())) {
                normalizeUrl(txt)?.let { return it }
            }
        }
        return null
    }

    /**
     * Fetches and extracts readable text from [rawUrl] in one HTTP request.
     * Returns null on error, non-HTML/text content, private hosts, or empty JS-only shells.
     */
    fun fetchPage(rawUrl: String): WebFetchResult? {
        var currentUrl = normalizeUrl(rawUrl) ?: return null
        var conn: HttpURLConnection? = null
        try {
            var redirects = 0
            while (redirects <= MAX_REDIRECTS) {
                val parsed = URL(currentUrl)
                if (isBlockedHost(parsed.host)) return null

                conn = (parsed.openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = false
                    connectTimeout = CONNECT_TIMEOUT_MS
                    readTimeout = READ_TIMEOUT_MS
                    requestMethod = "GET"
                    setRequestProperty("User-Agent", USER_AGENT)
                    setRequestProperty("Accept", "text/html,application/xhtml+xml,text/plain;q=0.9,*/*;q=0.1")
                    setRequestProperty("Accept-Language", "en-US,en;q=0.9")
                    setRequestProperty("Accept-Encoding", "identity")
                }

                val code = conn.responseCode
                if (code in 300..399) {
                    val loc = conn.getHeaderField("Location") ?: return null
                    conn.disconnect()
                    conn = null
                    currentUrl = normalizeUrl(URL(parsed, loc).toString()) ?: return null
                    redirects++
                    continue
                }
                if (code !in 200..299) return null

                val contentType = conn.contentType?.lowercase(Locale.US).orEmpty()
                val isText = contentType.contains("text/html") ||
                    contentType.contains("application/xhtml") ||
                    contentType.contains("text/plain") ||
                    contentType.isBlank()
                if (!isText) return null

                val charset = parseCharset(contentType)
                val body = readLimited(conn, charset) ?: return null
                if (body.length < 40) return null

                val isPlainText = contentType.contains("text/plain")
                val parsedResult = if (isPlainText) {
                    parsePlainText(currentUrl, body)
                } else {
                    parseHtml(currentUrl, body)
                } ?: return null

                // Reject empty / JS-wall / bot-check placeholders so we fall back to real rendered screen scroll
                val totalChars = parsedResult.lines.sumOf { it.length }
                val joinedLower = parsedResult.lines.take(8).joinToString(" ").lowercase(Locale.US)
                val looksBlocked = totalChars < 120 ||
                    (totalChars < 350 && (
                        joinedLower.contains("enable javascript") ||
                            joinedLower.contains("checking your browser") ||
                            joinedLower.contains("just a moment") ||
                            joinedLower.contains("access denied") ||
                            joinedLower.contains("sign in to continue")
                        ))
                if (looksBlocked) return null

                return parsedResult
            }
            return null
        } catch (_: Throwable) {
            return null
        } finally {
            runCatching { conn?.disconnect() }
        }
    }

    private fun isBlockedHost(host: String): Boolean {
        return runCatching {
            val addr = InetAddress.getByName(host)
            addr.isLoopbackAddress ||
                addr.isLinkLocalAddress ||
                addr.isSiteLocalAddress ||
                addr.isAnyLocalAddress ||
                addr.isMulticastAddress
        }.getOrDefault(true)
    }

    private fun parseCharset(contentType: String): Charset {
        val m = Regex("""charset=([a-zA-Z0-9._-]+)""").find(contentType)
        val name = m?.groupValues?.getOrNull(1)?.trim()
        return if (!name.isNullOrBlank()) {
            runCatching { Charset.forName(name) }.getOrDefault(Charsets.UTF_8)
        } else {
            Charsets.UTF_8
        }
    }

    private fun readLimited(conn: HttpURLConnection, charset: Charset): String? {
        val out = ByteArrayOutputStream()
        BufferedInputStream(conn.inputStream).use { input ->
            val buf = ByteArray(8192)
            var total = 0
            while (total < MAX_BYTES) {
                val read = input.read(buf, 0, minOf(buf.size, MAX_BYTES - total))
                if (read <= 0) break
                out.write(buf, 0, read)
                total += read
            }
        }
        return if (out.size() == 0) null else out.toString(charset.name())
    }

    private fun parsePlainText(url: String, body: String): WebFetchResult? {
        val lines = LinkedHashSet<String>()
        body.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .take(1500)
            .forEach { lines.add(it) }
        if (lines.isEmpty()) return null
        val summary = buildString {
            appendLine("=== Zero-Scroll Web Fast-Fetch (${lines.size} lines) ===")
            appendLine("URL: $url")
            appendLine()
            lines.take(120).forEach { appendLine("• $it") }
        }.trimEnd()
        return WebFetchResult(url = url, title = url, lines = lines.toList(), summary = summary)
    }

    private fun parseHtml(url: String, html: String): WebFetchResult? {
        val title = decodeEntities(
            TITLE_REGEX.find(html)?.groupValues?.getOrNull(1).orEmpty()
                .replace(ANY_TAG_REGEX, " ")
                .replace(MULTI_SPACE_REGEX, " ")
                .trim()
        )
        val metaDesc = decodeEntities(
            META_DESC_REGEX.find(html)?.groupValues?.getOrNull(1).orEmpty().trim()
        )

        val cleaned = html
            .replace(COMMENT_REGEX, " ")
            .replace(STRIP_BLOCK_REGEX, "\n")
            .replace(BLOCK_TAG_REGEX, "\n")
            .replace(ANY_TAG_REGEX, " ")

        val lines = LinkedHashSet<String>()
        if (title.isNotBlank()) lines.add(title)
        if (metaDesc.isNotBlank() && metaDesc.length >= 12) lines.add(metaDesc)

        cleaned.lineSequence().forEach { rawLine ->
            if (lines.size >= 1800) return@forEach
            val line = decodeEntities(rawLine)
                .replace(MULTI_SPACE_REGEX, " ")
                .trim()
            if (line.length >= 2) {
                lines.add(line)
            }
        }
        if (lines.isEmpty()) return null

        val summary = buildString {
            appendLine("=== Zero-Scroll Web Fast-Fetch (${lines.size} text blocks) ===")
            if (title.isNotBlank()) appendLine("Title: $title")
            appendLine("URL: $url")
            appendLine()
            lines.take(140).forEach { appendLine("• $it") }
        }.trimEnd()

        return WebFetchResult(
            url = url,
            title = title.ifBlank { url },
            lines = lines.toList(),
            summary = summary
        )
    }

    private fun decodeEntities(input: String): String {
        if (!input.contains('&')) return input
        var s = input
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&apos;", "'")
            .replace("&#39;", "'")
            .replace("&nbsp;", " ")
            .replace("&mdash;", "—")
            .replace("&ndash;", "–")
            .replace("&hellip;", "…")
            .replace("&lsquo;", "'")
            .replace("&rsquo;", "'")
            .replace("&ldquo;", "\"")
            .replace("&rdquo;", "\"")
            .replace("&copy;", "©")
            .replace("&reg;", "®")
            .replace("&trade;", "™")
            .replace("&middot;", "·")
            .replace("&bull;", "•")
            .replace("&rarr;", "→")
            .replace("&larr;", "←")
        s = NUMERIC_ENTITY_REGEX.replace(s) { m ->
            val cp = m.groupValues[1].toIntOrNull()
            if (cp != null && Character.isValidCodePoint(cp)) String(Character.toChars(cp)) else m.value
        }
        s = HEX_ENTITY_REGEX.replace(s) { m ->
            val cp = m.groupValues[1].toIntOrNull(16)
            if (cp != null && Character.isValidCodePoint(cp)) String(Character.toChars(cp)) else m.value
        }
        return s
    }
}
