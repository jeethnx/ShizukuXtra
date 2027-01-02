package moe.shizuku.manager.plugins.clipboard

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.PersistableBundle
import android.provider.Settings
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.view.inputmethod.InputMethodManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.utils.ShizukuShell
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore
import java.text.SimpleDateFormat
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Native Shizuku Clipboard Guardian Engine:
 * - Classifies copied text locally (OTPs, API keys/tokens, payment cards, crypto seeds, URLs)
 * - Auto-wipes clipboard safely on a user-configured timer (with Android 13+ EXTRA_IS_SENSITIVE)
 * - Locks background apps out of READ_CLIPBOARD via privileged Shizuku `cmd appops` while
 *   automatically preserving enabled keyboards (IMEs) and Shizuku Xtra
 * - Stores an optional Keystore AES-GCM encrypted Quick-Vault for non-sensitive recent clips
 */
object ClipboardGuardianEngine {

    private const val PREF_PLUGIN_INSTALLED = "plugin_clipboard_guardian_installed"
    private const val PREF_GUARDIAN_ENABLED = "clipboard_guardian_enabled"
    private const val PREF_AUTO_WIPE_SEC = "clipboard_guardian_auto_wipe_sec"
    private const val PREF_SENSITIVE_ONLY = "clipboard_guardian_sensitive_only"
    private const val PREF_AUTO_SCRUB_URLS = "clipboard_guardian_auto_scrub_urls"
    private const val PREF_VAULT_ENABLED = "clipboard_guardian_vault_enabled"
    private const val PREF_PEEP_GUARD_ENABLED = "clipboard_guardian_peep_guard"
    private const val PREF_ALERT_DIRECT_PASTES = "clipboard_guardian_alert_direct_pastes"
    private const val PREF_PRESERVE_LINKED_CLIPBOARDS = "clipboard_guardian_preserve_linked"
    private const val PREF_PEEP_ALERTS_JSON = "clipboard_guardian_peep_alerts_json"
    private const val PREF_LAST_OP_TS_MS = "clipboard_guardian_last_op_ts_ms"
    private const val PREF_STAT_SNOOPS_BLOCKED = "clipboard_guardian_stat_snoops_blocked"
    private const val PREF_VAULT_ENC_DATA = "clipboard_guardian_vault_enc"
    private const val PREF_HISTORY_ENC_DATA = "clipboard_guardian_history_enc"
    private const val PREF_STAT_WIPED = "clipboard_guardian_stat_wiped"
    private const val PREF_STAT_SECRETS = "clipboard_guardian_stat_secrets"
    private const val PREF_STAT_SCRUBBED = "clipboard_guardian_stat_scrubbed"
    private const val KEYSTORE_ALIAS = "shizuku_xtra_clipboard_vault_aes"
    const val ACTION_HISTORY_UPDATED = "moe.shizuku.manager.clipboard.ACTION_HISTORY_UPDATED"

    /**
     * Known cross-device / Link to Windows / linked-clipboard packages preserved automatically
     * so Clipboard Guardian never breaks phone-to-PC or cross-device clipboard sync.
     */
    val LINKED_CLIPBOARD_PACKAGES: Set<String> = setOf(
        // Microsoft Link to Windows / Phone Link / Cross-Device
        "com.microsoft.appmanager",
        "com.microsoft.yourphone",
        "com.microsoft.crossdevice",
        "com.microsoft.windowsintune.companyportal",
        // Samsung Link to Windows, Multi Control, Continuity, Flow & Clipboard UI
        "com.samsung.android.mdx",
        "com.samsung.android.mdx.kit",
        "com.samsung.android.mdx.quickboard",
        "com.samsung.android.app.sharelive",
        "com.samsung.android.mdecservice",
        "com.samsung.android.clipboarduiservice",
        "com.samsung.android.honeyboard",
        "com.samsung.android.samsungflow",
        "com.samsung.android.scloud",
        // Google / Pixel Cross-Device, Gboard & System Intelligence
        "com.google.android.gms",
        "com.google.android.crossdevice",
        "com.google.android.inputmethod.latin",
        "com.google.android.as",
        "com.google.android.ext.services",
        // Popular third-party linked-clipboard tools
        "org.kde.kdeconnect_tp",
        "com.pushbullet.android",
        "com.joaomgcd.join",
        "com.localsend.localsend_app"
    )

    private val SYSTEM_CLIPBOARD_EXEMPT: Set<String> = setOf(
        "android",
        "com.android.systemui",
        "com.android.clipboard"
    )

    val WIPE_DELAY_OPTIONS: List<Pair<Int, String>> = listOf(
        0 to "Off (Protect)",
        15 to "15s",
        30 to "30s",
        60 to "60s",
        120 to "2m",
        300 to "5m"
    )

    enum class ClipCategory(val label: String, val isSensitive: Boolean) {
        OTP("OTP / 2FA", true),
        SECRET("Secret / Token", true),
        CARD("Payment Card", true),
        CRYPTO("Crypto Key", true),
        URL("Link", false),
        TEXT("Text", false)
    }

    data class VaultEntry(
        val id: Long,
        val timestampMs: Long,
        val text: String,
        val category: ClipCategory
    )

    data class AppClipAccess(
        val packageName: String,
        val appLabel: String,
        val mode: String, // "allow", "ignore", "deny", "default"
        val isIme: Boolean,
        val isLinked: Boolean = false
    )

    data class PasteAlertEvent(
        val timestampMs: Long,
        val packageName: String,
        val appLabel: String,
        val procState: String,
        val blocked: Boolean,
        val isDirectPaste: Boolean
    )

    // Live transient countdown state shared between service and UI
    @Volatile
    var pendingWipeAtMs: Long = 0L

    @Volatile
    var pendingClipCategory: ClipCategory = ClipCategory.TEXT

    fun isPluginInstalled(): Boolean {
        val pref = ShizukuSettings.getPreferences()?.getBoolean(PREF_PLUGIN_INSTALLED, false) ?: false
        return pref || ClipboardGuardianService.isRunning || isGuardianEnabled()
    }

    fun installPlugin() {
        ShizukuSettings.getPreferences()?.edit()?.putBoolean(PREF_PLUGIN_INSTALLED, true)?.apply()
    }

    fun uninstallPlugin(context: Context) {
        ClipboardGuardianService.stop(context)
        ShizukuSettings.getPreferences()?.edit()?.putBoolean(PREF_PLUGIN_INSTALLED, false)?.apply()
    }

    fun isGuardianEnabled(): Boolean =
        ShizukuSettings.getPreferences()?.getBoolean(PREF_GUARDIAN_ENABLED, false) ?: false

    fun setGuardianEnabled(enabled: Boolean) {
        if (enabled) installPlugin()
        ShizukuSettings.getPreferences()?.edit()?.putBoolean(PREF_GUARDIAN_ENABLED, enabled)?.apply()
    }

    // Default 0 = Protect without wiping clipboard; auto-logs encrypted until user wipes
    fun getAutoWipeSeconds(): Int =
        ShizukuSettings.getPreferences()?.getInt(PREF_AUTO_WIPE_SEC, 0) ?: 0

    fun setAutoWipeSeconds(seconds: Int) {
        ShizukuSettings.getPreferences()?.edit()?.putInt(PREF_AUTO_WIPE_SEC, seconds)?.apply()
    }

    fun isProtectWithoutWiping(): Boolean = getAutoWipeSeconds() == 0

    fun isPeepGuardEnabled(): Boolean =
        ShizukuSettings.getPreferences()?.getBoolean(PREF_PEEP_GUARD_ENABLED, true) ?: true

    fun setPeepGuardEnabled(enabled: Boolean) {
        ShizukuSettings.getPreferences()?.edit()?.putBoolean(PREF_PEEP_GUARD_ENABLED, enabled)?.apply()
    }

    fun isAlertOnDirectPaste(): Boolean =
        ShizukuSettings.getPreferences()?.getBoolean(PREF_ALERT_DIRECT_PASTES, true) ?: true

    fun setAlertOnDirectPaste(enabled: Boolean) {
        ShizukuSettings.getPreferences()?.edit()?.putBoolean(PREF_ALERT_DIRECT_PASTES, enabled)?.apply()
    }

    fun isPreserveLinkedClipboards(): Boolean =
        ShizukuSettings.getPreferences()?.getBoolean(PREF_PRESERVE_LINKED_CLIPBOARDS, true) ?: true

    fun setPreserveLinkedClipboards(enabled: Boolean) {
        ShizukuSettings.getPreferences()?.edit()?.putBoolean(PREF_PRESERVE_LINKED_CLIPBOARDS, enabled)?.apply()
    }

    fun getSnoopsBlockedCount(): Int =
        ShizukuSettings.getPreferences()?.getInt(PREF_STAT_SNOOPS_BLOCKED, 0) ?: 0

    private fun incrementSnoopsBlocked() {
        val prefs = ShizukuSettings.getPreferences() ?: return
        prefs.edit().putInt(PREF_STAT_SNOOPS_BLOCKED, getSnoopsBlockedCount() + 1).apply()
    }

    fun isSensitiveOnlyWipe(): Boolean =
        ShizukuSettings.getPreferences()?.getBoolean(PREF_SENSITIVE_ONLY, false) ?: false

    fun setSensitiveOnlyWipe(enabled: Boolean) {
        ShizukuSettings.getPreferences()?.edit()?.putBoolean(PREF_SENSITIVE_ONLY, enabled)?.apply()
    }

    fun isAutoScrubUrls(): Boolean =
        ShizukuSettings.getPreferences()?.getBoolean(PREF_AUTO_SCRUB_URLS, true) ?: true

    fun setAutoScrubUrls(enabled: Boolean) {
        ShizukuSettings.getPreferences()?.edit()?.putBoolean(PREF_AUTO_SCRUB_URLS, enabled)?.apply()
    }

    fun isVaultEnabled(): Boolean =
        ShizukuSettings.getPreferences()?.getBoolean(PREF_VAULT_ENABLED, true) ?: true

    fun setVaultEnabled(enabled: Boolean) {
        ShizukuSettings.getPreferences()?.edit()?.putBoolean(PREF_VAULT_ENABLED, enabled)?.apply()
    }

    fun getWipedCount(): Int =
        ShizukuSettings.getPreferences()?.getInt(PREF_STAT_WIPED, 0) ?: 0

    fun getSecretsProtectedCount(): Int =
        ShizukuSettings.getPreferences()?.getInt(PREF_STAT_SECRETS, 0) ?: 0

    fun getUrlsScrubbedCount(): Int =
        ShizukuSettings.getPreferences()?.getInt(PREF_STAT_SCRUBBED, 0) ?: 0

    fun recordWipe(wasSensitive: Boolean) {
        val prefs = ShizukuSettings.getPreferences() ?: return
        prefs.edit()
            .putInt(PREF_STAT_WIPED, getWipedCount() + 1)
            .putInt(PREF_STAT_SECRETS, getSecretsProtectedCount() + if (wasSensitive) 1 else 0)
            .apply()
    }

    fun recordUrlScrubbed() {
        val prefs = ShizukuSettings.getPreferences() ?: return
        prefs.edit().putInt(PREF_STAT_SCRUBBED, getUrlsScrubbedCount() + 1).apply()
    }

    /**
     * Classifies copied text locally with zero network requests.
     */
    fun classifyClip(rawText: String, clipDescription: ClipDescription? = null): ClipCategory {
        val text = rawText.trim()
        if (text.isEmpty()) return ClipCategory.TEXT

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val isExplicitSensitive = clipDescription?.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE, false) == true
            if (isExplicitSensitive) return ClipCategory.SECRET
        }

        // URL check first (so long query strings aren't confused with passwords)
        if (Regex("""^https?://\S+$""", RegexOption.IGNORE_CASE).matches(text)) {
            return ClipCategory.URL
        }

        // Payment card (13-19 digits with spaces/dashes passing Luhn check)
        val digitsOnly = text.replace(Regex("[\\s-]"), "")
        if (digitsOnly.length in 13..19 && digitsOnly.all { it.isDigit() } && passesLuhn(digitsOnly)) {
            return ClipCategory.CARD
        }

        // OTP / 2FA codes (4 to 8 digits, optionally formatted like 123-456 or 123 456)
        if (Regex("""^\d{4,8}$""").matches(text) || Regex("""^\d{3}[\s-]\d{3}$""").matches(text)) {
            return ClipCategory.OTP
        }

        // Crypto addresses / seed phrases
        if (Regex("""^0x[a-fA-F0-9]{40}$""").matches(text) ||
            Regex("""^(bc1|[13])[a-zA-HJ-NP-Z0-9]{25,62}$""").matches(text)
        ) {
            return ClipCategory.CRYPTO
        }
        val words = text.split(Regex("\\s+")).filter { it.isNotEmpty() }
        if ((words.size == 12 || words.size == 24) && words.all { Regex("^[a-z]{3,10}$").matches(it) }) {
            return ClipCategory.CRYPTO
        }

        // API keys, JWTs, PEM blocks, Bearer tokens, high-entropy passwords
        if (text.startsWith("-----BEGIN ", ignoreCase = true) ||
            text.startsWith("eyJ") && text.count { it == '.' } == 2 ||
            Regex("""^(sk|pk|rk|ghp|gho|ghu|ghs|glpat|xoxb|xoxp|AKIA|AIza)[A-Za-z0-9_\-]{12,}$""").matches(text) ||
            text.startsWith("Bearer ", ignoreCase = true)
        ) {
            return ClipCategory.SECRET
        }

        // Strong password heuristic: no spaces, 10..64 chars, has >=3 character classes (upper, lower, digit, symbol)
        if (!text.contains(' ') && !text.contains('\n') && text.length in 10..64) {
            var classes = 0
            if (text.any { it.isLowerCase() }) classes++
            if (text.any { it.isUpperCase() }) classes++
            if (text.any { it.isDigit() }) classes++
            if (text.any { !it.isLetterOrDigit() }) classes++
            if (classes >= 3 && !text.contains('/') && !text.contains('.')) {
                return ClipCategory.SECRET
            }
        }

        return ClipCategory.TEXT
    }

    private fun passesLuhn(digits: String): Boolean {
        var sum = 0
        var alt = false
        for (i in digits.length - 1 downTo 0) {
            var n = digits[i] - '0'
            if (alt) {
                n *= 2
                if (n > 9) n -= 9
            }
            sum += n
            alt = !alt
        }
        return sum % 10 == 0
    }

    fun maskPreview(raw: String, category: ClipCategory): String {
        val clean = raw.replace('\n', ' ').trim()
        if (!category.isSensitive) return clean.take(120)
        return when {
            clean.length <= 4 -> "••••"
            clean.length <= 10 -> "${clean.take(2)}••••${clean.takeLast(1)}"
            else -> "${clean.take(3)}••••••••${clean.takeLast(2)}"
        }
    }

    /**
     * Safely clears the system clipboard (uses API 28+ clearPrimaryClip plus silent empty fallback).
     */
    fun wipeClipboardNow(context: Context): Boolean {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return false
        pendingWipeAtMs = 0L
        val cleared = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                cm.clearPrimaryClip()
            } else {
                cm.setPrimaryClip(ClipData.newPlainText("", ""))
            }
            true
        }.getOrDefault(false)
        if (!cleared) {
            runCatching {
                val empty = ClipData.newPlainText("", "")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    empty.description.extras = PersistableBundle().apply {
                        putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
                    }
                }
                cm.setPrimaryClip(empty)
            }
        }
        return true
    }

    fun copyToClipboard(context: Context, text: String, markSensitive: Boolean = false) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        val clip = ClipData.newPlainText("Shizuku Clipboard Guardian", text)
        if (markSensitive && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            clip.description.extras = PersistableBundle().apply {
                putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
            }
        }
        cm.setPrimaryClip(clip)
    }

    // --- Privileged Shizuku READ_CLIPBOARD AppOps Lockdown ---

    fun getEnabledImePackages(context: Context): Set<String> {
        return runCatching {
            val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.enabledInputMethodList?.map { it.packageName }?.toSet().orEmpty()
        }.getOrDefault(emptySet())
    }

    fun getActiveAutofillPackage(context: Context): String? {
        return runCatching {
            val flat = Settings.Secure.getString(context.contentResolver, "autofill_service") ?: return@runCatching null
            ComponentName.unflattenFromString(flat)?.packageName
        }.getOrNull()
    }

    fun isLinkedClipboardPackage(packageName: String): Boolean = packageName in LINKED_CLIPBOARD_PACKAGES

    fun getTrustedClipboardPackages(context: Context): Set<String> = buildSet {
        add(context.packageName)
        addAll(SYSTEM_CLIPBOARD_EXEMPT)
        addAll(getEnabledImePackages(context))
        getActiveAutofillPackage(context)?.let { add(it) }
        if (isPreserveLinkedClipboards()) {
            addAll(LINKED_CLIPBOARD_PACKAGES)
        }
    }

    suspend fun loadUserAppsClipboardAccess(context: Context): List<AppClipAccess> = withContext(Dispatchers.IO) {
        val pm = context.packageManager
        val imes = getEnabledImePackages(context)

        // Batch-fetch current READ_CLIPBOARD modes in a single fast Shizuku shell command!
        val modeMap = mutableMapOf<String, String>()
        if (ShizukuShell.isAvailable()) {
            val res = ShizukuShell.exec("cmd appops query-op READ_CLIPBOARD ignore; echo '---DENY---'; cmd appops query-op READ_CLIPBOARD deny")
            if (res.isSuccess) {
                var inDeny = false
                res.stdout.lineSequence().forEach { rawLine ->
                    val line = rawLine.trim()
                    if (line == "---DENY---") {
                        inDeny = true
                    } else if (line.isNotEmpty() && !line.contains(' ') && line.contains('.')) {
                        modeMap[line] = if (inDeny) "deny" else "ignore"
                    }
                }
            }
        }

        @Suppress("DEPRECATION")
        val apps = runCatching { pm.getInstalledApplications(0) }.getOrDefault(emptyList())
        apps.filter {
            it.packageName != context.packageName &&
                (((it.flags and ApplicationInfo.FLAG_SYSTEM) == 0) || it.packageName in LINKED_CLIPBOARD_PACKAGES)
        }
            .map { ai ->
                val label = runCatching { ai.loadLabel(pm).toString() }.getOrDefault(ai.packageName)
                val mode = modeMap[ai.packageName] ?: "allow"
                AppClipAccess(
                    packageName = ai.packageName,
                    appLabel = label,
                    mode = mode,
                    isIme = ai.packageName in imes,
                    isLinked = isLinkedClipboardPackage(ai.packageName)
                )
            }
            .sortedWith(
                compareByDescending<AppClipAccess> { it.mode == "ignore" || it.mode == "deny" }
                    .thenByDescending { it.isLinked }
                    .thenBy { it.appLabel.lowercase(Locale.ROOT) }
            )
    }

    suspend fun setAppClipboardMode(packageName: String, block: Boolean): Pair<Boolean, String> =
        withContext(Dispatchers.IO) {
            if (!ShizukuShell.isAvailable()) {
                return@withContext false to "Start Shizuku first to enforce READ_CLIPBOARD AppOps"
            }
            val mode = if (block) "ignore" else "allow"
            val res = ShizukuShell.exec("cmd appops set ${ShizukuShell.shellQuote(packageName)} READ_CLIPBOARD $mode")
            if (res.isSuccess) {
                true to if (block) "Blocked $packageName from reading clipboard" else "Allowed $packageName clipboard access"
            } else {
                false to (res.stderr.ifBlank { "AppOps command failed" })
            }
        }

    suspend fun lockAllBackgroundUserApps(context: Context): Pair<Int, String> = withContext(Dispatchers.IO) {
        if (!ShizukuShell.isAvailable()) {
            return@withContext 0 to "Start Shizuku first to lock background apps"
        }
        val trusted = getTrustedClipboardPackages(context)
        val pm = context.packageManager
        @Suppress("DEPRECATION")
        val targets = runCatching { pm.getInstalledApplications(0) }.getOrDefault(emptyList())
            .filter { (it.flags and ApplicationInfo.FLAG_SYSTEM) == 0 }
            .map { it.packageName }
            .filter { it !in trusted }

        if (targets.isEmpty()) return@withContext 0 to "No untrusted user apps to lock"
        val script = targets.joinToString("\n") { pkg ->
            "cmd appops set ${ShizukuShell.shellQuote(pkg)} READ_CLIPBOARD ignore"
        }
        val res = ShizukuShell.exec(script)
        if (res.isSuccess) {
            val suffix = if (isPreserveLinkedClipboards()) {
                "keyboards, autofill & linked clipboards preserved"
            } else {
                "keyboards & autofill preserved"
            }
            targets.size to "Locked ${targets.size} app(s) ($suffix)"
        } else {
            0 to (res.stderr.ifBlank { "Failed to lock apps" })
        }
    }

    // --- Real-time Peeping-Tom & Paste Sentinel (via Shizuku appops) ---

    fun getPasteAlerts(): List<PasteAlertEvent> {
        val raw = ShizukuSettings.getPreferences()?.getString(PREF_PEEP_ALERTS_JSON, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    add(
                        PasteAlertEvent(
                            timestampMs = o.optLong("ts"),
                            packageName = o.optString("pkg"),
                            appLabel = o.optString("lbl"),
                            procState = o.optString("st"),
                            blocked = o.optBoolean("blk"),
                            isDirectPaste = o.optBoolean("dir")
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    fun clearPasteAlerts() {
        ShizukuSettings.getPreferences()?.edit()?.remove(PREF_PEEP_ALERTS_JSON)?.apply()
    }

    private fun appendPasteAlert(context: Context, event: PasteAlertEvent) {
        val current = getPasteAlerts()
        // Dedup identical package+timestamp
        if (current.any { it.packageName == event.packageName && it.timestampMs == event.timestampMs }) return
        val updated = (listOf(event) + current).take(60)
        val arr = JSONArray()
        updated.forEach { e ->
            arr.put(
                JSONObject()
                    .put("ts", e.timestampMs)
                    .put("pkg", e.packageName)
                    .put("lbl", e.appLabel)
                    .put("st", e.procState)
                    .put("blk", e.blocked)
                    .put("dir", e.isDirectPaste)
            )
        }
        ShizukuSettings.getPreferences()?.edit()?.putString(PREF_PEEP_ALERTS_JSON, arr.toString())?.apply()
        if (event.blocked) incrementSnoopsBlocked()
        runCatching {
            context.sendBroadcast(android.content.Intent(ACTION_HISTORY_UPDATED).setPackage(context.packageName))
        }
    }

    /**
     * Scans Android AppOps `READ_CLIPBOARD` telemetry for newly occurred clipboard reads.
     * - Background/snooping reads (non `top-s`) by untrusted apps are INSTANTLY BLOCKED and returned.
     * - Direct foreground pastes (`top-s`) are NEVER blocked and returned as alerts if enabled.
     * - IME keyboards, active autofill, system clipboard UI, and Link to Windows / linked clipboards
     *   are automatically ignored so syncing and suggested pastes keep working seamlessly.
     */
    suspend fun scanForClipboardAccessEvents(context: Context): List<PasteAlertEvent> =
        withContext(Dispatchers.IO) {
            if (!ShizukuShell.isAvailable() || !isPeepGuardEnabled()) return@withContext emptyList()
            val res = ShizukuShell.exec("dumpsys appops --op READ_CLIPBOARD 2>/dev/null", timeoutMs = 6_000L)
            if (!res.isSuccess || res.stdout.isBlank()) return@withContext emptyList()

            val prefs = ShizukuSettings.getPreferences() ?: return@withContext emptyList()
            val prevMaxTs = prefs.getLong(PREF_LAST_OP_TS_MS, 0L)
            val isBaselineRun = prevMaxTs == 0L
            var newMaxTs = prevMaxTs

            val trusted = getTrustedClipboardPackages(context)
            val pm = context.packageManager
            val dateFmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
            val accessRegex = Regex("""Access:\s*\[([^\]]+)]\s*(\d{4}-\d{2}-\d{2}\s+\d{2}:\d{2}:\d{2}\.\d{3})""")

            val detected = mutableListOf<PasteAlertEvent>()
            var currentPkg = ""
            var inReadClip = false

            res.stdout.lineSequence().forEach { rawLine ->
                val trimmed = rawLine.trim()
                if (trimmed.startsWith("Package ") && trimmed.endsWith(":")) {
                    currentPkg = trimmed.removePrefix("Package ").removeSuffix(":").trim()
                    inReadClip = false
                } else if (trimmed.startsWith("READ_CLIPBOARD")) {
                    inReadClip = true
                } else if (trimmed.startsWith("Access:") && inReadClip && currentPkg.isNotEmpty()) {
                    val m = accessRegex.find(trimmed) ?: return@forEach
                    val stateTag = m.groupValues[1].trim()
                    val tsStr = m.groupValues[2]
                    val tsMs = runCatching { dateFmt.parse(tsStr)?.time ?: 0L }.getOrDefault(0L)
                    if (tsMs <= 0L) return@forEach
                    if (tsMs > newMaxTs) newMaxTs = tsMs
                    if (isBaselineRun || tsMs <= prevMaxTs) return@forEach
                    if (currentPkg in trusted) return@forEach

                    val isDirectForeground = stateTag.equals("top-s", ignoreCase = true)
                    val appLabel = runCatching {
                        val ai = pm.getApplicationInfo(currentPkg, 0)
                        ai.loadLabel(pm).toString()
                    }.getOrDefault(currentPkg)

                    if (isDirectForeground) {
                        if (isAlertOnDirectPaste()) {
                            val ev = PasteAlertEvent(tsMs, currentPkg, appLabel, stateTag, blocked = false, isDirectPaste = true)
                            appendPasteAlert(context, ev)
                            detected.add(ev)
                        }
                    } else {
                        // Instant peeping-tom block!
                        ShizukuShell.exec("cmd appops set ${ShizukuShell.shellQuote(currentPkg)} READ_CLIPBOARD ignore", timeoutMs = 4_000L)
                        val ev = PasteAlertEvent(tsMs, currentPkg, appLabel, stateTag, blocked = true, isDirectPaste = false)
                        appendPasteAlert(context, ev)
                        detected.add(ev)
                    }
                } else if (trimmed.isNotEmpty() && !trimmed.startsWith("Reject:") && !trimmed.startsWith("Access:") &&
                    !trimmed.startsWith("READ_CLIPBOARD") && rawLine.startsWith("      ")
                ) {
                    inReadClip = false
                }
            }

            if (newMaxTs > prevMaxTs || isBaselineRun) {
                prefs.edit().putLong(
                    PREF_LAST_OP_TS_MS,
                    if (newMaxTs > 0L) newMaxTs else System.currentTimeMillis()
                ).apply()
            }
            detected
        }

    suspend fun restoreAllClipboardDefaults(context: Context): Pair<Int, String> = withContext(Dispatchers.IO) {
        if (!ShizukuShell.isAvailable()) {
            return@withContext 0 to "Start Shizuku first to restore clipboard defaults"
        }
        val pm = context.packageManager
        @Suppress("DEPRECATION")
        val targets = runCatching { pm.getInstalledApplications(0) }.getOrDefault(emptyList())
            .filter { (it.flags and ApplicationInfo.FLAG_SYSTEM) == 0 }
            .map { it.packageName }
        if (targets.isEmpty()) return@withContext 0 to "No user apps found"
        val script = targets.joinToString("\n") { pkg -> "cmd appops set $pkg READ_CLIPBOARD default" }
        val res = ShizukuShell.exec(script)
        if (res.isSuccess) {
            targets.size to "Restored default clipboard access for ${targets.size} app(s)"
        } else {
            0 to (res.stderr.ifBlank { "Failed to restore defaults" })
        }
    }

    // --- Keystore AES-GCM Encrypted Local Quick-Vault ---

    private fun getOrCreateVaultKey(): SecretKey? = runCatching {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val existing = ks.getKey(KEYSTORE_ALIAS, null) as? SecretKey
        if (existing != null) return@runCatching existing
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        val spec = KeyGenParameterSpec.Builder(
            KEYSTORE_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        gen.init(spec)
        gen.generateKey()
    }.getOrNull()

    private fun encryptVaultJson(plain: String): String {
        val key = getOrCreateVaultKey() ?: return "PLAIN:" + Base64.encodeToString(plain.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        return runCatching {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key)
            val iv = cipher.iv
            val enc = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
            "GCM:" + Base64.encodeToString(iv, Base64.NO_WRAP) + ":" + Base64.encodeToString(enc, Base64.NO_WRAP)
        }.getOrElse {
            "PLAIN:" + Base64.encodeToString(plain.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        }
    }

    private fun decryptVaultJson(stored: String): String? {
        if (stored.startsWith("PLAIN:")) {
            return runCatching {
                String(Base64.decode(stored.removePrefix("PLAIN:"), Base64.NO_WRAP), Charsets.UTF_8)
            }.getOrNull()
        }
        if (stored.startsWith("GCM:")) {
            val parts = stored.removePrefix("GCM:").split(":")
            if (parts.size != 2) return null
            val key = getOrCreateVaultKey() ?: return null
            return runCatching {
                val iv = Base64.decode(parts[0], Base64.NO_WRAP)
                val data = Base64.decode(parts[1], Base64.NO_WRAP)
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
                String(cipher.doFinal(data), Charsets.UTF_8)
            }.getOrNull()
        }
        return null
    }

    fun getVaultEntries(): List<VaultEntry> {
        val raw = ShizukuSettings.getPreferences()?.getString(PREF_VAULT_ENC_DATA, null) ?: return emptyList()
        val jsonStr = decryptVaultJson(raw) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(jsonStr)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val cat = runCatching { ClipCategory.valueOf(o.optString("cat")) }.getOrDefault(ClipCategory.TEXT)
                    add(
                        VaultEntry(
                            id = o.optLong("id"),
                            timestampMs = o.optLong("ts"),
                            text = o.optString("text"),
                            category = cat
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    fun saveToVault(text: String, category: ClipCategory) {
        if (!isVaultEnabled() || category.isSensitive) return
        val trimmed = text.trim()
        if (trimmed.isEmpty() || trimmed.length > 4000) return
        val existing = getVaultEntries().filterNot { it.text == trimmed }
        val entry = VaultEntry(
            id = System.currentTimeMillis(),
            timestampMs = System.currentTimeMillis(),
            text = trimmed,
            category = category
        )
        persistVault((listOf(entry) + existing).take(25))
    }

    fun deleteVaultEntry(id: Long) {
        val updated = getVaultEntries().filterNot { it.id == id }
        persistVault(updated)
    }

    fun clearVault() {
        ShizukuSettings.getPreferences()?.edit()?.remove(PREF_VAULT_ENC_DATA)?.apply()
    }

    fun persistVault(entries: List<VaultEntry>) {
        val arr = JSONArray()
        entries.forEach { e ->
            arr.put(
                JSONObject()
                    .put("id", e.id)
                    .put("ts", e.timestampMs)
                    .put("text", e.text)
                    .put("cat", e.category.name)
            )
        }
        val enc = encryptVaultJson(arr.toString())
        ShizukuSettings.getPreferences()?.edit()?.putString(PREF_VAULT_ENC_DATA, enc)?.apply()
    }

    fun isVaultEncryptedHardwareBacked(): Boolean = getOrCreateVaultKey() != null

    // --- Auto-Fetched / Auto-Saved Clipboard History Log (Encrypted, Date & Time Stamped) ---

    fun getHistoryEntries(): List<VaultEntry> {
        val raw = ShizukuSettings.getPreferences()?.getString(PREF_HISTORY_ENC_DATA, null) ?: return emptyList()
        val jsonStr = decryptVaultJson(raw) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(jsonStr)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val cat = runCatching { ClipCategory.valueOf(o.optString("cat")) }.getOrDefault(ClipCategory.TEXT)
                    add(
                        VaultEntry(
                            id = o.optLong("id"),
                            timestampMs = o.optLong("ts"),
                            text = o.optString("text"),
                            category = cat
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    fun recordClipboardCopy(context: Context?, text: String, category: ClipCategory) {
        val trimmed = text.trim()
        if (trimmed.isEmpty() || trimmed.length > 6000) return
        val existing = getHistoryEntries()
        val top = existing.firstOrNull()
        val now = System.currentTimeMillis()
        // Avoid duplicate spam if the exact same top entry was just logged within 3 seconds
        if (top != null && top.text == trimmed && (now - top.timestampMs) < 3000L) return
        val filtered = existing.filterNot { it.text == trimmed }
        val entry = VaultEntry(
            id = now,
            timestampMs = now,
            text = trimmed,
            category = category
        )
        persistHistory((listOf(entry) + filtered).take(50))
        context?.let {
            runCatching {
                it.sendBroadcast(
                    android.content.Intent(ACTION_HISTORY_UPDATED).setPackage(it.packageName)
                )
            }
        }
    }

    fun autoFetchCurrentClipboard(context: Context): Boolean {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return false
        val clip = runCatching { cm.primaryClip }.getOrNull() ?: return false
        if (clip.itemCount <= 0) return false
        val text = runCatching { clip.getItemAt(0)?.coerceToText(context)?.toString().orEmpty() }.getOrDefault("")
        if (text.isBlank()) return false
        val cat = classifyClip(text, clip.description)
        val existingTop = getHistoryEntries().firstOrNull()
        if (existingTop != null && existingTop.text == text.trim()) return false
        recordClipboardCopy(context, text, cat)
        return true
    }

    fun deleteHistoryEntry(id: Long) {
        val updated = getHistoryEntries().filterNot { it.id == id }
        persistHistory(updated)
    }

    fun clearHistoryLog() {
        ShizukuSettings.getPreferences()?.edit()?.remove(PREF_HISTORY_ENC_DATA)?.apply()
    }

    private fun persistHistory(entries: List<VaultEntry>) {
        val arr = JSONArray()
        entries.forEach { e ->
            arr.put(
                JSONObject()
                    .put("id", e.id)
                    .put("ts", e.timestampMs)
                    .put("text", e.text)
                    .put("cat", e.category.name)
            )
        }
        val enc = encryptVaultJson(arr.toString())
        ShizukuSettings.getPreferences()?.edit()?.putString(PREF_HISTORY_ENC_DATA, enc)?.apply()
    }
}
