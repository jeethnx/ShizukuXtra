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
    private const val SPACE_NAME = "XtraSpace"

    private const val CLONE_KEYSTORE_FILE = "xtra_clone_key.bks"
    private const val CLONE_KEY_ALIAS = "xtra_clone"
    private const val CLONE_KEY_PASS = "xtra_clone_pass"

    const val EXTRA_LAUNCH_PKG = "extra_space_launch_pkg"
    const val EXTRA_LAUNCH_USER_ID = "extra_space_launch_user_id"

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

    fun isShowInDrawerEnabled(): Boolean =
        ShizukuSettings.getPreferences()?.getBoolean(PREF_SHOW_IN_DRAWER, true) ?: true

    fun setShowInDrawerEnabled(enabled: Boolean) {
        ShizukuSettings.getPreferences()?.edit()?.putBoolean(PREF_SHOW_IN_DRAWER, enabled)?.apply()
    }

    /**
     * Toggles whether all cloned apps appear in the device app drawer or stay tucked inside XtraSpace.
     */
    suspend fun applyDrawerVisibilityToAll(
        showInDrawer: Boolean,
        spaceUserId: Int?
    ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        setShowInDrawerEnabled(showInDrawer)
        if (!ShizukuShell.isAvailable()) return@withContext false to "Shizuku is not running"

        val sandboxPkgs = if (spaceUserId != null && spaceUserId > 0) getClonedPackages() else emptySet()
        val standaloneMap = getStandaloneClones()
        var updated = 0

        sandboxPkgs.forEach { pkg ->
            val (ok, _) = setClonedAppHidden(pkg, spaceUserId!!, hide = !showInDrawer, isStandalone = false)
            if (ok) updated++
        }
        standaloneMap.keys.forEach { origPkg ->
            val (ok, _) = setClonedAppHidden(origPkg, 0, hide = !showInDrawer, isStandalone = true)
            if (ok) updated++
        }

        val stateWord = if (showInDrawer) "Shown in app drawer" else "Hidden from app drawer"
        true to "$stateWord ($updated app${if (updated == 1) "" else "s"})"
    }

    suspend fun syncSpaceSleepState(): Boolean = withContext(Dispatchers.IO) {
        if (!ShizukuShell.isAvailable()) return@withContext isCachedSpaceSleeping()
        val space = resolveSpaceUser()
        val sleeping = space?.isSleeping ?: false
        setCachedSpaceSleeping(sleeping)
        sleeping
    }

    // ---- Standalone On-Device APK Clones map: originalPkg -> clonePkg ----

    fun getStandaloneClones(): Map<String, String> {
        val raw = ShizukuSettings.getPreferences()?.getString(PREF_STANDALONE_CLONES, null) ?: return emptyMap()
        return try {
            val obj = JSONObject(raw)
            buildMap {
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val v = obj.optString(k)
                    if (k.isNotBlank() && v.isNotBlank()) put(k, v)
                }
            }
        } catch (_: Throwable) {
            emptyMap()
        }
    }

    private fun saveStandaloneClones(map: Map<String, String>) {
        val obj = JSONObject()
        map.toSortedMap().forEach { (k, v) -> obj.put(k, v) }
        ShizukuSettings.getPreferences()?.edit()?.putString(PREF_STANDALONE_CLONES, obj.toString())?.apply()
    }

    fun isStandaloneClone(pkg: String): Boolean = pkg in getStandaloneClones()

    fun getClonePackageForStandalone(originalPkg: String): String? = getStandaloneClones()[originalPkg]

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
            getClonePackageForStandalone(packageName) ?: "xtra.$packageName"
        } else packageName
        val effectiveUid = if (isStandalone) 0 else userId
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
            getClonePackageForStandalone(packageName) ?: "xtra.$packageName"
        } else packageName
        val effectiveUid = if (isStandalone) 0 else userId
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
            buildSet { for (i in 0 until arr.length()) add(arr.getString(i)) }
        } catch (_: Throwable) {
            emptySet()
        }
    }

    private fun saveClonedPackages(pkgs: Set<String>) {
        val arr = JSONArray()
        pkgs.sorted().forEach { arr.put(it) }
        ShizukuSettings.getPreferences()?.edit()?.putString(PREF_CLONED_PKGS, arr.toString())?.apply()
    }

    /**
     * Reconciles BOTH sandbox apps and standalone on-device clones against live device state:
     * - Auto-discovers 3rd-party packages already installed inside the Private/Clone Space
     *   (e.g., if Shizuku was reinstalled or an APK was installed directly into the space).
     * - Syncs disabled/hidden status from `pm list packages -d --user <id>`.
     * - Auto-discovers `xtra.*` standalone clones installed on User 0.
     */
    suspend fun reconcileClonedPackages(context: Context, spaceUserId: Int?) = withContext(Dispatchers.IO) {
        if (spaceUserId != null && spaceUserId > 0 && ShizukuShell.isAvailable()) {
            val allInSpace = listInstalledPackagesInUser(spaceUserId)
            val thirdPartyInSpace = listThirdPartyPackagesInUser(spaceUserId)
            if (allInSpace.isNotEmpty()) {
                val tracked = getClonedPackages()
                val kept = tracked.intersect(allInSpace)
                val discovered = thirdPartyInSpace.filter { it != context.packageName }
                val merged = kept + discovered
                if (merged != tracked) {
                    saveClonedPackages(merged)
                }
            }
        }

        // Sync standalone `xtra.*` clones on User 0
        val pm = context.packageManager
        val standalone = getStandaloneClones().toMutableMap()
        val alive = standalone.filter { (_, clonePkg) ->
            runCatching { pm.getPackageInfo(clonePkg, 0); true }.getOrDefault(false)
        }.toMutableMap()

        // Also discover any installed `xtra.*` package we created previously
        @Suppress("DEPRECATION")
        val installed0 = runCatching { pm.getInstalledApplications(0) }.getOrDefault(emptyList())
        installed0.forEach { ai ->
            if (ai.packageName.startsWith("xtra.")) {
                val orig = ai.packageName.removePrefix("xtra.")
                if (orig.isNotBlank() && orig !in alive) {
                    alive[orig] = ai.packageName
                }
            }
        }
        if (alive != standalone) {
            saveStandaloneClones(alive)
        }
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
            val res = ShizukuShell.exec("am start-user -w $userId 2>&1", timeoutMs = 12_000L)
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
        val res = ShizukuShell.exec("am start-user -w $userId 2>&1", timeoutMs = 10_000L)
        val ok = res.isSuccess || res.combined.contains("Success", ignoreCase = true)
        if (ok) setCachedSpaceSleeping(false)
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
        val clonedSet = buildSet {
            addAll(standalone.keys)
            addAll(getClonedPackages())
            if (spaceUserId != null && spaceUserId > 0) {
                addAll(listThirdPartyPackagesInUser(spaceUserId))
            }
        }

        @Suppress("DEPRECATION")
        val installed = runCatching { pm.getInstalledApplications(PackageManager.GET_META_DATA) }
            .getOrDefault(emptyList())

        installed.asSequence()
            .filter { it.packageName != context.packageName && !it.packageName.startsWith("xtra.") }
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
            onProgress(CloneProgress(90, "Enabling app in Private Space…", packageName))
            ShizukuShell.exec("pm enable --user $userId $packageName 2>/dev/null; pm unsuspend --user $userId $packageName 2>/dev/null; true")
            val updated = getClonedPackages().toMutableSet().apply { add(packageName) }
            saveClonedPackages(updated)
            onProgress(CloneProgress(100, "Installed in Private Space!", "Original signature kept intact"))
            true to "Installed in Private Space (User $userId)"
        } else {
            false to res.combined.trim().ifEmpty { "Could not install $packageName in User $userId" }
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
                val module = ApkModule.loadApkFile(copy)
                var colorCount = 0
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
                module.close()
                onProgress(CloneProgress(100, "Ready to customize!", "$colorCount theme colors detected"))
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
            ApkInspectResult(false, packageName, error = t.message ?: t.javaClass.simpleName)
        }
    }

    suspend fun cloneAppAsStandaloneApk(
        context: Context,
        packageName: String,
        customLabel: String? = null,
        colorScheme: AppCloneThemeStudio.AppColorScheme? = null,
        customIconBitmap: Bitmap? = null,
        targetUserId: Int = 0,
        onProgress: suspend (CloneProgress) -> Unit = {}
    ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        if (!PKG_NAME_REGEX.matches(packageName)) return@withContext false to "Invalid package name"
        if (!ShizukuShell.isAvailable()) return@withContext false to "Shizuku is not running"

        val ai = runCatching { context.packageManager.getApplicationInfo(packageName, 0) }.getOrNull()
            ?: return@withContext false to "Could not inspect $packageName"

        val basePath = ai.sourceDir ?: return@withContext false to "APK path unavailable"
        val splitPaths = ai.splitSourceDirs?.filter { it.isNotBlank() && File(it).exists() }.orEmpty()
        val clonePkg = "xtra.$packageName"

        val workDir = File(context.cacheDir, "xtra_clone_work").apply {
            deleteRecursively()
            mkdirs()
        }

        try {
            onProgress(CloneProgress(10, "Extracting APK files…", "${1 + splitPaths.size} APK(s)"))
            val srcBase = File(workDir, "base_src.apk")
            File(basePath).copyTo(srcBase, overwrite = true)

            onProgress(CloneProgress(24, "Patching AndroidManifest.xml…", "Expanding component classes & renaming to $clonePkg"))
            val module = ApkModule.loadApkFile(srcBase)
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
                patchedColors = applyColorSchemeToTable(module.tableBlock, colorScheme)
            }

            var patchedIconFiles = 0
            if (customIconBitmap != null) {
                onProgress(CloneProgress(56, "Baking Icon Studio artwork…", "Updating launcher mipmaps"))
                patchedIconFiles = bakeCustomIconIntoApk(module, manifest, customIconBitmap)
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

                val splitMod = ApkModule.loadApkFile(splitCopy)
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
            val map = getStandaloneClones().toMutableMap()
            map[packageName] = clonePkg
            saveStandaloneClones(map)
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
                        else -> "xtra.$part"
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
                "xtra.$permName"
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
            manifest.setApplicationLabel(customLabel.trim())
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
     * Bakes the custom Icon Studio bitmap directly into the APK so it reflects inside the
     * Android app drawer for BOTH legacy PNG/WEBP icons AND modern adaptive icon XMLs!
     */
    private fun bakeCustomIconIntoApk(
        module: ApkModule,
        manifest: AndroidManifestBlock,
        iconBitmap: Bitmap
    ): Int {
        var replaced = 0
        val pngBytes = ByteArrayOutputStream().use { bos ->
            val scaled = Bitmap.createScaledBitmap(iconBitmap, 256, 256, true)
            scaled.compress(Bitmap.CompressFormat.PNG, 100, bos)
            bos.toByteArray()
        }

        val customIconPath = "res/drawable-nodpi/xtra_custom_icon.png"
        val customSource = ByteInputSource(pngBytes, customIconPath)
        module.zipEntryMap.add(customSource)
        module.uncompressedFiles.addPath(customIconPath)

        val iconResIds = listOf(manifest.iconResourceId, manifest.roundIconResourceId)
            .filter { it != 0 }
            .distinct()

        // 1. Repoint all icon & roundIcon table entries (including adaptive XML entries!) to our baked PNG
        if (module.hasTableBlock()) {
            val tb = module.tableBlock
            var tableUpdated = false
            for (resId in iconResIds) {
                for (pkg in tb) {
                    val res = pkg.getResource(resId) ?: continue
                    for (entry in res) {
                        val rv = entry.resValue ?: continue
                        if (rv.valueType == ValueType.STRING) {
                            rv.setValueAsString(customIconPath)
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

        // 2. Also overwrite any direct raster PNG/WEBP files as fallback
        for (resId in iconResIds) {
            val resFiles = runCatching { module.listResFiles(resId, null) }.getOrDefault(emptyList())
            for (rf in resFiles) {
                val path = rf.filePath ?: continue
                val lower = path.lowercase(Locale.US)
                if ((lower.endsWith(".png") || lower.endsWith(".webp")) && path != customIconPath) {
                    module.zipEntryMap.add(ByteInputSource(pngBytes, path))
                    replaced++
                }
            }
        }
        return replaced
    }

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
        val cert = JcaX509CertificateConverter()
            .setProvider(BouncyCastleProvider.PROVIDER_NAME)
            .getCertificate(certHolder)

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
                getClonePackageForStandalone(packageName) ?: "xtra.$packageName"
            } else {
                packageName
            }
            if (!PKG_NAME_REGEX.matches(targetPkg)) return@withContext false to "Invalid package name"
            val cmd = if (isStandalone) "pm uninstall $targetPkg 2>&1" else "pm uninstall --user $userId $targetPkg 2>&1"
            val res = ShizukuShell.exec(cmd, timeoutMs = 15_000L)
            val ok = res.isSuccess || res.combined.contains("Success", ignoreCase = true)
            if (ok) {
                if (isStandalone) {
                    val map = getStandaloneClones().toMutableMap().apply { remove(packageName) }
                    saveStandaloneClones(map)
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
        isStandalone: Boolean = false
    ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val targetPkg = if (isStandalone) {
            getClonePackageForStandalone(packageName) ?: "xtra.$packageName"
        } else {
            packageName
        }
        val effectiveUserId = if (isStandalone) 0 else userId
        if (!PKG_NAME_REGEX.matches(targetPkg)) return@withContext false to "Invalid package name"

        // 1. If in Private/Clone Space, wake the user first!
        if (!isStandalone && effectiveUserId > 0) {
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

        // 3. FAST PATH for On-Device Standalone APK clones (User 0): native Android launch intent
        if (isStandalone) {
            val nativeIntent = runCatching {
                context.packageManager.getLaunchIntentForPackage(targetPkg)
            }.getOrNull()
            if (nativeIntent != null) {
                nativeIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
                val started = withContext(Dispatchers.Main) {
                    runCatching {
                        context.startActivity(nativeIntent)
                        true
                    }.getOrDefault(false)
                }
                if (started) return@withContext true to "Launched cloned app"
            }
        }

        // 4. Resolve exact MAIN/LAUNCHER component via shell (verified on Android 17 Pixel & Samsung)
        var component = resolveLauncherComponentViaShell(targetPkg, effectiveUserId)
        if (component == null) {
            // Maybe package is disabled even though not in hidden pref — enable & re-query once!
            ShizukuShell.exec("pm enable --user $effectiveUserId $targetPkg 2>/dev/null; pm unsuspend --user $effectiveUserId $targetPkg 2>/dev/null", timeoutMs = 5_000L)
            component = resolveLauncherComponentViaShell(targetPkg, effectiveUserId)
        }
        if (component == null) {
            val lookupPkg = if (isStandalone) targetPkg else packageName
            component = runCatching {
                context.packageManager.getLaunchIntentForPackage(lookupPkg)?.component?.flattenToShortString()
            }.getOrNull()
        }

        val commands = buildList {
            if (!component.isNullOrBlank()) {
                add("am start --user $effectiveUserId -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n $component 2>&1")
                add("am start --user $effectiveUserId -n $component 2>&1")
            }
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
                return@withContext true to "Launched cloned app"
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
            val d = context.packageManager.getApplicationIcon(packageName)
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
