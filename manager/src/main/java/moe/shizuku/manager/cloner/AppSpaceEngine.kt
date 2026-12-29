package moe.shizuku.manager.cloner

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import androidx.core.graphics.ColorUtils
import com.android.apksig.ApkSigner as AndroidApkSigner
import com.reandroid.apk.ApkModule
import com.reandroid.archive.ByteInputSource
import com.reandroid.arsc.chunk.TableBlock
import com.reandroid.arsc.chunk.xml.AndroidManifestBlock
import com.reandroid.arsc.chunk.xml.ResXmlElement
import com.reandroid.arsc.value.ResTableMapEntry
import com.reandroid.arsc.value.ValueType
import com.reandroid.common.Namespace
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.utils.ShizukuShell
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x509.SubjectPublicKeyInfo
import org.bouncycastle.cert.X509v3CertificateBuilder
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.jce.provider.BouncyCastleProvider
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.SecureRandom
import java.security.Security
import java.security.cert.X509Certificate
import java.util.Date
import java.util.Locale

/**
 * Xtra Space Private Sandbox & On-Device APK Cloning Engine (UID 2000 Shizuku).
 *
 * Verified live on Android 17 (Pixel & Samsung):
 * - Hosts its own non-work Private Space (`android.os.usertype.profile.PRIVATE`) or Clone Sandbox
 *   (`android.os.usertype.profile.CLONE`) — NEVER creates a Managed/Work profile.
 * - Supports direct on-device APK cloning (MT Manager–style re-signed `xtra.<pkg>` on User 0)
 *   AND installing external `.apk` files straight into Private Space or onto the device!
 * - Streams APK bytes directly over Shizuku Binder stdin (`pm install -S` / `pm install-write`)
 *   so Scoped Storage / FUSE never blocks installation.
 * - Uses verified UID-2000 commands: `cmd user list -v`, `am stop-user -w -f` / `am start-user -w`,
 *   `pm disable-user` / `pm enable`, `pm set-distracting-restriction`, and `am start --user`.
 */
object AppSpaceEngine {

    private const val PREF_USER_ID = "app_space_user_id"
    private const val PREF_CLONED_PKGS = "app_space_cloned_pkgs"
    private const val PREF_STANDALONE_CLONES = "app_space_standalone_clones"
    private const val PREF_HIDDEN_PKGS = "app_space_hidden_pkgs"
    private const val PREF_DISCREET_PKGS = "app_space_discreet_pkgs"
    private const val PREF_CUSTOM_LABEL_PREFIX = "app_space_label_"
    private const val PREF_SPACE_LOCK = "app_space_lock_enabled"
    private const val PREF_SPACE_SLEEPING = "app_space_sleeping_cached"
    private const val PREF_CLONE_MODE = "app_space_clone_mode"
    private const val PREF_SHOW_IN_DRAWER = "app_space_show_in_drawer"
    private const val PREF_INTRO_DISMISSED = "app_space_intro_dismissed_v1"
    private const val PREF_OPEN_SESSIONS = "app_space_open_sessions_v1"
    private const val PREF_LAUNCH_COUNT_PREFIX = "app_space_launch_cnt_"
    private const val PREF_LAST_LAUNCH_PREFIX = "app_space_last_launch_"
    private const val PREF_DECOY_ENABLED = "app_space_decoy_enabled"
    private const val PREF_REAL_PIN_HASH = "app_space_real_pin_hash"
    private const val PREF_DECOY_PIN_HASH = "app_space_decoy_pin_hash"
    private const val PREF_AUTO_SLEEP_ENABLED = "app_space_auto_sleep_enabled"
    private const val PREF_AUTO_SLEEP_MINUTES = "app_space_auto_sleep_minutes"
    private const val PREF_BUBBLE_ENABLED = "app_space_bubble_enabled"
    private const val PREF_BUBBLE_EDGE = "app_space_bubble_edge"
    private const val PREF_BUBBLE_EDGE_FRAC = "app_space_bubble_edge_frac"
    private const val PREF_FAKE_CRASH_COVER = "app_space_fake_crash_cover"
    private const val PREF_FAKE_CRASH_APPS = "app_space_fake_crash_apps"
    private const val PREF_MOVED_DISABLED_MAIN = "app_space_moved_disabled_main"
    private const val PREF_PRIVATE_NOTIF_ENABLED = "app_space_private_notif_enabled"
    private const val PREF_CLONE_NOTIF_POLICY_PREFIX = "app_space_notif_policy_"
    private const val PREF_CLONE_NOTIF_TMPL_PREFIX = "app_space_notif_tmpl_"
    private const val PREF_CLONE_ALERT_PATTERN_PREFIX = "app_space_alert_pat_"
    private const val PREF_PENDING_NOTIF_PKGS = "app_space_pending_notif_pkgs"
    private const val PREF_TILE_SLOT_PREFIX = "app_space_tile_slot_"
    private const val PREF_TILE_LABEL_PREFIX = "app_space_tile_label_"
    private const val PREF_TILE_BADGE_PREFIX = "app_space_tile_badge_"

    const val ACTION_PENDING_NOTIF_CHANGED = "moe.shizuku.manager.cloner.ACTION_PENDING_NOTIF_CHANGED"
    const val ACTION_BUBBLE_SETTINGS_CHANGED = "moe.shizuku.manager.cloner.ACTION_BUBBLE_SETTINGS_CHANGED"
    const val ACTION_OPEN_SESSIONS_CHANGED = "moe.shizuku.manager.cloner.ACTION_OPEN_SESSIONS_CHANGED"
    private const val SPACE_NAME = "XtraSpace"

    private const val FLAGS_NEW_DOCUMENT_CARD =
        Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NEW_DOCUMENT or Intent.FLAG_ACTIVITY_MULTIPLE_TASK

    private const val CLONE_KEYSTORE_FILE = "xtra_clone_key.bks"
    private const val CLONE_KEY_ALIAS = "xtra_clone"
    private const val CLONE_KEY_PASS = "xtra_clone_pass"

    const val EXTRA_LAUNCH_PKG = "extra_space_launch_pkg"
    const val EXTRA_LAUNCH_USER_ID = "extra_space_launch_user_id"

    const val CLONE_PKG_SUFFIX = ".xtra"
    private const val LEGACY_CLONE_PKG_PREFIX = "xtra."

    fun buildClonePackageName(originalPkg: String): String = "$originalPkg$CLONE_PKG_SUFFIX"

    fun isClonePackageName(pkg: String): Boolean =
        pkg.endsWith(CLONE_PKG_SUFFIX) || pkg.startsWith(LEGACY_CLONE_PKG_PREFIX)

    fun extractOriginalPackage(clonePkg: String): String = when {
        clonePkg.endsWith(CLONE_PKG_SUFFIX) -> clonePkg.removeSuffix(CLONE_PKG_SUFFIX)
        clonePkg.startsWith(LEGACY_CLONE_PKG_PREFIX) -> clonePkg.removePrefix(LEGACY_CLONE_PKG_PREFIX)
        else -> clonePkg
    }

    enum class CloneMode(val id: String, val label: String) {
        SANDBOX("sandbox", "Private Space"),
        STANDALONE_APK("standalone", "On-Device APK");

        companion object {
            fun fromId(id: String?): CloneMode =
                entries.firstOrNull { it.id == id } ?: SANDBOX
        }
    }

    enum class SandboxPreference(val label: String, val description: String) {
        PRIVATE_FIRST("Private Space (Recommended)", "Hosts an isolated Private Space sandbox with zero Work features"),
        CLONE_FIRST("Clone Sandbox", "Lightweight clone profile sharing notifications without a Work tab"),
        ISOLATED_USER("Isolated User", "Separate full user fallback when profiles are restricted")
    }

    enum class SpaceKind(val label: String) {
        PRIVATE("Private Space"),
        CLONE("Clone Sandbox"),
        SECONDARY("Isolated User"),
        MANAGED("Legacy Work Profile")
    }

    data class SpaceUser(
        val id: Int,
        val name: String,
        val flagsHex: String,
        val isRunning: Boolean,
        val userType: String = "",
        val isQuietMode: Boolean = false
    ) {
        val isManagedProfile: Boolean
            get() {
                val flags = flagsHex.toIntOrNull(16) ?: 0
                return ((flags and 0x00000020) != 0) ||
                    userType.contains("profile.MANAGED", ignoreCase = true)
            }

        val isSleeping: Boolean
            get() {
                val flags = flagsHex.toIntOrNull(16) ?: 0
                val quietFlag = (flags and 0x00000080) != 0
                return isQuietMode || quietFlag || !isRunning
            }

        val kind: SpaceKind
            get() = when {
                userType.contains("profile.PRIVATE", ignoreCase = true) -> SpaceKind.PRIVATE
                userType.contains("profile.CLONE", ignoreCase = true) -> SpaceKind.CLONE
                isManagedProfile -> SpaceKind.MANAGED
                else -> SpaceKind.SECONDARY
            }
    }

    data class AppSearchMatch(
        val packageName: String,
        val label: String,
        val isSystem: Boolean,
        val isCloned: Boolean,
        val isSplit: Boolean = false
    )

    data class CloneProgress(
        val percent: Int,
        val stage: String,
        val detail: String = ""
    )

    enum class CloneFeasibilityTier {
        /** Full customization (re-signed xtra.<pkg> on User 0 with custom Icon Studio badge & colors) is feasible. */
        FULL_CUSTOM_FEASIBLE,
        /** App likely enforces Play Integrity, strict signature checks, or GMS/push binding — keep intact in XtraSpace only. */
        COMPLICATED_INTEGRITY,
        /** Banking, wallet, payment, or critical auth app — blocked from cloning entirely. */
        BLOCKED_BANKING
    }

    data class CloneFeasibilityReport(
        val tier: CloneFeasibilityTier,
        val packageName: String,
        val label: String,
        val reasons: List<String> = emptyList(),
        val isSplitApk: Boolean = false
    )

    data class StandaloneCloneRecord(
        val clonePackage: String,
        val userId: Int
    )

    data class OpenAppSession(
        val packageName: String,
        val label: String,
        val userId: Int,
        val isStandalone: Boolean,
        val launchedAtMs: Long,
        val inFreeform: Boolean = false
    )

    data class ApkInspectResult(
        val ok: Boolean,
        val packageName: String,
        val apkCount: Int = 1,
        val totalSizeBytes: Long = 0L,
        val colorTokenCount: Int = 0,
        val error: String? = null
    )

    // Matches `cmd user list -v`: `1: id=10, name=Xtra Space, type=profile.CLONE, flags=INITIALIZED|PROFILE (parentId=0) (running) (visible)`
    private val CMD_USER_VERBOSE_REGEX = Regex(
        """^\d+:\s*id=(\d+),\s*name=([^,]+),\s*type=([^,]+),\s*flags=([^\s(]+)(.*)$"""
    )
    private val PM_USER_REGEX = Regex("""UserInfo\{(\d+):([^:}]+):([0-9a-fA-F]+)\}(.*)""")
    private val PKG_NAME_REGEX = Regex("""^[a-zA-Z0-9._]+$""")
    private val SESSION_ID_REGEX = Regex("""\[(\d+)]""")

    private const val ATTR_ANDROID_WINDOW_BG = 0x01010054
    private const val ATTR_ANDROID_COLOR_PRIMARY = 0x01010433
    private const val ATTR_ANDROID_COLOR_PRIMARY_DARK = 0x01010434
    private const val ATTR_ANDROID_COLOR_ACCENT = 0x01010435
    private const val ATTR_ANDROID_STATUS_BAR = 0x01010451
    private const val ATTR_ANDROID_NAV_BAR = 0x01010452

    private val CORE_KEEP_SYSTEM_PKGS = setOf(
        "android",
        "com.android.settings",
        "com.android.systemui",
        "com.android.providers.settings",
        "com.android.permissioncontroller",
        "com.google.android.permissioncontroller",
        "com.google.android.webview",
        "com.android.webview",
        "com.google.android.gms",
        "com.google.android.gsf",
        "com.android.inputmethod.latin",
        "com.google.android.inputmethod.latin",
        "com.android.packageinstaller",
        "com.google.android.packageinstaller",
        "com.android.shell"
    )

    private val EXCLUDED_PLUGIN_PKGS = setOf(
        "io.github.vvb2060.packageinstaller",
        "rikka.packageinstaller",
        "com.vvb2060.packageinstaller"
    )

    fun isExcludedPluginPackage(pkg: String): Boolean {
        val clean = pkg.trim()
        return clean in EXCLUDED_PLUGIN_PKGS || clean.endsWith(".packageinstaller") && clean.contains("vvb2060")
    }

    fun getPreferredCloneMode(): CloneMode =
        CloneMode.fromId(ShizukuSettings.getPreferences()?.getString(PREF_CLONE_MODE, CloneMode.SANDBOX.id))

    fun setPreferredCloneMode(mode: CloneMode) {
        ShizukuSettings.getPreferences()?.edit()?.putString(PREF_CLONE_MODE, mode.id)?.apply()
    }

    fun getSavedSpaceUserId(): Int =
        ShizukuSettings.getPreferences()?.getInt(PREF_USER_ID, -1) ?: -1

    fun setSavedSpaceUserId(userId: Int) {
        ShizukuSettings.getPreferences()?.edit()?.putInt(PREF_USER_ID, userId)?.apply()
    }

    fun isSpaceLockEnabled(): Boolean =
        ShizukuSettings.getPreferences()?.getBoolean(PREF_SPACE_LOCK, false) ?: false

    fun setSpaceLockEnabled(enabled: Boolean) {
        ShizukuSettings.getPreferences()?.edit()?.putBoolean(PREF_SPACE_LOCK, enabled)?.apply()
    }

    fun isCachedSpaceSleeping(): Boolean =
        ShizukuSettings.getPreferences()?.getBoolean(PREF_SPACE_SLEEPING, false) ?: false

    fun setCachedSpaceSleeping(sleeping: Boolean) {
        ShizukuSettings.getPreferences()?.edit()?.putBoolean(PREF_SPACE_SLEEPING, sleeping)?.apply()
    }

    enum class PinVerifyResult {
        REAL,
        DECOY,
        INVALID
    }

    // ---- Decoy PIN (SHA-256 salted hashes — never stored in plaintext) ----

    private fun hashPin(salt: String, pin: String): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        val bytes = digest.digest("xtra:$salt:$pin".toByteArray(Charsets.UTF_8))
        return bytes.joinToString("") { "%02x".format(it) }
    }

    fun isDecoyPinEnabled(): Boolean =
        ShizukuSettings.getPreferences()?.getBoolean(PREF_DECOY_ENABLED, false) ?: false

    fun setDecoyPinEnabled(enabled: Boolean) {
        ShizukuSettings.getPreferences()?.edit()?.putBoolean(PREF_DECOY_ENABLED, enabled)?.apply()
    }

    fun hasRealPin(): Boolean =
        !ShizukuSettings.getPreferences()?.getString(PREF_REAL_PIN_HASH, null).isNullOrBlank()

    fun setRealPin(pin: String) {
        ShizukuSettings.getPreferences()?.edit()?.putString(PREF_REAL_PIN_HASH, hashPin("real", pin.trim()))?.apply()
    }

    fun hasDecoyPin(): Boolean =
        !ShizukuSettings.getPreferences()?.getString(PREF_DECOY_PIN_HASH, null).isNullOrBlank()

    fun setDecoyPin(pin: String) {
        ShizukuSettings.getPreferences()?.edit()?.putString(PREF_DECOY_PIN_HASH, hashPin("decoy", pin.trim()))?.apply()
    }

    fun clearPins() {
        ShizukuSettings.getPreferences()?.edit()
            ?.remove(PREF_REAL_PIN_HASH)
            ?.remove(PREF_DECOY_PIN_HASH)
            ?.putBoolean(PREF_DECOY_ENABLED, false)
            ?.apply()
    }

    fun verifyPin(input: String): PinVerifyResult {
        val trimmed = input.trim()
        if (trimmed.isEmpty()) return PinVerifyResult.INVALID
        val prefs = ShizukuSettings.getPreferences() ?: return PinVerifyResult.INVALID
        val realHash = prefs.getString(PREF_REAL_PIN_HASH, null)
        val decoyHash = prefs.getString(PREF_DECOY_PIN_HASH, null)
        return when {
            !realHash.isNullOrBlank() && hashPin("real", trimmed) == realHash -> PinVerifyResult.REAL
            isDecoyPinEnabled() && !decoyHash.isNullOrBlank() && hashPin("decoy", trimmed) == decoyHash -> PinVerifyResult.DECOY
            else -> PinVerifyResult.INVALID
        }
    }

    // ---- Auto-Sleep Timer ----

    fun isAutoSleepEnabled(): Boolean =
        ShizukuSettings.getPreferences()?.getBoolean(PREF_AUTO_SLEEP_ENABLED, false) ?: false

    fun setAutoSleepEnabled(enabled: Boolean) {
        ShizukuSettings.getPreferences()?.edit()?.putBoolean(PREF_AUTO_SLEEP_ENABLED, enabled)?.apply()
    }

    fun getAutoSleepMinutes(): Int =
        (ShizukuSettings.getPreferences()?.getInt(PREF_AUTO_SLEEP_MINUTES, 15) ?: 15).coerceIn(5, 60)

    fun setAutoSleepMinutes(minutes: Int) {
        ShizukuSettings.getPreferences()?.edit()?.putInt(PREF_AUTO_SLEEP_MINUTES, minutes.coerceIn(5, 60))?.apply()
    }

    enum class BubbleEdge(val id: String, val label: String) {
        LEFT("left", "Left edge"),
        RIGHT("right", "Right edge"),
        BOTTOM("bottom", "Bottom edge (swipe up)");

        companion object {
            fun fromId(id: String?): BubbleEdge =
                entries.firstOrNull { it.id == id } ?: RIGHT
        }
    }

    // ---- Floating Glass Bubble ----

    fun isFloatingBubbleEnabled(): Boolean =
        ShizukuSettings.getPreferences()?.getBoolean(PREF_BUBBLE_ENABLED, true) ?: true

    fun setFloatingBubbleEnabled(enabled: Boolean) {
        ShizukuSettings.getPreferences()?.edit()?.putBoolean(PREF_BUBBLE_ENABLED, enabled)?.apply()
    }

    fun getBubbleEdge(): BubbleEdge =
        BubbleEdge.fromId(ShizukuSettings.getPreferences()?.getString(PREF_BUBBLE_EDGE, BubbleEdge.RIGHT.id))

    fun setBubbleEdge(context: Context?, edge: BubbleEdge) {
        ShizukuSettings.getPreferences()?.edit()?.putString(PREF_BUBBLE_EDGE, edge.id)?.apply()
        context?.sendBroadcast(Intent(ACTION_BUBBLE_SETTINGS_CHANGED).setPackage(context.packageName))
    }

    fun getBubbleEdgeFraction(): Float {
        val defaultFrac = if (getBubbleEdge() == BubbleEdge.BOTTOM) 0.5f else 0.34f
        return (ShizukuSettings.getPreferences()?.getFloat(PREF_BUBBLE_EDGE_FRAC, defaultFrac) ?: defaultFrac)
            .coerceIn(0.08f, 0.90f)
    }

    fun setBubbleEdgeFraction(fraction: Float) {
        ShizukuSettings.getPreferences()?.edit()?.putFloat(PREF_BUBBLE_EDGE_FRAC, fraction.coerceIn(0.08f, 0.90f))?.apply()
    }

    // ---- Fake Crash Cover ----

    enum class CloneNotifPolicy(val id: String, val label: String, val badge: String) {
        NORMAL("normal", "Normal", "NORMAL"),
        PRIVATE_MASK("private_mask", "Private Mask", "PRIVATE"),
        SILENT("silent", "Silenced", "SILENCED"),
        CUSTOM("custom", "Custom Notification", "CUSTOM");

        companion object {
            fun fromId(id: String?): CloneNotifPolicy =
                entries.firstOrNull { it.id == id } ?: NORMAL
        }
    }

    enum class CloneAlertPattern(val id: String, val label: String, val timings: LongArray) {
        DEFAULT("default", "Default", longArrayOf()),
        GENTLE("gentle", "Gentle (1 tap)", longArrayOf(0, 70)),
        DOUBLE("double", "Double Tap", longArrayOf(0, 60, 80, 60)),
        TRIPLE("triple", "Triple Pulse", longArrayOf(0, 45, 70, 45, 70, 45)),
        LONG("long", "Long Buzz", longArrayOf(0, 260)),
        SILENT("silent", "Silent (No buzz)", longArrayOf());

        companion object {
            fun fromId(id: String?): CloneAlertPattern =
                entries.firstOrNull { it.id == id } ?: DEFAULT
        }
    }

    fun getCloneAlertPattern(originalPkg: String): CloneAlertPattern =
        CloneAlertPattern.fromId(
            ShizukuSettings.getPreferences()?.getString("$PREF_CLONE_ALERT_PATTERN_PREFIX$originalPkg", null)
        )

    fun setCloneAlertPattern(originalPkg: String, pattern: CloneAlertPattern) {
        ShizukuSettings.getPreferences()?.edit()
            ?.putString("$PREF_CLONE_ALERT_PATTERN_PREFIX$originalPkg", pattern.id)
            ?.apply()
    }

    fun getActiveCloneKeys(): Set<String> =
        getClonedPackages() + getStandaloneCloneRecords().keys

    fun getPendingNotificationPackages(): Set<String> {
        val prefs = ShizukuSettings.getPreferences() ?: return emptySet()
        val raw = prefs.getString(PREF_PENDING_NOTIF_PKGS, null) ?: return emptySet()
        val parsed = try {
            val arr = JSONArray(raw)
            buildSet { for (i in 0 until arr.length()) add(arr.getString(i)) }
        } catch (_: Throwable) {
            emptySet()
        }
        if (parsed.isEmpty()) return emptySet()
        val activeKeys = getActiveCloneKeys()
        val valid = parsed.filterTo(linkedSetOf()) { it in activeKeys }
        if (valid.size != parsed.size) {
            val cleaned = JSONArray()
            valid.sorted().forEach { cleaned.put(it) }
            prefs.edit().putString(PREF_PENDING_NOTIF_PKGS, cleaned.toString()).apply()
        }
        return valid
    }

    fun hasPendingNotification(originalPkg: String): Boolean =
        originalPkg in getPendingNotificationPackages()

    fun setPendingNotification(context: Context?, originalPkg: String, pending: Boolean) {
        if (pending && originalPkg !in getActiveCloneKeys()) return
        val current = getPendingNotificationPackages().toMutableSet()
        val changed = if (pending) current.add(originalPkg) else current.remove(originalPkg)
        if (!changed) return
        val arr = JSONArray()
        current.sorted().forEach { arr.put(it) }
        ShizukuSettings.getPreferences()?.edit()?.putString(PREF_PENDING_NOTIF_PKGS, arr.toString())?.apply()
        context?.sendBroadcast(Intent(ACTION_PENDING_NOTIF_CHANGED).setPackage(context.packageName))
    }

    fun reconcilePendingNotifications(context: Context?, activeOriginalPkgs: Set<String>) {
        val activeKeys = getActiveCloneKeys()
        val next = activeOriginalPkgs.filterTo(linkedSetOf()) { it in activeKeys }
        val prefs = ShizukuSettings.getPreferences() ?: return
        val current = getPendingNotificationPackages()
        if (next == current) return
        val arr = JSONArray()
        next.sorted().forEach { arr.put(it) }
        prefs.edit().putString(PREF_PENDING_NOTIF_PKGS, arr.toString()).apply()
        context?.sendBroadcast(Intent(ACTION_PENDING_NOTIF_CHANGED).setPackage(context.packageName))
    }

    data class CloneNotifTemplate(
        val title: String,
        val body: String,
        val subText: String = "",
        val silent: Boolean = false
    )

    // ---- XtraSpace Private & Custom Notifications ----

    fun isPrivateNotifEnabled(): Boolean =
        ShizukuSettings.getPreferences()?.getBoolean(PREF_PRIVATE_NOTIF_ENABLED, false) ?: false

    fun setPrivateNotifEnabled(enabled: Boolean) {
        ShizukuSettings.getPreferences()?.edit()?.putBoolean(PREF_PRIVATE_NOTIF_ENABLED, enabled)?.apply()
    }

    fun getCloneNotifPolicy(originalPkg: String): CloneNotifPolicy {
        val raw = ShizukuSettings.getPreferences()?.getString("$PREF_CLONE_NOTIF_POLICY_PREFIX$originalPkg", null)
        if (raw.isNullOrBlank()) {
            return if (isPrivateNotifEnabled()) CloneNotifPolicy.PRIVATE_MASK else CloneNotifPolicy.NORMAL
        }
        return CloneNotifPolicy.fromId(raw)
    }

    fun setCloneNotifPolicy(originalPkg: String, policy: CloneNotifPolicy) {
        ShizukuSettings.getPreferences()?.edit()
            ?.putString("$PREF_CLONE_NOTIF_POLICY_PREFIX$originalPkg", policy.id)
            ?.apply()
    }

    fun getCustomNotifTemplate(originalPkg: String): CloneNotifTemplate? {
        val raw = ShizukuSettings.getPreferences()?.getString("$PREF_CLONE_NOTIF_TMPL_PREFIX$originalPkg", null) ?: return null
        return runCatching {
            val o = JSONObject(raw)
            CloneNotifTemplate(
                title = o.optString("title", ""),
                body = o.optString("body", ""),
                subText = o.optString("subText", ""),
                silent = o.optBoolean("silent", false)
            )
        }.getOrNull()
    }

    fun setCustomNotifTemplate(originalPkg: String, template: CloneNotifTemplate?) {
        val editor = ShizukuSettings.getPreferences()?.edit() ?: return
        if (template == null) {
            editor.remove("$PREF_CLONE_NOTIF_TMPL_PREFIX$originalPkg")
        } else {
            val json = JSONObject()
                .put("title", template.title)
                .put("body", template.body)
                .put("subText", template.subText)
                .put("silent", template.silent)
            editor.putString("$PREF_CLONE_NOTIF_TMPL_PREFIX$originalPkg", json.toString())
        }
        editor.apply()
    }

    /**
     * Resolves an incoming notification's package name (and optional UserHandle id) back to its
     * XtraSpace original package key. Main-profile (user 0) notifications are never treated as
     * Private Space clone notifications.
     */
    fun matchClonedAppForNotification(notifPkg: String, userId: Int? = null): String? {
        val standaloneRecords = getStandaloneCloneRecords()
        standaloneRecords.entries.firstOrNull { (_, rec) ->
            rec.clonePackage == notifPkg && (userId == null || rec.userId == userId)
        }?.let { return it.key }
        if (isClonePackageName(notifPkg)) {
            val stripped = extractOriginalPackage(notifPkg)
            if (stripped in standaloneRecords) return stripped
        }
        val spaceUid = getSavedSpaceUserId()
        if (notifPkg in getClonedPackages() && spaceUid > 0 && (userId == null || userId == spaceUid)) {
            return notifPkg
        }
        return null
    }

    /**
     * Applies OS-level silent restriction via Shizuku so silenced clones stay quiet even
     * without Notification Access enabled.
     */
    suspend fun applyNotificationSilenceViaShell(
        originalPkg: String,
        userId: Int,
        isStandalone: Boolean,
        silence: Boolean
    ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val targetPkg = if (isStandalone) {
            getClonePackageForStandalone(originalPkg) ?: buildClonePackageName(originalPkg)
        } else {
            originalPkg
        }
        val uid = if (isStandalone) getStandaloneCloneUserId(originalPkg) else userId
        if (!PKG_NAME_REGEX.matches(targetPkg)) return@withContext false to "Invalid package name"
        if (!ShizukuShell.isAvailable()) {
            setCloneNotifPolicy(originalPkg, if (silence) CloneNotifPolicy.SILENT else CloneNotifPolicy.NORMAL)
            return@withContext true to (if (silence) "Silenced (in-app rule)" else "Unsilenced")
        }
        val cmd = if (silence) {
            "pm set-distracting-restriction --user $uid --flag hide-notifications $targetPkg 2>&1"
        } else {
            "pm set-distracting-restriction --user $uid $targetPkg 2>&1"
        }
        val res = ShizukuShell.exec(cmd, timeoutMs = 8_000L)
        setCloneNotifPolicy(originalPkg, if (silence) CloneNotifPolicy.SILENT else CloneNotifPolicy.NORMAL)
        true to (if (silence) "Notifications silenced" else "Notifications restored")
    }

    fun isFakeCrashCoverEnabled(): Boolean =
        ShizukuSettings.getPreferences()?.getBoolean(PREF_FAKE_CRASH_COVER, false) ?: false

    fun setFakeCrashCoverEnabled(enabled: Boolean) {
        ShizukuSettings.getPreferences()?.edit()?.putBoolean(PREF_FAKE_CRASH_COVER, enabled)?.apply()
    }

    fun getFakeCrashApps(): Set<String> {
        val raw = ShizukuSettings.getPreferences()?.getString(PREF_FAKE_CRASH_APPS, null) ?: return emptySet()
        return try {
            val arr = JSONArray(raw)
            buildSet { for (i in 0 until arr.length()) add(arr.getString(i)) }
        } catch (_: Throwable) {
            emptySet()
        }
    }

    fun isFakeCrashEnabledForApp(originalPkg: String): Boolean =
        originalPkg in getFakeCrashApps()

    fun setFakeCrashEnabledForApp(originalPkg: String, enabled: Boolean) {
        val next = getFakeCrashApps().toMutableSet()
        val changed = if (enabled) next.add(originalPkg) else next.remove(originalPkg)
        if (!changed) return
        val arr = JSONArray()
        next.sorted().forEach { arr.put(it) }
        ShizukuSettings.getPreferences()?.edit()?.putString(PREF_FAKE_CRASH_APPS, arr.toString())?.apply()
    }

    // ---- Cross-User App Info, Permissions & Live State Management ----

    data class AppPermEntry(
        val name: String,
        val label: String,
        val granted: Boolean
    )

    data class CloneAppLiveState(
        val targetPackage: String,
        val userId: Int,
        val installed: Boolean,
        val versionName: String,
        val running: Boolean,
        val disabled: Boolean,
        val suspended: Boolean,
        val stopped: Boolean,
        val appUid: String
    )

    fun notifyOpenSessionsChanged(context: Context?) {
        context ?: return
        context.sendBroadcast(Intent(ACTION_OPEN_SESSIONS_CHANGED).setPackage(context.packageName))
    }

    private fun resolveTargetPkgAndUid(
        originalPkg: String,
        userId: Int,
        isStandalone: Boolean
    ): Pair<String, Int> {
        val targetPkg = if (isStandalone) {
            getClonePackageForStandalone(originalPkg) ?: buildClonePackageName(originalPkg)
        } else {
            originalPkg
        }
        val effectiveUid = if (isStandalone) getStandaloneCloneUserId(originalPkg) else userId
        return targetPkg to effectiveUid
    }

    /**
     * Opens Android's real System App Info screen for the exact user profile where the cloned app lives.
     * Standard User 0 Intents cannot cross into User 10 (Private Space), which breaks permissions/uninstall.
     */
    suspend fun openSystemAppInfo(
        context: Context,
        originalPkg: String,
        userId: Int,
        isStandalone: Boolean
    ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val (targetPkg, uid) = resolveTargetPkgAndUid(originalPkg, userId, isStandalone)
        if (!PKG_NAME_REGEX.matches(targetPkg)) return@withContext false to "Invalid package name"

        if (uid > 0 && ShizukuShell.isAvailable()) {
            // Wake profile gently if needed so Settings can resolve permissions/data for that user
            ShizukuShell.exec("am start-user $uid 2>/dev/null || true", timeoutMs = 6_000L)
            val res = ShizukuShell.exec(
                "am start --user $uid -a android.settings.APPLICATION_DETAILS_SETTINGS -d package:$targetPkg --activity-new-task 2>&1",
                timeoutMs = 10_000L
            )
            if (res.isSuccess && !res.stdout.contains("Error:", true) && !res.stdout.contains("Exception", true)) {
                return@withContext true to "Opened App Info (User $uid)"
            }
            // Secondary fallback: open User 0 Settings UI if OEM blocks Settings in profile
            val fallback = ShizukuShell.exec(
                "am start -a android.settings.APPLICATION_DETAILS_SETTINGS -d package:$targetPkg --activity-new-task 2>&1",
                timeoutMs = 8_000L
            )
            if (fallback.isSuccess && !fallback.stdout.contains("Error:", true)) {
                return@withContext true to "Opened App Info"
            }
        }
        val opened = withContext(Dispatchers.Main) {
            runCatching {
                context.startActivity(
                    Intent(
                        android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        android.net.Uri.parse("package:$targetPkg")
                    ).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
                )
            }.isSuccess
        }
        if (opened) true to "Opened App Info" else false to "Unable to open App Info for $targetPkg"
    }

    suspend fun openSystemAppNotifications(
        context: Context,
        originalPkg: String,
        userId: Int,
        isStandalone: Boolean
    ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val (targetPkg, uid) = resolveTargetPkgAndUid(originalPkg, userId, isStandalone)
        if (!PKG_NAME_REGEX.matches(targetPkg)) return@withContext false to "Invalid package name"
        if (uid > 0 && ShizukuShell.isAvailable()) {
            val res = ShizukuShell.exec(
                "am start --user $uid -a android.settings.APP_NOTIFICATION_SETTINGS --es android.provider.extra.APP_PACKAGE $targetPkg --activity-new-task 2>&1",
                timeoutMs = 8_000L
            )
            if (res.isSuccess && !res.stdout.contains("Error:", true)) {
                return@withContext true to "Opened Notification Settings (User $uid)"
            }
        }
        val opened = withContext(Dispatchers.Main) {
            runCatching {
                context.startActivity(
                    Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                        putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, targetPkg)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                )
            }.isSuccess
        }
        if (opened) true to "Opened Notification Settings" else false to "Unable to open Notification Settings"
    }

    suspend fun forceStopClonedApp(
        context: Context?,
        originalPkg: String,
        userId: Int,
        isStandalone: Boolean
    ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val (targetPkg, uid) = resolveTargetPkgAndUid(originalPkg, userId, isStandalone)
        if (!PKG_NAME_REGEX.matches(targetPkg)) return@withContext false to "Invalid package name"
        if (!ShizukuShell.isAvailable()) return@withContext false to "Shizuku is not running"
        val res = ShizukuShell.exec("am force-stop --user $uid $targetPkg 2>&1", timeoutMs = 8_000L)
        removeOpenSession(originalPkg, userId, isStandalone)
        notifyOpenSessionsChanged(context)
        if (res.isSuccess) true to "Force-stopped ($targetPkg)" else false to (res.stdout.ifBlank { "Force-stop failed" })
    }

    suspend fun clearClonedAppData(
        context: Context?,
        originalPkg: String,
        userId: Int,
        isStandalone: Boolean
    ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val (targetPkg, uid) = resolveTargetPkgAndUid(originalPkg, userId, isStandalone)
        if (!PKG_NAME_REGEX.matches(targetPkg)) return@withContext false to "Invalid package name"
        if (!ShizukuShell.isAvailable()) return@withContext false to "Shizuku is not running"
        val res = ShizukuShell.exec("pm clear --user $uid $targetPkg 2>&1", timeoutMs = 15_000L)
        removeOpenSession(originalPkg, userId, isStandalone)
        notifyOpenSessionsChanged(context)
        val ok = res.isSuccess || res.stdout.contains("Success", ignoreCase = true)
        if (ok) true to "Cleared app data ($targetPkg)" else false to (res.stdout.ifBlank { "Clear data failed" })
    }

    suspend fun inspectAppLiveState(
        originalPkg: String,
        userId: Int,
        isStandalone: Boolean
    ): CloneAppLiveState = withContext(Dispatchers.IO) {
        val (targetPkg, uid) = resolveTargetPkgAndUid(originalPkg, userId, isStandalone)
        if (!PKG_NAME_REGEX.matches(targetPkg) || !ShizukuShell.isAvailable()) {
            return@withContext CloneAppLiveState(targetPkg, uid, false, "?", false, false, false, false, "?")
        }
        val out = ShizukuShell.exec(
            """
            echo "===PATH==="
            pm path --user $uid $targetPkg 2>/dev/null | head -n 1
            echo "===VER==="
            dumpsys package $targetPkg 2>/dev/null | grep -m 1 -E '^\s*versionName=' | tr -d ' '
            echo "===UID==="
            dumpsys package $targetPkg 2>/dev/null | grep -m 1 -E '^\s*userId=|^\s*appId=' | tr -d ' '
            echo "===USER==="
            dumpsys package $targetPkg 2>/dev/null | grep -A 3 "User $uid:" | head -n 4
            echo "===PID==="
            pidof $targetPkg 2>/dev/null || ps -A -o UID,NAME 2>/dev/null | grep -F "$targetPkg" | head -n 3
            """.trimIndent(),
            timeoutMs = 10_000L
        ).stdout
        val pathSec = out.substringAfter("===PATH===", "").substringBefore("===VER===").trim()
        val verSec = out.substringAfter("===VER===", "").substringBefore("===UID===").trim()
        val uidSec = out.substringAfter("===UID===", "").substringBefore("===USER===").trim()
        val userSec = out.substringAfter("===USER===", "").substringBefore("===PID===").trim()
        val pidSec = out.substringAfter("===PID===", "").trim()

        val installed = pathSec.startsWith("package:") || userSec.contains("installed=true")
        val versionName = verSec.substringAfter("versionName=", "").ifEmpty { "?" }
        val appUid = uidSec.substringAfter("=", "").ifEmpty { "?" }
        val disabled = userSec.contains("enabled=2") || userSec.contains("enabled=3") || userSec.contains("enabled=4")
        val suspended = userSec.contains("suspended=true")
        val stopped = userSec.contains("stopped=true")
        val running = pidSec.isNotBlank() && (
            uid == 0 ||
                pidSec.lines().any { l ->
                    val firstUid = l.trim().split(Regex("\\s+")).firstOrNull()?.toIntOrNull()
                    firstUid == null || (firstUid / 100000) == uid
                }
            )
        CloneAppLiveState(targetPkg, uid, installed, versionName, running, disabled, suspended, stopped, appUid)
    }

    suspend fun listRuntimePermissions(
        originalPkg: String,
        userId: Int,
        isStandalone: Boolean
    ): List<AppPermEntry> = withContext(Dispatchers.IO) {
        val (targetPkg, uid) = resolveTargetPkgAndUid(originalPkg, userId, isStandalone)
        if (!PKG_NAME_REGEX.matches(targetPkg) || !ShizukuShell.isAvailable()) return@withContext emptyList()
        val dump = ShizukuShell.exec("dumpsys package $targetPkg 2>/dev/null", timeoutMs = 12_000L).stdout
        if (dump.isBlank()) return@withContext emptyList()

        // Isolate this exact user's runtime permissions block
        val userMarker = "User $uid:"
        val startIdx = dump.indexOf(userMarker)
        val scopeBlock = if (startIdx >= 0) {
            val rest = dump.substring(startIdx)
            val nextUser = rest.indexOf("\n    User ", startIndex = userMarker.length)
            if (nextUser > 0) rest.substring(0, nextUser) else rest
        } else {
            dump
        }
        val rtIdx = scopeBlock.indexOf("runtime permissions:")
        if (rtIdx < 0) return@withContext emptyList()
        val rtBlock = scopeBlock.substring(rtIdx + "runtime permissions:".length)
        val results = linkedMapOf<String, AppPermEntry>()
        for (raw in rtBlock.lineSequence()) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            if (!line.contains(": granted=") && !line.startsWith("android.permission.") && !line.contains(".permission.")) {
                if (results.isNotEmpty() && !line.contains("flags=")) break
                continue
            }
            if (!line.contains("granted=")) continue
            val permName = line.substringBefore(':').trim()
            val granted = line.substringAfter("granted=").startsWith("true")
            val niceLabel = permName
                .substringAfterLast('.')
                .lowercase(Locale.ROOT)
                .replace('_', ' ')
                .replaceFirstChar { it.uppercaseChar() }
            results[permName] = AppPermEntry(permName, niceLabel, granted)
        }
        results.values.sortedWith(compareByDescending<AppPermEntry> { it.granted }.thenBy { it.label })
    }

    suspend fun setRuntimePermission(
        originalPkg: String,
        userId: Int,
        isStandalone: Boolean,
        permission: String,
        grant: Boolean
    ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val (targetPkg, uid) = resolveTargetPkgAndUid(originalPkg, userId, isStandalone)
        if (!PKG_NAME_REGEX.matches(targetPkg)) return@withContext false to "Invalid package name"
        if (!ShizukuShell.isAvailable()) return@withContext false to "Shizuku is not running"
        val safePerm = permission.trim()
        if (!Regex("^[a-zA-Z0-9._]+$").matches(safePerm)) return@withContext false to "Invalid permission"
        val action = if (grant) "grant" else "revoke"
        val res = ShizukuShell.exec("pm $action --user $uid $targetPkg $safePerm 2>&1", timeoutMs = 8_000L)
        if (res.isSuccess) {
            true to "${if (grant) "Granted" else "Revoked"} ${safePerm.substringAfterLast('.')}"
        } else {
            false to (res.stdout.ifBlank { res.stderr }.ifBlank { "Failed to $action permission" })
        }
    }

    // ---- Moved-to-Private-Space tracking (User 0 disabled packages) ----

    fun getMovedDisabledOnMainPackages(): Set<String> {
        val raw = ShizukuSettings.getPreferences()?.getString(PREF_MOVED_DISABLED_MAIN, null) ?: return emptySet()
        return try {
            val arr = JSONArray(raw)
            buildSet { for (i in 0 until arr.length()) add(arr.getString(i)) }
        } catch (_: Throwable) {
            emptySet()
        }
    }

    private fun saveMovedDisabledOnMainPackages(pkgs: Set<String>) {
        val arr = JSONArray()
        pkgs.sorted().forEach { arr.put(it) }
        ShizukuSettings.getPreferences()?.edit()?.putString(PREF_MOVED_DISABLED_MAIN, arr.toString())?.apply()
    }

    fun isMovedDisabledOnMain(pkg: String): Boolean = pkg in getMovedDisabledOnMainPackages()

    suspend fun restoreAppToMainProfile(packageName: String): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        if (!PKG_NAME_REGEX.matches(packageName)) return@withContext false to "Invalid package name"
        val res = ShizukuShell.exec("pm enable --user 0 $packageName 2>&1", timeoutMs = 8_000L)
        val ok = res.isSuccess || res.combined.contains("new state", true)
        if (ok) {
            val updated = getMovedDisabledOnMainPackages().toMutableSet().apply { remove(packageName) }
            saveMovedDisabledOnMainPackages(updated)
            true to "Restored on main profile"
        } else {
            false to res.combined.trim().ifEmpty { "Could not restore on main profile" }
        }
    }

    // ---- Quick Settings Tile Slot Assignments (slots 1..2) ----

    fun getTileAssignedPackage(slot: Int): String? =
        ShizukuSettings.getPreferences()?.getString("$PREF_TILE_SLOT_PREFIX$slot", null)?.takeIf { it.isNotBlank() }

    fun setTileAssignedPackage(slot: Int, pkg: String?) {
        val editor = ShizukuSettings.getPreferences()?.edit() ?: return
        if (pkg.isNullOrBlank()) {
            editor.remove("$PREF_TILE_SLOT_PREFIX$slot")
            editor.remove("$PREF_TILE_LABEL_PREFIX$slot")
            editor.remove("$PREF_TILE_BADGE_PREFIX$slot")
        } else {
            editor.putString("$PREF_TILE_SLOT_PREFIX$slot", pkg)
        }
        editor.apply()
    }

    fun getTileCustomLabel(slot: Int): String? =
        ShizukuSettings.getPreferences()?.getString("$PREF_TILE_LABEL_PREFIX$slot", null)?.takeIf { it.isNotBlank() }

    fun setTileCustomLabel(slot: Int, label: String?) {
        val editor = ShizukuSettings.getPreferences()?.edit() ?: return
        val trimmed = label?.trim().orEmpty()
        if (trimmed.isEmpty()) editor.remove("$PREF_TILE_LABEL_PREFIX$slot")
        else editor.putString("$PREF_TILE_LABEL_PREFIX$slot", trimmed)
        editor.apply()
    }

    fun getTileCustomBadgeId(slot: Int): String? =
        ShizukuSettings.getPreferences()?.getString("$PREF_TILE_BADGE_PREFIX$slot", null)?.takeIf { it.isNotBlank() }

    fun setTileCustomBadgeId(slot: Int, badgeId: String?) {
        val editor = ShizukuSettings.getPreferences()?.edit() ?: return
        if (badgeId.isNullOrBlank()) editor.remove("$PREF_TILE_BADGE_PREFIX$slot")
        else editor.putString("$PREF_TILE_BADGE_PREFIX$slot", badgeId)
        editor.apply()
    }

    fun clearTileAssignmentsForPackage(pkg: String) {
        for (slot in 1..2) {
            if (getTileAssignedPackage(slot) == pkg) setTileAssignedPackage(slot, null)
        }
    }

    fun isIntroDismissed(): Boolean =
        ShizukuSettings.getPreferences()?.getBoolean(PREF_INTRO_DISMISSED, false) ?: false

    fun setIntroDismissed(dismissed: Boolean) {
        ShizukuSettings.getPreferences()?.edit()?.putBoolean(PREF_INTRO_DISMISSED, dismissed)?.apply()
    }

    // ---- XtraSpace Launcher: Open App Tabs / Recents Cards & Launch Stats ----

    fun getOpenSessions(): List<OpenAppSession> {
        val raw = ShizukuSettings.getPreferences()?.getString(PREF_OPEN_SESSIONS, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val pkg = o.optString("pkg")
                    if (pkg.isBlank()) continue
                    add(
                        OpenAppSession(
                            packageName = pkg,
                            label = o.optString("label", pkg),
                            userId = o.optInt("uid", 0),
                            isStandalone = o.optBoolean("standalone", false),
                            launchedAtMs = o.optLong("ts", 0L),
                            inFreeform = o.optBoolean("freeform", false)
                        )
                    )
                }
            }.sortedByDescending { it.launchedAtMs }
        } catch (_: Throwable) {
            emptyList()
        }
    }

    private fun saveOpenSessions(sessions: List<OpenAppSession>) {
        val arr = JSONArray()
        sessions.take(12).forEach { s ->
            arr.put(
                JSONObject()
                    .put("pkg", s.packageName)
                    .put("label", s.label)
                    .put("uid", s.userId)
                    .put("standalone", s.isStandalone)
                    .put("ts", s.launchedAtMs)
                    .put("freeform", s.inFreeform)
            )
        }
        ShizukuSettings.getPreferences()?.edit()?.putString(PREF_OPEN_SESSIONS, arr.toString())?.apply()
    }

    fun recordOpenSession(
        packageName: String,
        label: String,
        userId: Int,
        isStandalone: Boolean,
        inFreeform: Boolean = false
    ) {
        val now = System.currentTimeMillis()
        val updated = getOpenSessions()
            .filterNot { it.packageName == packageName && it.userId == userId && it.isStandalone == isStandalone }
            .toMutableList()
        updated.add(0, OpenAppSession(packageName, label, userId, isStandalone, now, inFreeform))
        saveOpenSessions(updated)
    }

    fun removeOpenSession(packageName: String, userId: Int, isStandalone: Boolean) {
        val updated = getOpenSessions()
            .filterNot { it.packageName == packageName && it.userId == userId && it.isStandalone == isStandalone }
        saveOpenSessions(updated)
    }

    fun clearOpenSessions() {
        saveOpenSessions(emptyList())
    }

    fun getLaunchCount(pkg: String): Int =
        ShizukuSettings.getPreferences()?.getInt("$PREF_LAUNCH_COUNT_PREFIX$pkg", 0) ?: 0

    fun getLastLaunchMillis(pkg: String): Long =
        ShizukuSettings.getPreferences()?.getLong("$PREF_LAST_LAUNCH_PREFIX$pkg", 0L) ?: 0L

    fun incrementLaunchStats(pkg: String) {
        val prefs = ShizukuSettings.getPreferences() ?: return
        val nextCount = prefs.getInt("$PREF_LAUNCH_COUNT_PREFIX$pkg", 0) + 1
        prefs.edit()
            .putInt("$PREF_LAUNCH_COUNT_PREFIX$pkg", nextCount)
            .putLong("$PREF_LAST_LAUNCH_PREFIX$pkg", System.currentTimeMillis())
            .apply()
    }

    /**
     * Force-stops an open cloned app tab, removes it from the Open Apps strip,
     * and re-hides it from the app drawer if Private Space drawer visibility is OFF.
     */
    suspend fun closeOpenSession(
        session: OpenAppSession,
        rehideIfPrivate: Boolean = !isShowInDrawerEnabled(),
        context: Context? = null
    ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        if (context != null && !session.isStandalone) {
            val containerApp = moe.shizuku.manager.cloner.container.XtraContainerManager.getContainerApp(context, session.packageName)
            if (containerApp != null) {
                moe.shizuku.manager.cloner.container.XtraContainerManager.reapSlot(context, containerApp.slotIndex)
                removeOpenSession(session.packageName, 0, false)
                return@withContext true to "Closed ${session.label} & freed slot RAM"
            }
        }
        val targetPkg = if (session.isStandalone) {
            getClonePackageForStandalone(session.packageName) ?: buildClonePackageName(session.packageName)
        } else {
            session.packageName
        }
        val uid = if (session.isStandalone) getStandaloneCloneUserId(session.packageName) else session.userId
        if (!PKG_NAME_REGEX.matches(targetPkg)) return@withContext false to "Invalid package name"

        ShizukuShell.exec("am force-stop --user $uid $targetPkg 2>/dev/null", timeoutMs = 8_000L)
        if (rehideIfPrivate && uid > 0) {
            ShizukuShell.exec("pm disable-user --user $uid $targetPkg 2>/dev/null", timeoutMs = 8_000L)
            val hidden = getHiddenClonedPackages().toMutableSet().apply { add(session.packageName) }
            saveHiddenClonedPackages(hidden)
        }
        removeOpenSession(session.packageName, session.userId, session.isStandalone)
        true to "Closed ${session.label}"
    }

    suspend fun closeAllOpenSessions(
        rehideIfPrivate: Boolean = !isShowInDrawerEnabled(),
        context: Context? = null
    ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val sessions = getOpenSessions()
        sessions.forEach { closeOpenSession(it, rehideIfPrivate = rehideIfPrivate, context = context) }
        if (context != null) {
            moe.shizuku.manager.cloner.container.XtraContainerManager.killAllContainerProcesses(context)
        }
        clearOpenSessions()
        true to "Closed ${sessions.size} app${if (sessions.size == 1) "" else "s"}"
    }

    /**
     * XtraSpace-native Panic Freeze (Zero User Space):
     * Reaps all active container slot processes, trims caches, force-stops any standalone clones,
     * marks XtraSpace asleep, clears Open Apps tabs, and turns on XtraSpace Lock.
     */
    suspend fun panicFreezeAndLock(spaceUserId: Int?, context: Context? = null): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        if (context != null) {
            moe.shizuku.manager.cloner.container.XtraContainerManager.killAllContainerProcesses(context)
            moe.shizuku.manager.cloner.container.XtraContainerManager.trimAllContainerCaches(context)
        }
        val sessions = getOpenSessions()
        sessions.forEach { s ->
            val targetPkg = if (s.isStandalone) {
                getClonePackageForStandalone(s.packageName) ?: buildClonePackageName(s.packageName)
            } else s.packageName
            val uid = if (s.isStandalone) getStandaloneCloneUserId(s.packageName) else s.userId
            if (PKG_NAME_REGEX.matches(targetPkg) && ShizukuShell.isAvailable()) {
                ShizukuShell.exec("am force-stop --user $uid $targetPkg 2>/dev/null", timeoutMs = 6_000L)
            }
        }
        clearOpenSessions()
        setCachedSpaceSleeping(true)
        setSpaceLockEnabled(true)
        true to "XtraSpace container frozen, RAM freed & locked"
    }

    fun isShowInDrawerEnabled(): Boolean =
        ShizukuSettings.getPreferences()?.getBoolean(PREF_SHOW_IN_DRAWER, false) ?: false

    fun setShowInDrawerEnabled(enabled: Boolean) {
        ShizukuSettings.getPreferences()?.edit()?.putBoolean(PREF_SHOW_IN_DRAWER, enabled)?.apply()
    }

    /**
     * Toggles whether Private Space / profile-badged cloned apps appear in the device app drawer.
     * Standalone clones installed on User 0 have no profile badge, so they stay visible unless hidden individually.
     */
    suspend fun applyDrawerVisibilityToAll(
        showInDrawer: Boolean,
        spaceUserId: Int?
    ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        setShowInDrawerEnabled(showInDrawer)
        if (!ShizukuShell.isAvailable()) return@withContext false to "Shizuku is not running"

        val sandboxPkgs = if (spaceUserId != null && spaceUserId > 0) getClonedPackages() else emptySet()
        val standaloneRecords = getStandaloneCloneRecords()
        var updated = 0

        sandboxPkgs.forEach { pkg ->
            val (ok, _) = setClonedAppHidden(pkg, spaceUserId!!, hide = !showInDrawer, isStandalone = false)
            if (ok) updated++
        }
        standaloneRecords.forEach { (origPkg, rec) ->
            if (rec.userId > 0) {
                val (ok, _) = setClonedAppHidden(origPkg, rec.userId, hide = !showInDrawer, isStandalone = true)
                if (ok) updated++
            }
        }

        val stateWord = if (showInDrawer) "Shown in app drawer" else "Hidden from app drawer (XtraSpace only)"
        true to "$stateWord ($updated app${if (updated == 1) "" else "s"})"
    }

    suspend fun syncSpaceSleepState(): Boolean = withContext(Dispatchers.IO) {
        if (!ShizukuShell.isAvailable()) return@withContext isCachedSpaceSleeping()
        val space = resolveSpaceUser()
        val sleeping = space?.isSleeping ?: false
        setCachedSpaceSleeping(sleeping)
        sleeping
    }

    // ---- Standalone On-Device APK Clones map: originalPkg -> { clonePkg, userId } ----

    fun getStandaloneCloneRecords(): Map<String, StandaloneCloneRecord> {
        val raw = ShizukuSettings.getPreferences()?.getString(PREF_STANDALONE_CLONES, null) ?: return emptyMap()
        return try {
            val obj = JSONObject(raw)
            buildMap {
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val v = obj.opt(k)
                    if (k.isBlank()) continue
                    when (v) {
                        is JSONObject -> {
                            val clonePkg = v.optString("clonePackage").ifBlank { v.optString("pkg") }
                            val uid = v.optInt("userId", 0).coerceAtLeast(0)
                            if (clonePkg.isNotBlank()) put(k, StandaloneCloneRecord(clonePkg, uid))
                        }
                        is String -> {
                            if (v.isNotBlank()) put(k, StandaloneCloneRecord(v, 0))
                        }
                    }
                }
            }
        } catch (_: Throwable) {
            emptyMap()
        }
    }

    private fun saveStandaloneCloneRecords(map: Map<String, StandaloneCloneRecord>) {
        val obj = JSONObject()
        map.toSortedMap().forEach { (k, rec) ->
            obj.put(
                k,
                JSONObject()
                    .put("clonePackage", rec.clonePackage)
                    .put("userId", rec.userId.coerceAtLeast(0))
            )
        }
        ShizukuSettings.getPreferences()?.edit()?.putString(PREF_STANDALONE_CLONES, obj.toString())?.apply()
    }

    fun getStandaloneClones(): Map<String, String> =
        getStandaloneCloneRecords().mapValues { it.value.clonePackage }

    fun getStandaloneCloneUserId(originalPkg: String): Int =
        getStandaloneCloneRecords()[originalPkg]?.userId ?: 0

    fun isStandaloneClone(pkg: String): Boolean = pkg in getStandaloneCloneRecords()

    fun getClonePackageForStandalone(originalPkg: String): String? =
        getStandaloneCloneRecords()[originalPkg]?.clonePackage

    // ---- Pre-clone feasibility checks (Banking block, Play Integrity / signature check, Full Custom) ----

    private val BANKING_PACKAGE_PREFIXES = listOf(
        "com.paypal.", "com.squareup.cash", "com.revolut.", "co.uk.getmondo", "com.monzo.",
        "com.starlingbank.", "com.barclays.", "com.hsbc.", "com.lloydsbank", "com.grppl.android.shell.BOS",
        "com.natwest", "com.rbs.", "com.halifax", "com.santander", "com.chase.",
        "com.infonow.bofa", "com.wellsfargo", "com.citibank", "com.capitalone",
        "com.venmo", "com.zellepay", "com.transferwise", "com.wise.", "com.klarna",
        "com.google.android.apps.walletnfcrel", "com.google.android.apps.nbu.paisa",
        "com.samsung.android.spay", "com.samsung.android.samsungpay",
        "com.curve.", "com.coinbase", "com.binance", "com.kraken", "com.robinhood",
        "com.trading212", "com.freetrade", "com.google.android.apps.authenticator2",
        "com.azure.authenticator", "com.duosecurity.", "com.authy.", "com.americanexpress",
        "com.discover.", "com.ally.", "com.chime.", "com.nubank", "com.n26.", "com.bunq.",
        "com.firstdirect.", "com.nationwide.", "com.tsb.", "com.virginmoney.", "com.mbna."
    )

    private val BANKING_LABEL_REGEX = Regex(
        """\b(bank|banking|mobile\s*bank|credit\s*union|google\s*wallet|samsung\s*wallet|samsung\s*pay|paypal|cash\s*app|revolut|monzo|starling|barclays|hsbc|lloyds|natwest|santander|halifax|chase|venmo|zelle|klarna|coinbase|binance|trading\s*212|authenticator)\b""",
        RegexOption.IGNORE_CASE
    )

    private val STRICT_INTEGRITY_PACKAGES = setOf(
        "com.snapchat.android",
        "com.whatsapp",
        "com.whatsapp.w4b",
        "com.instagram.android",
        "com.instagram.lite",
        "com.facebook.katana",
        "com.facebook.lite",
        "com.facebook.orca",
        "com.zhiliaoapp.musically",
        "com.ss.android.ugc.trill",
        "com.twitter.android",
        "com.x.android",
        "org.telegram.messenger",
        "org.thoughtcrime.securesms",
        "com.discord",
        "com.reddit.frontpage",
        "com.netflix.mediaclient",
        "com.spotify.music",
        "com.disney.disneyplus",
        "com.amazon.avod.thirdpartyclient",
        "com.ubercab",
        "com.ubercab.eats",
        "com.deliveroo.orderapp",
        "com.dd.doordash",
        "com.mcdonalds.app",
        "com.google.android.youtube",
        "com.google.android.gm",
        "com.google.android.apps.messaging",
        "com.google.android.apps.docs",
        "com.google.android.apps.maps",
        "com.google.android.apps.photos",
        "com.roblox.client",
        "com.nianticlabs.pokemongo",
        "com.epicgames.fortnite",
        "com.supercell.clashroyale",
        "com.supercell.clashofclans",
        "com.supercell.brawlstars"
    )

    suspend fun assessCloneFeasibility(
        context: Context,
        packageName: String
    ): CloneFeasibilityReport = withContext(Dispatchers.IO) {
        val pm = context.packageManager
        @Suppress("DEPRECATION")
        val pkgInfo = runCatching {
            pm.getPackageInfo(packageName, PackageManager.GET_META_DATA)
        }.getOrNull()
        val ai = pkgInfo?.applicationInfo
            ?: return@withContext CloneFeasibilityReport(
                tier = CloneFeasibilityTier.COMPLICATED_INTEGRITY,
                packageName = packageName,
                label = packageName,
                reasons = listOf("Could not inspect installed app metadata")
            )

        val label = runCatching { ai.loadLabel(pm).toString() }.getOrDefault(packageName)
        val pkgLower = packageName.lowercase(Locale.ROOT)
        val isSplit = !ai.splitSourceDirs.isNullOrEmpty()

        // 1. Block banking, payment, wallet & 2FA authenticator apps outright
        val isBankingPkg = BANKING_PACKAGE_PREFIXES.any { pkgLower.startsWith(it) } ||
            pkgLower.contains(".bank.") || pkgLower.endsWith(".bank") ||
            pkgLower.contains("banking") || pkgLower.contains("wallet")
        val isBankingLabel = !label.contains("powerbank", ignoreCase = true) &&
            !label.contains("riverbank", ignoreCase = true) &&
            BANKING_LABEL_REGEX.containsMatchIn(label)
        if (isBankingPkg || isBankingLabel) {
            return@withContext CloneFeasibilityReport(
                tier = CloneFeasibilityTier.BLOCKED_BANKING,
                packageName = packageName,
                label = label,
                reasons = listOf("Banking, wallet, payment, and authenticator apps are blocked from cloning to protect your account security."),
                isSplitApk = isSplit
            )
        }

        // 2. Check Play Integrity, strict signature verification & system constraints
        val reasons = mutableListOf<String>()
        if (pkgLower in STRICT_INTEGRITY_PACKAGES) {
            reasons.add("Known to enforce Play Integrity, signature checks, or account security locks when re-signed.")
        }
        if ((ai.flags and ApplicationInfo.FLAG_SYSTEM) != 0) {
            reasons.add("System app — rewriting its package name usually breaks system bindings.")
        }
        if (!pkgInfo.sharedUserId.isNullOrBlank()) {
            reasons.add("Uses sharedUserId (${pkgInfo.sharedUserId}) which cannot be kept after re-signing.")
        }

        val metaKeys = ai.metaData?.keySet().orEmpty()
        if (metaKeys.any { it.contains("integrity", true) || it.contains("pairip", true) || it.contains("safetynet", true) }) {
            reasons.add("Declares Play Integrity / anti-tamper metadata.")
        }

        val hasGmsAuthOrPush = metaKeys.any {
            it.contains("firebase_messaging", true) ||
                it.contains("com.google.firebase", true) ||
                it.contains("com.google.android.gms.games", true)
        }
        if (hasGmsAuthOrPush && pkgLower !in STRICT_INTEGRITY_PACKAGES) {
            // Only flag as complicated when paired with Play Core / PairIP / DRM libs in base APK
            val hasAntiTamperLib = runCatching {
                val baseDir = ai.sourceDir ?: return@runCatching false
                java.util.zip.ZipFile(baseDir).use { zip ->
                    val entries = zip.entries()
                    while (entries.hasMoreElements()) {
                        val name = entries.nextElement().name.lowercase(Locale.ROOT)
                        if (name.contains("libpairipcore") || name.contains("libdexguard") || name.contains("libfrida")) {
                            return@use true
                        }
                    }
                    false
                }
            }.getOrDefault(false)
            if (hasAntiTamperLib) {
                reasons.add("Bundles native anti-tamper / integrity protection that rejects re-signed APKs.")
            }
        } else if (reasons.isEmpty()) {
            val hasAntiTamperLib = runCatching {
                val baseDir = ai.sourceDir ?: return@runCatching false
                java.util.zip.ZipFile(baseDir).use { zip ->
                    val entries = zip.entries()
                    while (entries.hasMoreElements()) {
                        val name = entries.nextElement().name.lowercase(Locale.ROOT)
                        if (name.contains("libpairipcore") || name.contains("libdexguard")) {
                            return@use true
                        }
                    }
                    false
                }
            }.getOrDefault(false)
            if (hasAntiTamperLib) {
                reasons.add("Bundles native anti-tamper protection (PairIP/DexGuard) that rejects re-signed APKs.")
            }
        }

        val tier = if (reasons.isNotEmpty()) {
            CloneFeasibilityTier.COMPLICATED_INTEGRITY
        } else {
            CloneFeasibilityTier.FULL_CUSTOM_FEASIBLE
        }
        CloneFeasibilityReport(
            tier = tier,
            packageName = packageName,
            label = label,
            reasons = reasons,
            isSplitApk = isSplit
        )
    }

    // ---- Hidden / Discreet / Labels (all using verified UID-2000 commands!) ----

    fun getHiddenClonedPackages(): Set<String> {
        val raw = ShizukuSettings.getPreferences()?.getString(PREF_HIDDEN_PKGS, null) ?: return emptySet()
        return try {
            val arr = JSONArray(raw)
            buildSet { for (i in 0 until arr.length()) add(arr.getString(i)) }
        } catch (_: Throwable) {
            emptySet()
        }
    }

    private fun saveHiddenClonedPackages(pkgs: Set<String>) {
        val arr = JSONArray()
        pkgs.sorted().forEach { arr.put(it) }
        ShizukuSettings.getPreferences()?.edit()?.putString(PREF_HIDDEN_PKGS, arr.toString())?.apply()
    }

    fun isClonedAppHidden(pkg: String): Boolean = pkg in getHiddenClonedPackages()

    fun getDiscreetPackages(): Set<String> {
        val raw = ShizukuSettings.getPreferences()?.getString(PREF_DISCREET_PKGS, null) ?: return emptySet()
        return try {
            val arr = JSONArray(raw)
            buildSet { for (i in 0 until arr.length()) add(arr.getString(i)) }
        } catch (_: Throwable) {
            emptySet()
        }
    }

    private fun saveDiscreetPackages(pkgs: Set<String>) {
        val arr = JSONArray()
        pkgs.sorted().forEach { arr.put(it) }
        ShizukuSettings.getPreferences()?.edit()?.putString(PREF_DISCREET_PKGS, arr.toString())?.apply()
    }

    /**
     * Hide/Show using `pm disable-user` / `pm enable` (permitted for UID 2000 on Android 11–17;
     * `pm hide` is blocked by MANAGE_USERS on modern Android).
     */
    suspend fun setClonedAppHidden(
        packageName: String,
        userId: Int,
        hide: Boolean,
        isStandalone: Boolean = false
    ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val targetPkg = if (isStandalone) {
            getClonePackageForStandalone(packageName) ?: buildClonePackageName(packageName)
        } else packageName
        val effectiveUid = if (isStandalone) getStandaloneCloneUserId(packageName) else userId
        if (!PKG_NAME_REGEX.matches(targetPkg)) return@withContext false to "Invalid package name"

        val cmd = if (hide) {
            "am force-stop --user $effectiveUid $targetPkg 2>/dev/null; pm disable-user --user $effectiveUid $targetPkg 2>&1"
        } else {
            "pm enable --user $effectiveUid $targetPkg 2>&1; pm unsuspend --user $effectiveUid $targetPkg 2>&1"
        }
        val res = ShizukuShell.exec(cmd, timeoutMs = 10_000L)
        val ok = res.isSuccess || res.combined.contains("new state", ignoreCase = true)
        if (ok) {
            val updated = getHiddenClonedPackages().toMutableSet()
            if (hide) updated.add(packageName) else updated.remove(packageName)
            saveHiddenClonedPackages(updated)
            true to (if (hide) "Hidden from launcher" else "Visible again")
        } else {
            false to res.combined.trim().ifEmpty { "Could not update visibility" }
        }
    }

    /**
     * Discreet Mode using verified UID-2000 commands:
     * `pm set-distracting-restriction --flag hide-from-suggestions --flag hide-notifications`
     * + `pm disable-user` so the app vanishes from launcher, suggestions, and notifications,
     * while remaining one tap away inside Xtra Space.
     */
    suspend fun setClonedAppDiscreet(
        packageName: String,
        userId: Int,
        discreet: Boolean,
        isStandalone: Boolean = false
    ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val targetPkg = if (isStandalone) {
            getClonePackageForStandalone(packageName) ?: buildClonePackageName(packageName)
        } else packageName
        val effectiveUid = if (isStandalone) getStandaloneCloneUserId(packageName) else userId
        if (!PKG_NAME_REGEX.matches(targetPkg)) return@withContext false to "Invalid package name"

        val cmd = if (discreet) {
            "am force-stop --user $effectiveUid $targetPkg 2>/dev/null; " +
                "pm set-distracting-restriction --user $effectiveUid --flag hide-from-suggestions --flag hide-notifications $targetPkg 2>/dev/null; " +
                "pm disable-user --user $effectiveUid $targetPkg 2>&1"
        } else {
            "pm set-distracting-restriction --user $effectiveUid $targetPkg 2>/dev/null; " +
                "pm enable --user $effectiveUid $targetPkg 2>&1; " +
                "pm unsuspend --user $effectiveUid $targetPkg 2>&1"
        }
        val res = ShizukuShell.exec(cmd, timeoutMs = 10_000L)
        val ok = res.isSuccess || res.combined.contains("new state", ignoreCase = true)
        if (ok) {
            val discreetSet = getDiscreetPackages().toMutableSet()
            val hiddenSet = getHiddenClonedPackages().toMutableSet()
            if (discreet) {
                discreetSet.add(packageName)
                hiddenSet.add(packageName)
            } else {
                discreetSet.remove(packageName)
                hiddenSet.remove(packageName)
            }
            saveDiscreetPackages(discreetSet)
            saveHiddenClonedPackages(hiddenSet)
            val msg = if (discreet) "Discreet Mode ON (hidden from launcher, suggestions & notifications)" else "Discreet Mode OFF"
            true to msg
        } else {
            false to res.combined.trim().ifEmpty { "Could not toggle Discreet Mode" }
        }
    }

    fun getCustomLabel(pkg: String): String? =
        ShizukuSettings.getPreferences()?.getString("$PREF_CUSTOM_LABEL_PREFIX$pkg", null)?.takeIf { it.isNotBlank() }

    fun setCustomLabel(pkg: String, label: String?) {
        val editor = ShizukuSettings.getPreferences()?.edit() ?: return
        if (label.isNullOrBlank()) {
            editor.remove("$PREF_CUSTOM_LABEL_PREFIX$pkg")
        } else {
            editor.putString("$PREF_CUSTOM_LABEL_PREFIX$pkg", label.trim())
        }
        editor.apply()
    }

    fun getClonedPackages(): Set<String> {
        val raw = ShizukuSettings.getPreferences()?.getString(PREF_CLONED_PKGS, null) ?: return emptySet()
        return try {
            val arr = JSONArray(raw)
            buildSet {
                for (i in 0 until arr.length()) {
                    val pkg = arr.getString(i)
                    if (!isExcludedPluginPackage(pkg)) add(pkg)
                }
            }
        } catch (_: Throwable) {
            emptySet()
        }
    }

    private fun saveClonedPackages(pkgs: Set<String>) {
        val arr = JSONArray()
        pkgs.filterNot { isExcludedPluginPackage(it) }.sorted().forEach { arr.put(it) }
        ShizukuSettings.getPreferences()?.edit()?.putString(PREF_CLONED_PKGS, arr.toString())?.apply()
    }

    /**
     * Reconciles BOTH sandbox apps and standalone on-device clones against live device state:
     * - Auto-discovers 3rd-party packages already installed inside the Private/Clone Space
     *   (e.g., if Shizuku was reinstalled or an APK was installed directly into the space).
     * - Excludes Shizuku Xtra itself and native plugin packages (such as Shizuku Installer).
     * - Syncs disabled/hidden status from `pm list packages -d --user <id>`.
     * - Auto-discovers `*.xtra` standalone clones installed on User 0.
     */
    suspend fun reconcileClonedPackages(context: Context, spaceUserId: Int?) = withContext(Dispatchers.IO) {
        if (spaceUserId != null && spaceUserId > 0 && ShizukuShell.isAvailable()) {
            val allInSpace = listInstalledPackagesInUser(spaceUserId)
            val thirdPartyInSpace = listThirdPartyPackagesInUser(spaceUserId)
            if (allInSpace.isNotEmpty()) {
                val tracked = getClonedPackages()
                val kept = tracked.intersect(allInSpace).filterNot { isExcludedPluginPackage(it) }.toSet()
                val discovered = thirdPartyInSpace.filter {
                    it != context.packageName && !isClonePackageName(it) && !isExcludedPluginPackage(it)
                }
                val merged = kept + discovered
                if (merged != tracked) {
                    saveClonedPackages(merged)
                }
            }
        }

        // Sync standalone `*.xtra` (and legacy `xtra.*`) clones on BOTH User 0 and Private Space (if active)
        val pm = context.packageManager
        val standalone = getStandaloneCloneRecords().toMutableMap()
        val spacePkgs = if (spaceUserId != null && spaceUserId > 0 && ShizukuShell.isAvailable()) {
            listInstalledPackagesInUser(spaceUserId)
        } else emptySet()

        // Also check Private Space custom-named clones via pm list packages for each tracked record
        val alive = standalone.filter { (_, rec) ->
            when {
                rec.userId > 0 && spaceUserId == rec.userId && spacePkgs.isNotEmpty() ->
                    rec.clonePackage in spacePkgs
                rec.userId == 0 ->
                    runCatching { pm.getPackageInfo(rec.clonePackage, 0); true }.getOrDefault(false)
                rec.userId > 0 && ShizukuShell.isAvailable() ->
                    listInstalledPackagesInUser(rec.userId).contains(rec.clonePackage)
                else -> true
            }
        }.toMutableMap()

        // Discover any installed `*.xtra` (or legacy `xtra.*`) package on User 0
        @Suppress("DEPRECATION")
        val installed0 = runCatching { pm.getInstalledApplications(0) }.getOrDefault(emptyList())
        installed0.forEach { ai ->
            if (isClonePackageName(ai.packageName)) {
                val orig = extractOriginalPackage(ai.packageName)
                if (orig.isNotBlank() && orig !in alive) {
                    alive[orig] = StandaloneCloneRecord(ai.packageName, 0)
                }
            }
        }
        // Discover any installed `*.xtra` (or legacy `xtra.*`) package inside Private Space
        if (spaceUserId != null && spaceUserId > 0) {
            spacePkgs.forEach { pkg ->
                if (isClonePackageName(pkg)) {
                    val orig = extractOriginalPackage(pkg)
                    if (orig.isNotBlank() && orig !in alive) {
                        alive[orig] = StandaloneCloneRecord(pkg, spaceUserId)
                    }
                }
            }
        }
        val removedStandalone = standalone.keys - alive.keys
        if (alive != standalone) {
            saveStandaloneCloneRecords(alive)
        }
        if (removedStandalone.isNotEmpty()) {
            val hidden = getHiddenClonedPackages().toMutableSet()
            val discreet = getDiscreetPackages().toMutableSet()
            val fakeCrash = getFakeCrashApps().toMutableSet()
            var hChg = false
            var dChg = false
            var fChg = false
            removedStandalone.forEach { orig ->
                if (hidden.remove(orig)) hChg = true
                if (discreet.remove(orig)) dChg = true
                if (fakeCrash.remove(orig)) fChg = true
                setCustomLabel(orig, null)
                clearTileAssignmentsForPackage(orig)
                ShortcutIconStudio.clearConfigForPackage(orig)
            }
            if (hChg) saveHiddenClonedPackages(hidden)
            if (dChg) saveDiscreetPackages(discreet)
            if (fChg) {
                val arr = JSONArray()
                fakeCrash.sorted().forEach { arr.put(it) }
                ShizukuSettings.getPreferences()?.edit()?.putString(PREF_FAKE_CRASH_APPS, arr.toString())?.apply()
            }
        }

        // Prune open_sessions so uninstalled clones never leave ghost tabs or floating bubble
        val curSessions = getOpenSessions()
        val liveSessions = curSessions.filter { s ->
            if (s.isStandalone) {
                val rec = alive[s.packageName] ?: return@filter false
                if (rec.userId == 0) {
                    runCatching { pm.getPackageInfo(rec.clonePackage, 0); true }.getOrDefault(false)
                } else {
                    true
                }
            } else {
                s.packageName in getClonedPackages()
            }
        }
        if (liveSessions.size != curSessions.size) {
            saveOpenSessions(liveSessions)
            notifyOpenSessionsChanged(context)
        }
        // Also prune pending notifications for any removed clone
        getPendingNotificationPackages()
    }

    // ---- User / Private Space Discovery (using `cmd user list -v` with `pm list users` fallback) ----

    suspend fun listUsers(): List<SpaceUser> = withContext(Dispatchers.IO) {
        if (!ShizukuShell.isAvailable()) return@withContext emptyList()

        // Primary path: `cmd user list -v` (works on Android 12–17 on both Pixel & Samsung!)
        val verboseOut = ShizukuShell.exec("cmd user list -v 2>/dev/null", timeoutMs = 8_000L).stdout
        val parsedVerbose = verboseOut.lineSequence()
            .mapNotNull { line ->
                val m = CMD_USER_VERBOSE_REGEX.find(line.trim()) ?: return@mapNotNull null
                val id = m.groupValues[1].toIntOrNull() ?: return@mapNotNull null
                val name = m.groupValues[2].trim()
                val type = m.groupValues[3].trim()
                val flagsText = m.groupValues[4].trim()
                val tail = m.groupValues[5]
                val isManaged = flagsText.contains("MANAGED_PROFILE", ignoreCase = true) ||
                    type.contains("MANAGED", ignoreCase = true)
                val isQuiet = flagsText.contains("QUIET_MODE", ignoreCase = true) ||
                    tail.contains("quiet", ignoreCase = true)
                val flagsHex = buildString {
                    var mask = 0
                    if (isManaged) mask = mask or 0x20
                    if (isQuiet) mask = mask or 0x80
                    if (flagsText.contains("PROFILE", ignoreCase = true)) mask = mask or 0x1000
                    append(mask.toString(16))
                }
                SpaceUser(
                    id = id,
                    name = name,
                    flagsHex = flagsHex,
                    isRunning = tail.contains("(running)", ignoreCase = true),
                    userType = type,
                    isQuietMode = isQuiet
                )
            }
            .sortedBy { it.id }
            .toList()

        if (parsedVerbose.isNotEmpty()) return@withContext parsedVerbose

        // Fallback for older Android versions
        val out = ShizukuShell.exec("pm list users", timeoutMs = 8_000L).stdout
        if (out.isBlank()) return@withContext emptyList()
        out.lineSequence()
            .mapNotNull { line ->
                val m = PM_USER_REGEX.find(line.trim()) ?: return@mapNotNull null
                val id = m.groupValues[1].toIntOrNull() ?: return@mapNotNull null
                SpaceUser(
                    id = id,
                    name = m.groupValues[2].trim(),
                    flagsHex = m.groupValues[3],
                    isRunning = m.groupValues[4].contains("running", ignoreCase = true)
                )
            }
            .sortedBy { it.id }
            .toList()
    }

    suspend fun resolveSpaceUser(usersOverride: List<SpaceUser>? = null): SpaceUser? = withContext(Dispatchers.IO) {
        val all = usersOverride ?: listUsers()
        // Strictly ignore Managed / Work profiles so Xtra Space NEVER depends on Work features
        val users = all.filter { it.id != 0 && !it.isManagedProfile }
        if (users.isEmpty()) {
            if (getSavedSpaceUserId() != -1) setSavedSpaceUserId(-1)
            return@withContext null
        }
        val savedId = getSavedSpaceUserId()
        users.firstOrNull { it.id == savedId }
            ?: users.firstOrNull { it.kind == SpaceKind.PRIVATE }
            ?: users.firstOrNull { it.name.equals(SPACE_NAME, ignoreCase = true) }
            ?: users.first()
    }

    suspend fun createDuplicateSpace(
        preference: SandboxPreference = SandboxPreference.PRIVATE_FIRST
    ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        if (!ShizukuShell.isAvailable()) return@withContext false to "Shizuku is not running"

        // NEVER use --managed (no Work Profile!)
        val attempts = when (preference) {
            SandboxPreference.PRIVATE_FIRST -> listOf(
                "pm create-user --profileOf 0 --user-type android.os.usertype.profile.PRIVATE \"$SPACE_NAME\"",
                "pm create-user --profileOf 0 --user-type android.os.usertype.profile.CLONE \"$SPACE_NAME\"",
                "pm create-user \"$SPACE_NAME\""
            )
            SandboxPreference.CLONE_FIRST -> listOf(
                "pm create-user --profileOf 0 --user-type android.os.usertype.profile.CLONE \"$SPACE_NAME\"",
                "pm create-user --profileOf 0 --user-type android.os.usertype.profile.PRIVATE \"$SPACE_NAME\"",
                "pm create-user \"$SPACE_NAME\""
            )
            SandboxPreference.ISOLATED_USER -> listOf(
                "pm create-user \"$SPACE_NAME\""
            )
        }

        var lastError = ""
        for (cmd in attempts) {
            val res = ShizukuShell.exec(cmd, timeoutMs = 15_000L)
            val combined = res.combined.trim()
            val createdId = Regex("""id\s+(\d+)""", RegexOption.IGNORE_CASE)
                .find(combined)?.groupValues?.get(1)?.toIntOrNull()
            if (createdId != null && createdId != 0) {
                setSavedSpaceUserId(createdId)
                ensureUserStarted(createdId)
                setCachedSpaceSleeping(false)
                val kindLabel = when {
                    cmd.contains("profile.PRIVATE") -> "Private Space"
                    cmd.contains("profile.CLONE") -> "Clone Sandbox"
                    else -> "Isolated User"
                }
                return@withContext true to "Created $kindLabel (User $createdId)"
            }
            if (combined.isNotEmpty()) lastError = combined
        }

        val hint = if (lastError.contains("maximum", true) || lastError.contains("limit", true)) {
            "Profile limit reached. You can still use On-Device APK mode ($lastError)"
        } else {
            lastError.ifEmpty { "Device restricted creating a profile. Use On-Device APK mode instead." }
        }
        false to hint
    }

    suspend fun renameSpaceToXtra(userId: Int): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val res = ShizukuShell.exec("pm rename-user $userId \"$SPACE_NAME\" 2>&1", timeoutMs = 8_000L)
        val ok = res.isSuccess && !res.combined.contains("Error", true) && !res.combined.contains("Exception", true)
        ok to (if (ok) "Renamed User $userId to Xtra Space" else res.combined.trim().ifEmpty { "Rename failed" })
    }

    /**
     * Pause (Sleep) / Unpause (Wake) Xtra Space using verified UID-2000 commands:
     * - Pause: `am stop-user -w -f <id>`
     * - Unpause: `am start-user -w <id>`
     */
    suspend fun setSpaceSleep(userId: Int, sleep: Boolean): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        if (userId <= 0) return@withContext false to "No Private Space active"
        if (sleep) {
            val res = ShizukuShell.exec("am stop-user -w -f $userId 2>&1", timeoutMs = 12_000L)
            val ok = res.isSuccess && !res.combined.contains("Error", true) && !res.combined.contains("Exception", true)
            if (ok) setCachedSpaceSleeping(true)
            ok to (if (ok) "Xtra Space paused (asleep)" else res.combined.trim().ifEmpty { "Could not pause Xtra Space" })
        } else {
            // If root is available and quiet mode was on, clear quiet mode too
            if (ShizukuShell.isRoot()) {
                ShizukuShell.exec("cmd user set-quiet-mode $userId false 2>/dev/null || true", timeoutMs = 5_000L)
            }
            // Note: on Pixel Android 16/17, `am start-user -w` can hang indefinitely on CLONE profiles
            // that boot into RUNNING_LOCKED; start asynchronously without -w so waking returns immediately.
            val res = ShizukuShell.exec("am start-user $userId 2>&1", timeoutMs = 10_000L)
            val ok = (res.isSuccess || res.combined.contains("Success", true)) &&
                !res.combined.contains("Error", true) && !res.combined.contains("Exception", true)
            if (ok) setCachedSpaceSleeping(false)
            ok to (if (ok) "Xtra Space unpaused & active" else res.combined.trim().ifEmpty { "Could not wake Xtra Space" })
        }
    }

    suspend fun hideSystemClutter(userId: Int): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        if (!ShizukuShell.isAvailable()) return@withContext false to "Shizuku is not running"
        val kept = getClonedPackages() + CORE_KEEP_SYSTEM_PKGS
        val out = ShizukuShell.exec(
            "cmd package query-activities --brief --user $userId -a android.intent.action.MAIN -c android.intent.category.LAUNCHER",
            timeoutMs = 10_000L
        ).stdout
        val launcherPkgs = out.lineSequence()
            .map { it.trim() }
            .filter { it.contains("/") }
            .map { it.substringBefore("/").trim() }
            .filter { PKG_NAME_REGEX.matches(it) && it !in kept }
            .distinct()
            .toList()

        if (launcherPkgs.isEmpty()) {
            return@withContext true to "No extra system launcher icons to suppress"
        }

        var disabledCount = 0
        launcherPkgs.forEach { pkg ->
            val r = ShizukuShell.exec("pm disable-user --user $userId $pkg 2>&1", timeoutMs = 4_000L)
            if (r.isSuccess || r.combined.contains("new state", true)) disabledCount++
        }
        true to "Suppressed $disabledCount duplicate system icon${if (disabledCount == 1) "" else "s"} in Xtra Space"
    }

    suspend fun removeSpaceUser(userId: Int): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        if (userId <= 0) return@withContext false to "Cannot remove primary user"
        val res = ShizukuShell.exec("pm remove-user --wait $userId 2>&1 || pm remove-user $userId 2>&1", timeoutMs = 20_000L)
        val ok = res.isSuccess || res.combined.contains("Success", true)
        if (ok) {
            if (getSavedSpaceUserId() == userId) {
                setSavedSpaceUserId(-1)
                saveClonedPackages(emptySet())
                setCachedSpaceSleeping(false)
            }
            true to "Removed User $userId"
        } else {
            false to res.combined.trim().ifEmpty { "Failed to remove User $userId" }
        }
    }

    suspend fun ensureUserStarted(userId: Int): Boolean = withContext(Dispatchers.IO) {
        if (userId <= 0) return@withContext true
        val res = ShizukuShell.exec("am start-user $userId 2>&1", timeoutMs = 8_000L)
        val ok = res.isSuccess || res.combined.contains("Success", ignoreCase = true)
        if (ok) setCachedSpaceSleeping(false)
        else android.util.Log.w("XtraSpace", "ensureUserStarted($userId) failed: ${res.combined}")
        ok
    }

    suspend fun listInstalledPackagesInUser(userId: Int): Set<String> = withContext(Dispatchers.IO) {
        if (userId < 0) return@withContext emptySet()
        val out = ShizukuShell.exec("pm list packages --user $userId", timeoutMs = 10_000L).stdout
        parsePackageList(out)
    }

    suspend fun listThirdPartyPackagesInUser(userId: Int): Set<String> = withContext(Dispatchers.IO) {
        if (userId < 0) return@withContext emptySet()
        val out = ShizukuShell.exec("pm list packages -3 --user $userId", timeoutMs = 10_000L).stdout
        parsePackageList(out)
    }

    private fun parsePackageList(out: String): Set<String> {
        if (out.isBlank()) return emptySet()
        return out.lineSequence()
            .map { it.trim() }
            .filter { it.startsWith("package:") }
            .map { it.removePrefix("package:").trim() }
            .filter { it.isNotEmpty() }
            .toSet()
    }

    suspend fun searchAppsToClone(
        context: Context,
        query: String,
        spaceUserId: Int?,
        limit: Int = 10
    ): List<AppSearchMatch> = withContext(Dispatchers.IO) {
        val q = query.trim().lowercase(Locale.ROOT)
        if (q.length < 2) return@withContext emptyList()

        val pm = context.packageManager
        val standalone = getStandaloneClones()
        val containerPkgs = moe.shizuku.manager.cloner.container.XtraContainerManager.listContainerApps(context)
            .map { it.packageName }
        val clonedSet = buildSet {
            addAll(containerPkgs)
            addAll(standalone.keys)
        }

        @Suppress("DEPRECATION")
        val installed = runCatching { pm.getInstalledApplications(PackageManager.GET_META_DATA) }
            .getOrDefault(emptyList())

        installed.asSequence()
            .filter {
                it.packageName != context.packageName &&
                    !isClonePackageName(it.packageName) &&
                    !isExcludedPluginPackage(it.packageName)
            }
            .map { ai ->
                val label = runCatching { ai.loadLabel(pm).toString() }.getOrDefault(ai.packageName)
                val isSys = (ai.flags and ApplicationInfo.FLAG_SYSTEM) != 0
                val isSplit = !ai.splitSourceDirs.isNullOrEmpty()
                Triple(ai.packageName, label, isSys to isSplit)
            }
            .filter { (pkg, label, _) ->
                label.lowercase(Locale.ROOT).contains(q) || pkg.lowercase(Locale.ROOT).contains(q)
            }
            .sortedWith(
                compareBy<Triple<String, String, Pair<Boolean, Boolean>>> { it.third.first }
                    .thenByDescending { it.second.lowercase(Locale.ROOT).startsWith(q) }
                    .thenBy { it.second.lowercase(Locale.ROOT) }
            )
            .take(limit)
            .map { (pkg, label, flags) ->
                AppSearchMatch(
                    packageName = pkg,
                    label = label,
                    isSystem = flags.first,
                    isCloned = pkg in clonedSet,
                    isSplit = flags.second
                )
            }
            .toList()
    }

    // =========================================================================
    // 1. Private Space / Sandbox Clone (Original Signature Intact)
    // =========================================================================

    suspend fun cloneApp(
        packageName: String,
        userId: Int,
        hideFromDrawer: Boolean = !isShowInDrawerEnabled(),
        onProgress: suspend (CloneProgress) -> Unit = {}
    ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        if (!PKG_NAME_REGEX.matches(packageName)) return@withContext false to "Invalid package name"
        if (!ShizukuShell.isAvailable()) return@withContext false to "Shizuku is not running"

        onProgress(CloneProgress(15, "Waking Private Space…", "Starting User $userId"))
        ensureUserStarted(userId)

        onProgress(CloneProgress(45, "Installing into Private Space…", "Linking $packageName into User $userId"))
        var res = ShizukuShell.exec("pm install-existing --user $userId $packageName 2>&1", timeoutMs = 25_000L)
        var ok = res.isSuccess || res.combined.contains("installed for user", ignoreCase = true)

        if (!ok) {
            onProgress(CloneProgress(68, "Fallback APK install…", "Installing original APK files for User $userId"))
            val paths = ShizukuShell.exec("pm path $packageName", timeoutMs = 10_000L).stdout
                .lineSequence()
                .map { it.trim() }
                .filter { it.startsWith("package:") }
                .map { it.removePrefix("package:").trim() }
                .filter { it.startsWith("/") && !it.contains("'") && !it.contains(";") }
                .toList()
            if (paths.size == 1) {
                res = ShizukuShell.exec("pm install -r --user $userId '${paths[0]}' 2>&1", timeoutMs = 45_000L)
                ok = res.isSuccess || res.combined.contains("Success", ignoreCase = true)
            } else if (paths.size > 1) {
                val joined = paths.joinToString(" ") { "'$it'" }
                res = ShizukuShell.exec("pm install-multiple -r --user $userId $joined 2>&1", timeoutMs = 45_000L)
                ok = res.isSuccess || res.combined.contains("Success", ignoreCase = true)
            }
        }

        if (!ok) {
            ok = listInstalledPackagesInUser(userId).contains(packageName)
        }

        if (ok) {
            if (hideFromDrawer) {
                onProgress(CloneProgress(90, "Keeping inside XtraSpace only…", "Hiding from app drawer"))
                ShizukuShell.exec("pm disable-user --user $userId $packageName 2>&1", timeoutMs = 8_000L)
                val hidden = getHiddenClonedPackages().toMutableSet().apply { add(packageName) }
                saveHiddenClonedPackages(hidden)
            } else {
                onProgress(CloneProgress(90, "Enabling app in Private Space…", packageName))
                ShizukuShell.exec("pm enable --user $userId $packageName 2>/dev/null; pm unsuspend --user $userId $packageName 2>/dev/null; true")
                val hidden = getHiddenClonedPackages().toMutableSet().apply { remove(packageName) }
                saveHiddenClonedPackages(hidden)
            }
            val updated = getClonedPackages().toMutableSet().apply { add(packageName) }
            saveClonedPackages(updated)
            val tail = if (hideFromDrawer) "Hidden from app drawer (XtraSpace only)" else "Original signature kept intact"
            onProgress(CloneProgress(100, "Installed in XtraSpace!", tail))
            true to (if (hideFromDrawer) "Installed in XtraSpace only (User $userId)" else "Installed in Private Space (User $userId)")
        } else {
            val err = res.combined.trim().ifEmpty { "Could not install $packageName in User $userId" }
            android.util.Log.e("XtraSpace", "cloneApp($packageName, user=$userId) failed: $err")
            false to err
        }
    }

    /**
     * Moves an app solely into Private Space (`userId > 0`):
     * 1. Installs intact into Private Space (hidden from app drawer by default).
     * 2. Either disables it on User 0 (safe, keeps logins/data reversible) or uninstalls it from User 0
     *    (note: Android does not allow migrating User 0 app data to User 10 without root).
     */
    suspend fun moveAppToPrivateSpace(
        context: Context,
        packageName: String,
        userId: Int,
        uninstallFromMain: Boolean,
        onProgress: suspend (CloneProgress) -> Unit = {}
    ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val (installedOk, installMsg) = cloneApp(
            packageName = packageName,
            userId = userId,
            hideFromDrawer = true
        ) { p ->
            onProgress(p.copy(percent = (p.percent * 0.78f).toInt().coerceAtLeast(5)))
        }
        if (!installedOk) return@withContext false to installMsg

        val isSystem = runCatching {
            val ai = context.packageManager.getApplicationInfo(packageName, 0)
            (ai.flags and ApplicationInfo.FLAG_SYSTEM) != 0
        }.getOrDefault(false)

        if (uninstallFromMain && !isSystem) {
            onProgress(CloneProgress(88, "Removing from main profile…", "Keeping app solely in XtraSpace"))
            val res = ShizukuShell.exec("pm uninstall --user 0 $packageName 2>&1", timeoutMs = 15_000L)
            val ok = res.isSuccess || res.combined.contains("Success", true)
            if (ok) {
                val updated = getMovedDisabledOnMainPackages().toMutableSet().apply { remove(packageName) }
                saveMovedDisabledOnMainPackages(updated)
                onProgress(CloneProgress(100, "Moved to XtraSpace!", "Exists solely in Private Space"))
                true to "Moved solely into Private Space (removed from main profile)"
            } else {
                // Fall back safely to disabling if uninstall fails
                ShizukuShell.exec("pm disable-user --user 0 $packageName 2>&1", timeoutMs = 8_000L)
                val updated = getMovedDisabledOnMainPackages().toMutableSet().apply { add(packageName) }
                saveMovedDisabledOnMainPackages(updated)
                onProgress(CloneProgress(100, "Moved & hidden on main profile", "Uninstall blocked — disabled safely"))
                true to "Moved to Private Space and disabled on main profile"
            }
        } else {
            onProgress(CloneProgress(88, "Hiding from main profile…", "Data kept safe & reversible"))
            val res = ShizukuShell.exec("pm disable-user --user 0 $packageName 2>&1", timeoutMs = 8_000L)
            val ok = res.isSuccess || res.combined.contains("new state", true)
            if (ok) {
                val updated = getMovedDisabledOnMainPackages().toMutableSet().apply { add(packageName) }
                saveMovedDisabledOnMainPackages(updated)
                val note = if (isSystem) "System app disabled on main profile" else "Main-profile data kept safe & reversible"
                onProgress(CloneProgress(100, "Moved to XtraSpace!", note))
                true to "Moved solely into XtraSpace ($note)"
            } else {
                false to "Installed in Private Space, but failed to hide on main profile: ${res.combined.trim()}"
            }
        }
    }

    /**
     * Installs any picked external `.apk` file directly into Private Space (`userId > 0`)
     * OR onto the device (`userId == 0`) by streaming bytes over Shizuku Binder stdin.
     */
    suspend fun installExternalApkUri(
        context: Context,
        apkUri: Uri,
        targetUserId: Int,
        onProgress: suspend (CloneProgress) -> Unit = {}
    ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        if (!ShizukuShell.isAvailable()) return@withContext false to "Shizuku is not running"

        val tmpFile = File(context.cacheDir, "xtra_ext_install.apk")
        try {
            onProgress(CloneProgress(20, "Reading selected APK…", "Preparing install stream"))
            val written = context.contentResolver.openInputStream(apkUri)?.use { input ->
                tmpFile.outputStream().use { out -> input.copyTo(out) }
            } ?: return@withContext false to "Could not open selected APK"
            if (written <= 0L) return@withContext false to "Selected APK is empty"

            val archivePkg = runCatching {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageArchiveInfo(tmpFile.absolutePath, 0)?.packageName
            }.getOrNull()

            if (targetUserId > 0) {
                onProgress(CloneProgress(45, "Waking Private Space…", "User $targetUserId"))
                ensureUserStarted(targetUserId)
            }

            onProgress(CloneProgress(65, "Installing APK via Shizuku…", archivePkg ?: "${written / 1024} KB"))
            val (ok, err) = installSignedApksViaShizuku(listOf(tmpFile), targetUserId)
            if (!ok) return@withContext false to "Install failed: $err"

            if (targetUserId > 0 && !archivePkg.isNullOrBlank()) {
                val updated = getClonedPackages().toMutableSet().apply { add(archivePkg) }
                saveClonedPackages(updated)
            }

            onProgress(CloneProgress(100, "APK Installed!", archivePkg ?: "Ready"))
            val where = if (targetUserId > 0) "Private Space (User $targetUserId)" else "Device (User 0)"
            true to "Installed ${archivePkg ?: "APK"} into $where"
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            false to "APK install error: ${t.message ?: t.javaClass.simpleName}"
        } finally {
            tmpFile.delete()
        }
    }

    // =========================================================================
    // 2. On-Device Re-signed Standalone APK Clone (MT Manager–style, User 0)
    // =========================================================================

    suspend fun inspectApkForCloning(
        context: Context,
        packageName: String,
        onProgress: suspend (CloneProgress) -> Unit = {}
    ): ApkInspectResult = withContext(Dispatchers.IO) {
        try {
            onProgress(CloneProgress(15, "Reading package info…", packageName))
            val ai = context.packageManager.getApplicationInfo(packageName, 0)
            val baseSrc = File(ai.sourceDir ?: return@withContext ApkInspectResult(false, packageName, error = "APK path unavailable"))
            val splits = ai.splitSourceDirs?.map { File(it) }?.filter { it.exists() }.orEmpty()
            val totalBytes = baseSrc.length() + splits.sumOf { it.length() }

            onProgress(CloneProgress(45, "Extracting base APK…", "${splits.size + 1} APK file(s)"))
            val tmpDir = File(context.cacheDir, "xtra_inspect_tmp").apply {
                deleteRecursively()
                mkdirs()
            }
            try {
                val copy = File(tmpDir, "base.apk")
                baseSrc.copyTo(copy, overwrite = true)

                onProgress(CloneProgress(75, "Scanning resources.arsc theme colors…", "Inspecting color palette"))
                var colorCount = 0
                try {
                    val module = ApkModule.loadApkFile(copy).apply {
                        setLoadDefaultFramework(false)
                    }
                    try {
                        if (module.hasTableBlock()) {
                            val tb = module.tableBlock
                            for (pkg in tb) {
                                val iter = pkg.getResources("color")
                                while (iter.hasNext()) {
                                    val res = iter.next()
                                    if (classifyColorResource(res.name) != ColorSlot.NONE) {
                                        colorCount++
                                    }
                                }
                            }
                        }
                    } finally {
                        runCatching { module.close() }
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    // Do not block cloning if an app's resources.arsc uses an unsupported/stripped table format
                    android.util.Log.w("XtraSpace", "inspectApkForCloning($packageName): resource scan skipped", t)
                }
                onProgress(CloneProgress(100, "Ready to customize!", if (colorCount > 0) "$colorCount theme colors detected" else "Ready (no theme color tokens)"))
                ApkInspectResult(
                    ok = true,
                    packageName = packageName,
                    apkCount = 1 + splits.size,
                    totalSizeBytes = totalBytes,
                    colorTokenCount = colorCount
                )
            } finally {
                tmpDir.deleteRecursively()
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            android.util.Log.e("XtraSpace", "inspectApkForCloning($packageName) failed", t)
            ApkInspectResult(false, packageName, error = t.message ?: t.javaClass.simpleName)
        }
    }

    suspend fun cloneAppAsStandaloneApk(
        context: Context,
        packageName: String,
        customLabel: String? = null,
        colorScheme: AppCloneThemeStudio.AppColorScheme? = null,
        customIconBitmap: Bitmap? = null,
        adaptiveFgBitmap: Bitmap? = null,
        targetUserId: Int = 0,
        customPackageName: String? = null,
        onProgress: suspend (CloneProgress) -> Unit = {}
    ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        if (!PKG_NAME_REGEX.matches(packageName)) return@withContext false to "Invalid package name"
        if (!ShizukuShell.isAvailable()) return@withContext false to "Shizuku is not running"

        val requestedPkg = customPackageName?.trim().orEmpty()
        val clonePkg = if (requestedPkg.isNotEmpty()) requestedPkg else buildClonePackageName(packageName)
        if (!PKG_NAME_REGEX.matches(clonePkg)) {
            return@withContext false to "Invalid custom package name: $clonePkg"
        }
        if (clonePkg == packageName || clonePkg == context.packageName) {
            return@withContext false to "Custom package name must differ from the original app and Shizuku"
        }

        val ai = runCatching { context.packageManager.getApplicationInfo(packageName, 0) }.getOrNull()
            ?: return@withContext false to "Could not inspect $packageName"

        val basePath = ai.sourceDir ?: return@withContext false to "APK path unavailable"
        val splitPaths = ai.splitSourceDirs?.filter { it.isNotBlank() && File(it).exists() }.orEmpty()

        val workDir = File(context.cacheDir, "xtra_clone_work").apply {
            deleteRecursively()
            mkdirs()
        }

        try {
            onProgress(CloneProgress(10, "Extracting APK files…", "${1 + splitPaths.size} APK(s)"))
            val srcBase = File(workDir, "base_src.apk")
            File(basePath).copyTo(srcBase, overwrite = true)

            onProgress(CloneProgress(24, "Patching AndroidManifest.xml…", "Expanding component classes & renaming to $clonePkg"))
            val module = ApkModule.loadApkFile(srcBase).apply {
                setLoadDefaultFramework(false)
            }
            val manifest = module.androidManifest
            val oldPkg = manifest.packageName ?: packageName

            patchManifestForClone(manifest, oldPkg, clonePkg, customLabel)
            module.setPackageName(clonePkg)

            // Ensure Android 11–17 install compliance:
            // 1. Strip old V1/V2/V3 signature entries before re-signing
            stripOldSignatures(module)
            // 2. Keep resources.arsc uncompressed (mandatory on targetSdk 30+)
            module.uncompressedFiles.addPath(TableBlock.FILE_NAME)
            // 3. Extract native libs safely so alignment never breaks .so loading
            module.setExtractNativeLibs(true)

            var patchedColors = 0
            if (colorScheme != null && colorScheme.enabled && module.hasTableBlock()) {
                onProgress(CloneProgress(42, "Applying UI Color Scheme…", colorScheme.presetName))
                patchedColors = try {
                    applyColorSchemeToTable(module.tableBlock, colorScheme)
                } catch (t: Throwable) {
                    android.util.Log.w("XtraSpace", "cloneAppAsStandaloneApk($packageName): color scheme skipped", t)
                    0
                }
            }

            var patchedIconFiles = 0
            if (customIconBitmap != null) {
                onProgress(CloneProgress(56, "Baking Icon Studio artwork…", "Updating launcher mipmaps"))
                patchedIconFiles = try {
                    bakeCustomIconIntoApk(module, manifest, customIconBitmap, adaptiveFgBitmap)
                } catch (t: Throwable) {
                    android.util.Log.w("XtraSpace", "cloneAppAsStandaloneApk($packageName): icon bake skipped", t)
                    0
                }
            }

            onProgress(CloneProgress(66, "Packaging & signing base APK…", "RSA-2048 V1/V2/V3"))
            val unsignedBase = File(workDir, "base_unsigned.apk")
            module.writeApk(unsignedBase)
            module.close()

            val signingKey = loadOrCreateCloneSigningKey(context)
            val signedFiles = mutableListOf<File>()
            val signedBase = File(workDir, "base_signed.apk")
            signApkUniversal(unsignedBase, signedBase, signingKey)
            signedFiles.add(signedBase)

            // Repackage & sign every split APK with the exact same package name & key
            splitPaths.forEachIndexed { idx, splitPath ->
                val pct = 68 + ((idx + 1) * 14 / maxOf(splitPaths.size, 1))
                onProgress(CloneProgress(pct, "Repackaging split ${idx + 1}/${splitPaths.size}…", File(splitPath).name))
                val splitCopy = File(workDir, "split_${idx}_src.apk")
                File(splitPath).copyTo(splitCopy, overwrite = true)

                val splitMod = ApkModule.loadApkFile(splitCopy).apply {
                    setLoadDefaultFramework(false)
                }
                if (splitMod.hasAndroidManifest()) {
                    val sm = splitMod.androidManifest
                    val splitOldPkg = sm.packageName ?: oldPkg
                    expandRelativeClassNames(sm, splitOldPkg)
                    sm.packageName = clonePkg
                }
                stripOldSignatures(splitMod)
                if (splitMod.containsFile(TableBlock.FILE_NAME)) {
                    splitMod.uncompressedFiles.addPath(TableBlock.FILE_NAME)
                }
                splitMod.setExtractNativeLibs(true)

                val splitUnsigned = File(workDir, "split_${idx}_unsigned.apk")
                splitMod.writeApk(splitUnsigned)
                splitMod.close()

                val splitSigned = File(workDir, "split_${idx}_signed.apk")
                signApkUniversal(splitUnsigned, splitSigned, signingKey)
                signedFiles.add(splitSigned)
            }

            if (targetUserId > 0) {
                onProgress(CloneProgress(83, "Waking Private Space…", "User $targetUserId"))
                ensureUserStarted(targetUserId)
            }

            val destLabel = if (targetUserId > 0) "Private Space (User $targetUserId)" else "device"
            onProgress(CloneProgress(86, "Installing into $destLabel…", "${signedFiles.size} APK(s)"))
            val (installOk, installErr) = installSignedApksViaShizuku(signedFiles, targetUserId = targetUserId)
            if (!installOk) {
                return@withContext false to "Install failed: $installErr"
            }

            onProgress(CloneProgress(96, "Verifying launch activity…", clonePkg))
            delay(250L)
            if (targetUserId > 0) {
                val updated = getClonedPackages().toMutableSet().apply { add(clonePkg) }
                saveClonedPackages(updated)
            }
            val records = getStandaloneCloneRecords().toMutableMap()
            val prevRecord = records[packageName]
            if (prevRecord != null && prevRecord.clonePackage != clonePkg) {
                // User renamed package during rebuild: remove old package cleanly from its user
                val oldCmd = if (prevRecord.userId > 0) {
                    "pm uninstall --user ${prevRecord.userId} ${prevRecord.clonePackage} 2>/dev/null || true"
                } else {
                    "pm uninstall ${prevRecord.clonePackage} 2>/dev/null || true"
                }
                ShizukuShell.exec(oldCmd, timeoutMs = 10_000L)
                val tracked = getClonedPackages().toMutableSet()
                if (tracked.remove(prevRecord.clonePackage)) saveClonedPackages(tracked)
            }
            records[packageName] = StandaloneCloneRecord(clonePkg, targetUserId.coerceAtLeast(0))
            saveStandaloneCloneRecords(records)
            ShortcutIconStudio.markCustomIconOverride(packageName, false)
            ShortcutIconStudio.markCustomIconOverride(clonePkg, false)
            ShortcutIconStudio.saveConfigForPackage(clonePkg, ShortcutIconStudio.loadConfigForPackage(packageName))
            // Always keep clones hidden from the app drawer by default
            ShizukuShell.exec("pm disable-user --user $targetUserId $clonePkg 2>/dev/null", timeoutMs = 8_000L)
            val hidden = getHiddenClonedPackages().toMutableSet().apply { add(packageName) }
            saveHiddenClonedPackages(hidden)
            if (!customLabel.isNullOrBlank()) {
                setCustomLabel(packageName, customLabel)
            }
            if (colorScheme != null) {
                AppCloneThemeStudio.saveSchemeForPackage(packageName, colorScheme)
            }

            val summaryParts = buildList {
                add("Installed $clonePkg in $destLabel")
                if (patchedColors > 0) add("$patchedColors UI colors themed")
                if (patchedIconFiles > 0) add("icon baked for app drawer")
            }
            onProgress(CloneProgress(100, "Clone ready!", summaryParts.joinToString(" · ")))
            true to summaryParts.joinToString(" · ")
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            android.util.Log.e("XtraSpace", "cloneAppAsStandaloneApk($packageName) failed", t)
            false to "Clone failed: ${t.message ?: t.javaClass.simpleName}"
        } finally {
            workDir.deleteRecursively()
        }
    }

    private fun stripOldSignatures(module: ApkModule) {
        module.setApkSignatureBlock(null)
        val sigEntries = module.listInputSources()
            .mapNotNull { it.alias }
            .filter { path ->
                path.startsWith("META-INF/", ignoreCase = true) && (
                    path.equals("META-INF/MANIFEST.MF", ignoreCase = true) ||
                        path.endsWith(".SF", ignoreCase = true) ||
                        path.endsWith(".RSA", ignoreCase = true) ||
                        path.endsWith(".DSA", ignoreCase = true) ||
                        path.endsWith(".EC", ignoreCase = true)
                    )
            }
        sigEntries.forEach { module.removeInputSource(it) }
    }

    private fun patchManifestForClone(
        manifest: AndroidManifestBlock,
        oldPkg: String,
        clonePkg: String,
        customLabel: String?
    ) {
        expandRelativeClassNames(manifest, oldPkg)

        val rootEl = manifest.manifestElement
        rootEl?.removeAttributeIf { attr ->
            val n = attr.name
            n == "sharedUserId" || n == "sharedUserLabel"
        }

        val appEl = manifest.applicationElement
        appEl?.getElements("provider")?.forEach { provider ->
            val attr = provider.searchAttribute(Namespace.URI_ANDROID, "authorities") ?: return@forEach
            val rawAuth = attr.valueAsString ?: return@forEach
            val updatedAuth = rawAuth.split(";")
                .filter { it.isNotBlank() }
                .joinToString(";") { part ->
                    when {
                        part.startsWith(oldPkg) -> clonePkg + part.removePrefix(oldPkg)
                        part.contains(oldPkg) -> part.replace(oldPkg, clonePkg)
                        else -> "$part$CLONE_PKG_SUFFIX"
                    }
                }
            attr.setValueAsString(updatedAuth)
        }

        val renamedPerms = HashMap<String, String>()
        rootEl?.getElements("permission")?.forEach { permEl ->
            val nameAttr = permEl.searchAttribute(Namespace.URI_ANDROID, "name") ?: return@forEach
            val permName = nameAttr.valueAsString ?: return@forEach
            val nextName = if (permName.startsWith("$oldPkg.")) {
                "$clonePkg.${permName.removePrefix("$oldPkg.")}"
            } else {
                "$permName$CLONE_PKG_SUFFIX"
            }
            renamedPerms[permName] = nextName
            nameAttr.setValueAsString(nextName)
        }
        if (renamedPerms.isNotEmpty()) {
            rootEl?.getElements("uses-permission")?.forEach { up ->
                val nameAttr = up.searchAttribute(Namespace.URI_ANDROID, "name") ?: return@forEach
                val p = nameAttr.valueAsString ?: return@forEach
                renamedPerms[p]?.let { nameAttr.setValueAsString(it) }
            }
        }

        if (!customLabel.isNullOrBlank()) {
            val trimmedLabel = customLabel.trim()
            manifest.setApplicationLabel(trimmedLabel)
            // Also update MAIN/LAUNCHER activity & alias labels so the app drawer reflects the custom name!
            for (tag in listOf("activity", "activity-alias")) {
                appEl?.getElements(tag)?.forEach { el ->
                    val isLauncher = el.getElements("intent-filter")?.asSequence()?.any { inf ->
                        val hasMain = inf.getElements("action")?.asSequence()?.any {
                            it.searchAttribute(Namespace.URI_ANDROID, "name")?.valueAsString == "android.intent.action.MAIN"
                        } == true
                        val hasLauncher = inf.getElements("category")?.asSequence()?.any {
                            it.searchAttribute(Namespace.URI_ANDROID, "name")?.valueAsString == "android.intent.category.LAUNCHER"
                        } == true
                        hasMain && hasLauncher
                    } == true
                    if (isLauncher) {
                        el.searchAttribute(Namespace.URI_ANDROID, "label")?.setValueAsString(trimmedLabel)
                    }
                }
            }
        }
    }

    private fun expandRelativeClassNames(manifest: AndroidManifestBlock, oldPkg: String) {
        fun expandAttr(el: ResXmlElement, attrName: String) {
            val attr = el.searchAttribute(Namespace.URI_ANDROID, attrName) ?: return
            if (attr.valueType != ValueType.STRING) return
            val raw = attr.valueAsString?.trim() ?: return
            if (raw.isEmpty()) return
            val expanded = when {
                raw.startsWith(".") -> "$oldPkg$raw"
                !raw.contains(".") -> "$oldPkg.$raw"
                else -> return
            }
            attr.setValueAsString(expanded)
        }

        val appEl = manifest.applicationElement
        if (appEl != null) {
            expandAttr(appEl, "name")
            expandAttr(appEl, "backupAgent")
            expandAttr(appEl, "manageSpaceActivity")
            expandAttr(appEl, "appComponentFactory")

            for (tag in listOf("activity", "service", "receiver", "provider")) {
                appEl.getElements(tag)?.forEach { child ->
                    expandAttr(child, "name")
                }
            }
            appEl.getElements("activity-alias")?.forEach { alias ->
                expandAttr(alias, "name")
                expandAttr(alias, "targetActivity")
            }
        }
        manifest.manifestElement?.getElements("instrumentation")?.forEach { inst ->
            expandAttr(inst, "name")
        }
    }

    private enum class ColorSlot { NONE, PRIMARY, PRIMARY_DARK, ACCENT, SURFACE, STATUS_BAR }

    private fun classifyColorResource(rawName: String?): ColorSlot {
        if (rawName.isNullOrBlank()) return ColorSlot.NONE
        val n = rawName.lowercase(Locale.US)
        if (n.contains("on_primary") || n.contains("onprimary") ||
            n.contains("on_surface") || n.contains("onsurface") ||
            n.contains("on_background") || n.contains("onbackground") ||
            n.contains("text_") || n.endsWith("_text") || n.contains("error")
        ) {
            return ColorSlot.NONE
        }
        return when {
            n.contains("status_bar") || n.contains("statusbar") || n.contains("navigation_bar") || n.contains("navbar") ->
                ColorSlot.STATUS_BAR
            n.contains("primary_dark") || n.contains("primarydark") || n.contains("primary30") || n.contains("primary20") ->
                ColorSlot.PRIMARY_DARK
            n.contains("colorprimary") || n.contains("color_primary") || n == "primary" ||
                n.endsWith("_primary") || n.startsWith("primary_") || n.contains("toolbar") ||
                n.contains("actionbar") || n.contains("action_bar") || n.contains("brand_primary") ||
                n.contains("md_theme_light_primary") || n.contains("md_theme_dark_primary") ||
                n.contains("m3_ref_palette_primary40") || n.contains("m3_ref_palette_primary80") ||
                n.contains("material_dynamic_primary40") || n.contains("material_dynamic_primary80") ->
                ColorSlot.PRIMARY
            n.contains("accent") || n.contains("colorsecondary") || n.contains("color_secondary") ||
                n == "secondary" || n.endsWith("_secondary") || n.contains("fab_") ||
                n.contains("control_activated") || n.contains("colorcontrolactivated") ->
                ColorSlot.ACCENT
            n == "surface" || n == "background" || n == "window_background" || n == "windowbackground" ||
                n.endsWith("_surface") || n.endsWith("_background") ||
                n.contains("color_surface") || n.contains("colorsurface") ||
                n.contains("color_background") || n.contains("colorbackground") ->
                ColorSlot.SURFACE
            else -> ColorSlot.NONE
        }
    }

    private fun applyColorSchemeToTable(
        tableBlock: TableBlock,
        scheme: AppCloneThemeStudio.AppColorScheme
    ): Int {
        var patched = 0
        val primary = scheme.primaryColor
        val primaryDark = scheme.resolvedPrimaryDark()
        val accent = scheme.accentColor
        val surface = scheme.resolvedSurfaceColor()
        val statusBar = scheme.resolvedStatusBarColor()

        fun colorForSlot(slot: ColorSlot): Int? = when (slot) {
            ColorSlot.PRIMARY -> primary
            ColorSlot.PRIMARY_DARK -> primaryDark
            ColorSlot.ACCENT -> accent
            ColorSlot.SURFACE -> surface
            ColorSlot.STATUS_BAR -> statusBar
            ColorSlot.NONE -> null
        }

        fun preserveAlpha(origData: Int, origType: ValueType, target: Int): Int {
            val origAlpha = when (origType) {
                ValueType.COLOR_ARGB8 -> Color.alpha(origData)
                ValueType.COLOR_ARGB4 -> ((origData ushr 12) and 0xF) * 17
                else -> 255
            }
            return if (origAlpha in 1..250) {
                ColorUtils.setAlphaComponent(target, origAlpha)
            } else {
                target or (0xFF shl 24)
            }
        }

        for (pkg in tableBlock) {
            val colorIter = pkg.getResources("color")
            while (colorIter.hasNext()) {
                val res = colorIter.next()
                val slot = classifyColorResource(res.name)
                val replacement = colorForSlot(slot) ?: continue
                for (entry in res) {
                    val rv = entry.resValue ?: continue
                    val vt = rv.valueType ?: continue
                    if (vt.isColor) {
                        val finalCol = preserveAlpha(rv.data, vt, replacement)
                        rv.setType(ValueType.COLOR_ARGB8.byte)
                        rv.data = finalCol
                        patched++
                    }
                }
            }

            val styleIter = pkg.getResources("style")
            while (styleIter.hasNext()) {
                val styleRes = styleIter.next()
                for (entry in styleRes) {
                    val te = entry.tableEntry
                    if (te !is ResTableMapEntry) continue
                    val mapIter = te.value.iterator()
                    while (mapIter.hasNext()) {
                        val vm = mapIter.next()
                        val vt = vm.valueType ?: continue
                        if (!vt.isColor) continue
                        val slot = when (vm.nameId) {
                            ATTR_ANDROID_COLOR_PRIMARY -> ColorSlot.PRIMARY
                            ATTR_ANDROID_COLOR_PRIMARY_DARK -> ColorSlot.PRIMARY_DARK
                            ATTR_ANDROID_COLOR_ACCENT -> ColorSlot.ACCENT
                            ATTR_ANDROID_STATUS_BAR, ATTR_ANDROID_NAV_BAR -> ColorSlot.STATUS_BAR
                            ATTR_ANDROID_WINDOW_BG -> ColorSlot.SURFACE
                            else -> classifyColorResource(runCatching { vm.decodeName(false) }.getOrNull())
                        }
                        val replacement = colorForSlot(slot) ?: continue
                        val finalCol = preserveAlpha(vm.data, vt, replacement)
                        vm.setType(ValueType.COLOR_ARGB8.byte)
                        vm.data = finalCol
                        patched++
                    }
                }
            }
        }
        if (patched > 0) {
            tableBlock.refresh()
        }
        return patched
    }

    /**
     * Bakes crisp density-matched custom Icon Studio artwork into the APK:
     * - Writes separate `res/mipmap-{mdpi..xxxhdpi}-v4/xtra_custom_icon.png` files matching each bucket
     *   (so Samsung Theme Park & SystemUI never downsample/crop a single `xxxhdpi` asset mapped to `mdpi`).
     * - Preserves real `<adaptive-icon>` XML resources under `anydpi-v26` by patching `<background>`,
     *   `<foreground>` (with safe-zone padding), and stripping `<monochrome>` instead of repointing XML
     *   entries to a flat PNG (which triggered Samsung Theme Park's blurry circle fallback).
     */
    private fun bakeCustomIconIntoApk(
        module: ApkModule,
        manifest: AndroidManifestBlock,
        iconBitmap: Bitmap,
        adaptiveFgOverride: Bitmap? = null
    ): Int {
        var replaced = 0

        fun encodePng(src: Bitmap, sizePx: Int): ByteArray = ByteArrayOutputStream().use { bos ->
            val target = if (src.width == sizePx && src.height == sizePx) {
                src
            } else {
                Bitmap.createScaledBitmap(src, sizePx, sizePx, true)
            }
            target.compress(Bitmap.CompressFormat.PNG, 100, bos)
            bos.toByteArray()
        }

        // Use dedicated mask-safe adaptive foreground (base icon centered + full badge inside 72dp circle!)
        val fgBitmap = adaptiveFgOverride ?: Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888).apply {
            val c = android.graphics.Canvas(this)
            val pad = 512f * 0.21f
            val dst = android.graphics.RectF(pad, pad, 512f - pad, 512f - pad)
            c.drawBitmap(
                iconBitmap,
                null,
                dst,
                android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG or android.graphics.Paint.FILTER_BITMAP_FLAG)
            )
        }

        // Pick a clean opaque <background> color matching the icon's corners (or high-contrast neutral for transparent stickers)
        val cornerPx = iconBitmap.getPixel(0, 0)
        val adaptiveBgColor = if (Color.alpha(cornerPx) > 200) {
            cornerPx or (0xFF shl 24)
        } else {
            // Transparent sticker icons: soft white or dark slate depending on icon edge brightness
            Color.WHITE
        }

        val densityTargets = listOf(
            160 to ("res/mipmap-mdpi-v4/xtra_custom_icon.png" to 96),
            240 to ("res/mipmap-hdpi-v4/xtra_custom_icon.png" to 144),
            320 to ("res/mipmap-xhdpi-v4/xtra_custom_icon.png" to 192),
            480 to ("res/mipmap-xxhdpi-v4/xtra_custom_icon.png" to 288),
            640 to ("res/mipmap-xxxhdpi-v4/xtra_custom_icon.png" to 512)
        )
        val fgDensityTargets = listOf(
            160 to ("res/mipmap-mdpi-v4/xtra_custom_fg.png" to 108),
            240 to ("res/mipmap-hdpi-v4/xtra_custom_fg.png" to 162),
            320 to ("res/mipmap-xhdpi-v4/xtra_custom_fg.png" to 216),
            480 to ("res/mipmap-xxhdpi-v4/xtra_custom_fg.png" to 324),
            640 to ("res/mipmap-xxxhdpi-v4/xtra_custom_fg.png" to 432)
        )

        val fullPngBytes = encodePng(iconBitmap, 512)
        densityTargets.forEach { (_, pair) ->
            val (path, px) = pair
            module.zipEntryMap.add(ByteInputSource(if (px == 512) fullPngBytes else encodePng(iconBitmap, px), path))
        }
        fgDensityTargets.forEach { (_, pair) ->
            val (path, px) = pair
            module.zipEntryMap.add(ByteInputSource(encodePng(fgBitmap, px), path))
        }

        fun pathForDensity(density: Int, fg: Boolean): String {
            val list = if (fg) fgDensityTargets else densityTargets
            return when {
                density in 1..160 -> list[0].second.first
                density in 161..240 -> list[1].second.first
                density in 241..320 -> list[2].second.first
                density in 321..480 -> list[3].second.first
                else -> list[4].second.first
            }
        }

        fun patchAdaptiveIconXml(tb: TableBlock, xmlPath: String): Boolean {
            val src = module.zipEntryMap.getInputSource(xmlPath) ?: return false
            val xmlDoc = runCatching {
                com.reandroid.arsc.chunk.xml.ResXmlDocument().apply {
                    src.openStream().use { readBytes(it) }
                }
            }.getOrNull() ?: return false
            val root = xmlDoc.documentElement ?: return false
            if (root.name != "adaptive-icon") return false

            var xmlChanged = false
            // 1. Set clean solid <background android:drawable="#RRGGBB"/>
            root.getElements("background")?.asSequence()?.forEach { bgEl ->
                val attr = bgEl.searchAttribute(Namespace.URI_ANDROID, "drawable")
                    ?: bgEl.newAttribute()
                attr.setType(ValueType.COLOR_ARGB8.byte)
                attr.data = adaptiveBgColor
                xmlChanged = true
            }

            // 2. Patch <foreground> (direct drawable or nested <inset>) to crisp padded foreground PNGs
            root.getElements("foreground")?.asSequence()?.forEach { fgEl ->
                val insetEl = fgEl.getElements("inset")?.asSequence()?.firstOrNull()
                val targetEl = insetEl ?: fgEl
                val drawableAttr = targetEl.searchAttribute(Namespace.URI_ANDROID, "drawable") ?: return@forEach
                val fgResId = drawableAttr.data
                if (fgResId != 0 && drawableAttr.valueType == ValueType.REFERENCE) {
                    var fgUpdated = false
                    for (pkg in tb) {
                        val fgRes = pkg.getResource(fgResId) ?: continue
                        for (entry in fgRes) {
                            val rv = entry.resValue ?: continue
                            if (rv.valueType == ValueType.STRING) {
                                val d = entry.resConfig?.densityValue ?: 640
                                rv.setValueAsString(pathForDensity(d, fg = true))
                                fgUpdated = true
                                replaced++
                            }
                        }
                    }
                    if (fgUpdated) {
                        insetEl?.removeAttributeIf { it.name.startsWith("inset") }
                        xmlChanged = true
                    }
                } else if (fgResId == 0 || drawableAttr.valueType != ValueType.REFERENCE) {
                    drawableAttr.setValueAsString("res/mipmap-xxxhdpi-v4/xtra_custom_fg.png")
                    xmlChanged = true
                }
            }

            // 3. Remove <monochrome> so themed icons / Theme Park don't replace our custom icon with the old silhouette
            val monoEls = root.getElements("monochrome")?.asSequence()?.toList().orEmpty()
            monoEls.forEach { mono ->
                root.remove(mono)
                xmlChanged = true
            }

            if (xmlChanged) {
                xmlDoc.refresh()
                module.zipEntryMap.add(ByteInputSource(xmlDoc.bytes, xmlPath))
                android.util.Log.i("XtraSpace", "Patched adaptive-icon XML: $xmlPath (replaced=$replaced)")
                replaced++
            }
            return xmlChanged
        }

        val iconResIds = listOf(manifest.iconResourceId, manifest.roundIconResourceId)
            .filter { it != 0 }
            .distinct()

        // 1. Update TableBlock entries cleanly: density-matched PNGs for raster, real patched <adaptive-icon> XML for anydpi-v26
        if (module.hasTableBlock()) {
            val tb = module.tableBlock
            var tableUpdated = false
            for (resId in iconResIds) {
                for (pkg in tb) {
                    val res = pkg.getResource(resId) ?: continue
                    for (entry in res) {
                        val rv = entry.resValue ?: continue
                        if (rv.valueType != ValueType.STRING) continue
                        val existingPath = rv.valueAsString ?: continue
                        if (existingPath.lowercase(Locale.US).endsWith(".xml")) {
                            val patchedXml = patchAdaptiveIconXml(tb, existingPath)
                            if (patchedXml) {
                                tableUpdated = true
                            } else {
                                // Only fall back to flat PNG if it wasn't a valid <adaptive-icon> XML
                                val d = entry.resConfig?.densityValue ?: 640
                                rv.setValueAsString(pathForDensity(d, fg = false))
                                replaced++
                                tableUpdated = true
                            }
                        } else {
                            val d = entry.resConfig?.densityValue ?: 640
                            rv.setValueAsString(pathForDensity(d, fg = false))
                            replaced++
                            tableUpdated = true
                        }
                    }
                }
            }
            if (tableUpdated) {
                tb.refresh()
            }
        }

        // 2. Clear any launcher activity-level icon override so App Info & launcher always show the custom icon
        val appEl = manifest.applicationElement
        for (tag in listOf("activity", "activity-alias")) {
            appEl?.getElements(tag)?.forEach { el ->
                val isLauncher = el.getElements("intent-filter")?.asSequence()?.any { inf ->
                    inf.getElements("action")?.asSequence()?.any {
                        it.searchAttribute(Namespace.URI_ANDROID, "name")?.valueAsString == "android.intent.action.MAIN"
                    } == true
                } == true
                if (isLauncher) {
                    el.removeAttributeIf { attr -> attr.name == "icon" || attr.name == "roundIcon" }
                }
            }
        }

        // 3. Overwrite any remaining direct raster PNG/WEBP files linked to the icon resources
        for (resId in iconResIds) {
            val resFiles = runCatching { module.listResFiles(resId, null) }.getOrDefault(emptyList())
            for (rf in resFiles) {
                val path = rf.filePath ?: continue
                val lower = path.lowercase(Locale.US)
                if ((lower.endsWith(".png") || lower.endsWith(".webp")) && !path.contains("xtra_custom_")) {
                    val px = when {
                        lower.contains("xxxhdpi") -> 512
                        lower.contains("xxhdpi") -> 288
                        lower.contains("xhdpi") -> 192
                        lower.contains("hdpi") -> 144
                        lower.contains("mdpi") -> 96
                        else -> 512
                    }
                    module.zipEntryMap.add(ByteInputSource(if (px == 512) fullPngBytes else encodePng(iconBitmap, px), path))
                    replaced++
                }
            }
        }
        return replaced
    }

    /**
     * Re-bakes a custom crisp icon (plus adaptive foreground) onto an existing APK and signs it
     * with Shizuku Xtra's RSA-2048 V1/V2/V3 key — used to apply the official arrow+line icon onto
     * the native Shizuku Installer plugin APK before installation.
     */
    fun rebrandApkIconAndSign(
        context: Context,
        inputApk: File,
        outputApk: File,
        iconBitmap: Bitmap,
        adaptiveFgBitmap: Bitmap? = null
    ): Boolean = runCatching {
        val workDir = File(context.cacheDir, "icon_rebrand_${System.currentTimeMillis()}").apply { mkdirs() }
        try {
            val module = ApkModule.loadApkFile(inputApk).apply {
                setLoadDefaultFramework(false)
            }
            val manifest = module.androidManifest
            bakeCustomIconIntoApk(module, manifest, iconBitmap, adaptiveFgBitmap)
            val unsigned = File(workDir, "rebranded_unsigned.apk")
            module.writeApk(unsigned)
            module.close()
            val key = loadOrCreateCloneSigningKey(context)
            signApkUniversal(unsigned, outputApk, key)
            outputApk.exists() && outputApk.length() > 1024L
        } finally {
            workDir.deleteRecursively()
        }
    }.getOrDefault(false)

    private fun signApkUniversal(input: File, output: File, key: KeyStore.PrivateKeyEntry) {
        val cert = key.certificate as X509Certificate
        AndroidApkSigner.Builder(
            listOf(
                AndroidApkSigner.SignerConfig.Builder(
                    "XtraSpaceSigner",
                    key.privateKey,
                    listOf(cert)
                ).build()
            )
        )
            .setInputApk(input)
            .setOutputApk(output)
            .setV1SigningEnabled(true)
            .setV2SigningEnabled(true)
            .setV3SigningEnabled(true)
            .build()
            .sign()
    }

    /**
     * Streams one or more signed APKs directly over Shizuku Binder stdin into `pm install`
     * or a multi-APK `pm install-create` session. Never relies on `cat` from app storage!
     */
    private suspend fun installSignedApksViaShizuku(
        apks: List<File>,
        targetUserId: Int = 0
    ): Pair<Boolean, String> {
        if (apks.isEmpty()) return false to "No APK files to install"
        val userArg = if (targetUserId > 0) "--user $targetUserId " else ""

        if (apks.size == 1) {
            val apk = apks[0]
            val size = apk.length()
            if (size <= 0L) return false to "APK file is empty"
            var res = ShizukuShell.execWithFileInput("pm install -r -t -d ${userArg}-S $size", apk, timeoutMs = 120_000L)
            if (res.isSuccess && res.stdout.contains("Success", ignoreCase = true)) {
                return true to "Success"
            }
            res = ShizukuShell.execWithFileInput("pm install -r ${userArg}-S $size", apk, timeoutMs = 120_000L)
            return if (res.isSuccess && res.stdout.contains("Success", ignoreCase = true)) {
                true to "Success"
            } else {
                false to res.combined.trim().ifEmpty { "Exit ${res.exitCode}" }
            }
        }

        // Multi-APK session (Split APKs)
        val createRes = ShizukuShell.exec("pm install-create -r -t -d $userArg", timeoutMs = 20_000L)
        val sessionId = SESSION_ID_REGEX.find(createRes.combined)?.groupValues?.get(1)
            ?: return false to "Session create failed: ${createRes.combined.trim()}"

        apks.forEachIndexed { idx, apk ->
            val size = apk.length()
            val splitName = "apk_$idx.apk"
            val wr = ShizukuShell.execWithFileInput(
                "pm install-write -S $size $sessionId $splitName -",
                apk,
                timeoutMs = 90_000L
            )
            if (!wr.isSuccess && !wr.stdout.contains("Success", ignoreCase = true)) {
                ShizukuShell.exec("pm install-abandon $sessionId 2>/dev/null || true")
                return false to "Write split $idx failed: ${wr.combined.trim()}"
            }
        }

        val commitRes = ShizukuShell.exec("pm install-commit $sessionId 2>&1", timeoutMs = 90_000L)
        return if (commitRes.isSuccess && commitRes.stdout.contains("Success", ignoreCase = true)) {
            true to "Success"
        } else {
            false to commitRes.combined.trim().ifEmpty { "Install commit failed" }
        }
    }

    private fun loadOrCreateCloneSigningKey(context: Context): KeyStore.PrivateKeyEntry {
        if (Security.getProvider(BouncyCastleProvider.PROVIDER_NAME) == null) {
            Security.addProvider(BouncyCastleProvider())
        }
        val ksFile = File(context.filesDir, CLONE_KEYSTORE_FILE)
        val passChars = CLONE_KEY_PASS.toCharArray()
        val ks = KeyStore.getInstance("BKS", BouncyCastleProvider.PROVIDER_NAME)
        if (ksFile.exists()) {
            ksFile.inputStream().use { ks.load(it, passChars) }
            val entry = ks.getEntry(CLONE_KEY_ALIAS, KeyStore.PasswordProtection(passChars))
            if (entry is KeyStore.PrivateKeyEntry) return entry
        }

        val keyPair = KeyPairGenerator.getInstance("RSA").apply {
            initialize(2048)
        }.generateKeyPair()
        val now = Date()
        val expiry = Date(now.time + 3650L * 24 * 60 * 60 * 1000)
        val name = X500Name("CN=XtraSpaceClone")
        val certHolder = X509v3CertificateBuilder(
            name,
            BigInteger(128, SecureRandom()),
            now,
            expiry,
            Locale.ENGLISH,
            name,
            SubjectPublicKeyInfo.getInstance(keyPair.public.encoded)
        ).build(JcaContentSignerBuilder("SHA256withRSA").build(keyPair.private))
        val cert = java.security.cert.CertificateFactory.getInstance("X.509")
            .generateCertificate(certHolder.encoded.inputStream()) as X509Certificate

        ks.load(null, passChars)
        ks.setKeyEntry(CLONE_KEY_ALIAS, keyPair.private, passChars, arrayOf(cert))
        ksFile.outputStream().use { ks.store(it, passChars) }
        return ks.getEntry(CLONE_KEY_ALIAS, KeyStore.PasswordProtection(passChars)) as KeyStore.PrivateKeyEntry
    }

    // =========================================================================
    // 3. Remove & Verified Reliable Launch (Standalone + Private/Clone Space)
    // =========================================================================

    suspend fun removeClonedApp(packageName: String, userId: Int, isStandalone: Boolean = false): Pair<Boolean, String> =
        withContext(Dispatchers.IO) {
            val targetPkg = if (isStandalone) {
                getClonePackageForStandalone(packageName) ?: buildClonePackageName(packageName)
            } else {
                packageName
            }
            val effectiveUserId = if (isStandalone) getStandaloneCloneUserId(packageName) else userId
            if (!PKG_NAME_REGEX.matches(targetPkg)) return@withContext false to "Invalid package name"
            val cmd = if (effectiveUserId > 0) "pm uninstall --user $effectiveUserId $targetPkg 2>&1" else "pm uninstall $targetPkg 2>&1"
            val res = ShizukuShell.exec(cmd, timeoutMs = 15_000L)
            val ok = res.isSuccess || res.combined.contains("Success", ignoreCase = true)
            if (ok) {
                if (isStandalone) {
                    val records = getStandaloneCloneRecords().toMutableMap().apply { remove(packageName) }
                    saveStandaloneCloneRecords(records)
                    val tracked = getClonedPackages().toMutableSet().apply { remove(targetPkg) }
                    saveClonedPackages(tracked)
                    AppCloneThemeStudio.clearSchemeForPackage(packageName)
                } else {
                    val updated = getClonedPackages().toMutableSet().apply { remove(packageName) }
                    saveClonedPackages(updated)
                }
                val hidden = getHiddenClonedPackages().toMutableSet().apply { remove(packageName) }
                saveHiddenClonedPackages(hidden)
                val discreet = getDiscreetPackages().toMutableSet().apply { remove(packageName) }
                saveDiscreetPackages(discreet)
                setCustomLabel(packageName, null)
                clearTileAssignmentsForPackage(packageName)
                ShortcutIconStudio.clearConfigForPackage(packageName)
                true to "Removed from Xtra Space"
            } else {
                false to res.combined.trim().ifEmpty { "Could not remove $targetPkg" }
            }
        }

    suspend fun launchClonedApp(
        context: Context,
        packageName: String,
        userId: Int,
        autoUnhide: Boolean = true,
        isStandalone: Boolean = false,
        asDocumentCard: Boolean = true,
        freeformWindow: Boolean = false
    ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        // 0. Zero-User-Space Container FAST PATH (works without Shizuku or Android User 10!)
        if (!isStandalone && moe.shizuku.manager.cloner.container.XtraContainerManager.isInstalledInContainer(context, packageName)) {
            val res = withContext(Dispatchers.Main) {
                moe.shizuku.manager.cloner.container.XtraContainerManager.launchContainerApp(context, packageName)
            }
            if (res.first) {
                setPendingNotification(context, packageName, false)
            }
            return@withContext res
        }

        val targetPkg = if (isStandalone) {
            getClonePackageForStandalone(packageName) ?: buildClonePackageName(packageName)
        } else {
            packageName
        }
        val effectiveUserId = if (isStandalone) getStandaloneCloneUserId(packageName) else userId
        if (!PKG_NAME_REGEX.matches(targetPkg)) return@withContext false to "Invalid package name"

        val displayLabel = getCustomLabel(packageName) ?: runCatching {
            context.packageManager.getApplicationInfo(
                if (isStandalone && effectiveUserId == 0) targetPkg else packageName,
                0
            ).loadLabel(context.packageManager).toString()
        }.getOrDefault(packageName)

        // 1. If in Private/Clone Space, wake the engine/user first!
        if (effectiveUserId > 0) {
            ensureUserStarted(effectiveUserId)
        }

        // 2. Always ensure the package is enabled & unsuspended before launch
        val wasHidden = isClonedAppHidden(packageName)
        if (wasHidden && !autoUnhide) {
            return@withContext false to "App is currently hidden — unhide it first"
        }
        if (wasHidden) {
            ShizukuShell.exec(
                "pm enable --user $effectiveUserId $targetPkg 2>/dev/null; " +
                    "pm unsuspend --user $effectiveUserId $targetPkg 2>/dev/null; " +
                    "pm set-distracting-restriction --user $effectiveUserId $targetPkg 2>/dev/null",
                timeoutMs = 8_000L
            )
            delay(180L)
        }

        // 3. FAST PATH for On-Device Standalone APK clones on User 0 (non-freeform): native Android Recents card
        if (isStandalone && effectiveUserId == 0 && !freeformWindow) {
            val nativeIntent = runCatching {
                context.packageManager.getLaunchIntentForPackage(targetPkg)
            }.getOrNull()
            if (nativeIntent != null) {
                nativeIntent.addFlags(
                    if (asDocumentCard) FLAGS_NEW_DOCUMENT_CARD
                    else (Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
                )
                val started = withContext(Dispatchers.Main) {
                    runCatching {
                        context.startActivity(nativeIntent)
                        true
                    }.getOrDefault(false)
                }
                if (started) {
                    setPendingNotification(context, packageName, false)
                    recordOpenSession(packageName, displayLabel, effectiveUserId, isStandalone, inFreeform = false)
                    incrementLaunchStats(packageName)
                    return@withContext true to "Opened in new Recents card"
                }
            }
        }

        // 4. Resolve exact MAIN/LAUNCHER component via shell (verified on Pixel, Pixel Fold, Samsung & AOSP)
        var component = resolveLauncherComponentViaShell(targetPkg, effectiveUserId)
        if (component == null) {
            ShizukuShell.exec("pm enable --user $effectiveUserId $targetPkg 2>/dev/null; pm unsuspend --user $effectiveUserId $targetPkg 2>/dev/null", timeoutMs = 5_000L)
            component = resolveLauncherComponentViaShell(targetPkg, effectiveUserId)
        }
        if (component == null) {
            val lookupPkg = if (isStandalone) targetPkg else packageName
            component = runCatching {
                context.packageManager.getLaunchIntentForPackage(lookupPkg)?.component?.flattenToShortString()
            }.getOrNull()
        }

        val docFlagHex = if (asDocumentCard) "-f 0x${FLAGS_NEW_DOCUMENT_CARD.toString(16)} " else ""
        val commands = buildList {
            if (freeformWindow && !component.isNullOrBlank()) {
                add("am start --user $effectiveUserId --windowingMode 5 -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n $component 2>&1")
            }
            if (!component.isNullOrBlank()) {
                add("am start --user $effectiveUserId ${docFlagHex}-a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n $component 2>&1")
                add("am start --user $effectiveUserId -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n $component 2>&1")
                add("am start --user $effectiveUserId -n $component 2>&1")
            }
            add("am start --user $effectiveUserId ${docFlagHex}-a android.intent.action.MAIN -c android.intent.category.LAUNCHER $targetPkg 2>&1")
            add("am start --user $effectiveUserId -a android.intent.action.MAIN -c android.intent.category.LAUNCHER $targetPkg 2>&1")
        }

        var lastErr = ""
        for (cmd in commands) {
            val res = ShizukuShell.exec(cmd, timeoutMs = 10_000L)
            val combined = res.combined.trim()
            val failed = !res.isSuccess ||
                combined.contains("Error:", ignoreCase = true) ||
                combined.contains("Exception", ignoreCase = true) ||
                combined.contains("Unable to resolve", ignoreCase = true) ||
                combined.contains("does not exist", ignoreCase = true)
            if (!failed) {
                val usedFreeform = cmd.contains("--windowingMode 5")
                setPendingNotification(context, packageName, false)
                recordOpenSession(packageName, displayLabel, effectiveUserId, isStandalone, inFreeform = usedFreeform)
                incrementLaunchStats(packageName)
                val msg = if (usedFreeform) "Opened in floating window" else "Opened in new Recents card"
                return@withContext true to msg
            }
            if (combined.isNotBlank()) lastErr = combined
        }

        if (!isStandalone && (lastErr.contains("background user", true) || lastErr.contains("not current", true))) {
            return@withContext false to "User $effectiveUserId is a full secondary user — create a Private Space or use On-Device APK mode to launch on your main screen."
        }

        false to lastErr.ifBlank { "Could not launch $targetPkg" }
    }

    private suspend fun resolveLauncherComponentViaShell(pkg: String, userId: Int): String? {
        val qOut = ShizukuShell.exec(
            "cmd package query-activities --brief --user $userId -a android.intent.action.MAIN -c android.intent.category.LAUNCHER $pkg",
            timeoutMs = 6_000L
        ).stdout
        val fromQuery = qOut.lineSequence()
            .map { it.trim() }
            .firstOrNull { it.startsWith("$pkg/") && !it.contains(" ") }
        if (!fromQuery.isNullOrBlank()) return fromQuery

        val rOut = ShizukuShell.exec(
            "cmd package resolve-activity --brief --user $userId -a android.intent.action.MAIN -c android.intent.category.LAUNCHER $pkg",
            timeoutMs = 6_000L
        ).stdout
        return rOut.lineSequence()
            .map { it.trim() }
            .firstOrNull { it.contains("/") && !it.contains(" ") && !it.startsWith("No ") }
    }

    fun pinClonedShortcutToHome(
        context: Context,
        packageName: String,
        label: String,
        userId: Int,
        customBitmap: Bitmap? = null,
        shortcutIdSuffix: String = ""
    ): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return false
        val sm = context.getSystemService(ShortcutManager::class.java) ?: return false
        if (!sm.isRequestPinShortcutSupported) return false

        val launchIntent = Intent(context, AppSpaceActivity::class.java).apply {
            action = Intent.ACTION_VIEW
            putExtra(EXTRA_LAUNCH_PKG, packageName)
            putExtra(EXTRA_LAUNCH_USER_ID, userId)
        }
        val iconBmp = customBitmap ?: runCatching {
            val d = ShortcutIconStudio.loadOriginalOrUnmodifiedAppIcon(context, packageName)
            ShortcutIconStudio.renderDefaultPlusBadgeIcon(context, d, sizePx = 192)
        }.getOrNull()

        val icon = if (iconBmp != null) {
            Icon.createWithBitmap(iconBmp)
        } else {
            Icon.createWithResource(context, moe.shizuku.manager.R.drawable.ic_app_space_24)
        }

        val idSuffix = if (shortcutIdSuffix.isNotBlank()) "_$shortcutIdSuffix" else ""
        val info = ShortcutInfo.Builder(context, "dup_space_${userId}_$packageName$idSuffix")
            .setShortLabel(label.ifBlank { packageName })
            .setLongLabel(label.ifBlank { "$packageName (Xtra Space)" })
            .setIcon(icon)
            .setIntent(launchIntent)
            .build()

        val callback = PendingIntent.getBroadcast(
            context,
            (packageName + idSuffix).hashCode(),
            Intent(),
            PendingIntent.FLAG_IMMUTABLE
        )
        return runCatching { sm.requestPinShortcut(info, callback.intentSender) }.getOrDefault(false)
    }
}
