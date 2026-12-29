package moe.shizuku.manager.about

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.method.LinkMovementMethod
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import android.text.style.URLSpan
import android.view.HapticFeedbackConstants
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.color.MaterialColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.shizuku.manager.BuildConfig
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.app.AppActivity
import moe.shizuku.manager.app.AppExperienceController
import moe.shizuku.manager.automation.AutomationEngine
import moe.shizuku.manager.certs.CertCategory
import moe.shizuku.manager.certs.CertInspectorEngine
import moe.shizuku.manager.cloner.AppSpaceEngine
import moe.shizuku.manager.health.CrashWatchdog
import moe.shizuku.manager.health.HealthMonitorEngine
import moe.shizuku.manager.service.WatchdogService
import moe.shizuku.manager.settings.AppIconManager
import moe.shizuku.manager.tools.PrivilegeEscalator
import moe.shizuku.manager.utils.EnvironmentUtils
import moe.shizuku.manager.utils.ShizukuShell
import moe.shizuku.manager.utils.ShizukuStateMachine
import rikka.shizuku.Shizuku
import java.io.File
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Termux Studio–styled About screen adapted to Shizuku / Shizuku Xtra's active theme:
 *  - Extra-rounded 34dp header card (tapping 5 times triggers the Standard <-> Xtra switch prompt)
 *  - Extra-rounded 34dp body card with copyable rich-text report:
 *      1. Shizuku App Info (package, version, target/min SDK, APK SHA-256 cert digest, native ABI/paths)
 *      2. Live Shizuku Shell 2000 Operational Report (Binder IPC, UID 2000/Root, live `id`, SELinux, capabilities)
 *      3. Device Info (Software & Hardware build properties)
 *      4. App Health & Integrity (Structural Health, Lifecycle Counters, Privileges, Terminal Integrity, Certs, Scripts, Xtra Space)
 *      5. Verified Official Shizuku Links
 *  - Extra-rounded 32dp tonal Copy & Close bottom buttons
 */
class AboutActivity : AppActivity() {

    companion object {
        private const val PREF_BOOT_COUNT = "about_app_boot_count"
        private const val PREF_LAST_BOOT_MS = "about_app_last_boot_ms"
        private const val PREF_WATCHDOG_RESTARTS = "about_watchdog_restart_count"
        private const val PREF_WADB_LINKS = "about_wadb_link_count"
        private const val PREF_HIGHEST_PRIV_RANK = "about_highest_priv_rank"
        private const val PREF_HIGHEST_PRIV_LABEL = "about_highest_priv_label"

        fun recordAppBoot() {
            val p = ShizukuSettings.getPreferences() ?: return
            val next = p.getInt(PREF_BOOT_COUNT, 0) + 1
            p.edit()
                .putInt(PREF_BOOT_COUNT, next)
                .putLong(PREF_LAST_BOOT_MS, System.currentTimeMillis())
                .apply()
        }

        fun recordWatchdogRestart() {
            val p = ShizukuSettings.getPreferences() ?: return
            p.edit().putInt(PREF_WATCHDOG_RESTARTS, p.getInt(PREF_WATCHDOG_RESTARTS, 0) + 1).apply()
        }

        fun recordWadbLinked() {
            val p = ShizukuSettings.getPreferences() ?: return
            p.edit().putInt(PREF_WADB_LINKS, p.getInt(PREF_WADB_LINKS, 0) + 1).apply()
        }

        private fun privilegeRank(report: PrivilegeEscalator.PrivilegeReport): Int = when {
            !report.shizukuRunning -> 0
            report.isRoot && report.isMaxedOut -> 4
            report.isRoot -> 3
            report.isMaxedOut -> 2
            else -> 1
        }

        private fun updateAndGetHighestPrivilege(report: PrivilegeEscalator.PrivilegeReport): String {
            val p = ShizukuSettings.getPreferences()
            val curRank = privilegeRank(report)
            val savedRank = p?.getInt(PREF_HIGHEST_PRIV_RANK, 0) ?: 0
            val savedLabel = p?.getString(PREF_HIGHEST_PRIV_LABEL, null)
            return if (curRank > savedRank || (curRank > 0 && savedLabel.isNullOrBlank())) {
                p?.edit()
                    ?.putInt(PREF_HIGHEST_PRIV_RANK, curRank)
                    ?.putString(PREF_HIGHEST_PRIV_LABEL, report.tierLabel)
                    ?.apply()
                report.tierLabel
            } else {
                savedLabel ?: "None recorded yet"
            }
        }
    }

    private lateinit var toolbar: MaterialToolbar
    private lateinit var headerCard: MaterialCardView
    private lateinit var iconContainer: FrameLayout
    private lateinit var appIconView: ImageView
    private lateinit var appNameTv: TextView
    private lateinit var versionBadgeTv: TextView
    private lateinit var bodyTv: TextView
    private lateinit var copyButton: MaterialButton
    private lateinit var closeButton: MaterialButton

    private var plainMarkdownReport: String = ""
    private var headerTapCount = 0
    private var lastHeaderTapMs = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.about_activity)

        val root = findViewById<View>(R.id.about_root)
        val bottomBar = findViewById<View>(R.id.about_bottom_bar)
        toolbar = findViewById(R.id.about_toolbar)
        headerCard = findViewById(R.id.about_header_card)
        iconContainer = findViewById(R.id.about_icon_container)
        appIconView = findViewById(R.id.about_app_icon)
        appNameTv = findViewById(R.id.about_app_name)
        versionBadgeTv = findViewById(R.id.about_version_badge)
        bodyTv = findViewById(R.id.about_body)
        copyButton = findViewById(R.id.about_copy_button)
        closeButton = findViewById(R.id.about_close_button)

        val dp = resources.displayMetrics.density
        fun d(v: Int) = (v * dp).toInt()

        // Clean edge-to-edge inset handling for toolbar and bottom Copy/Close bar
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val sys = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            toolbar.setPadding(sys.left, sys.top, sys.right, 0)
            bottomBar.setPadding(d(16) + sys.left, d(8), d(16) + sys.right, d(16) + sys.bottom)
            insets
        }
        ViewCompat.requestApplyInsets(root)

        val primaryColor = MaterialColors.getColor(this, androidx.appcompat.R.attr.colorPrimary, 0xFF6B7AE8.toInt())
        val containerColor = MaterialColors.getColor(
            this,
            com.google.android.material.R.attr.colorPrimaryContainer,
            ColorUtils.setAlphaComponent(primaryColor, 48)
        )
        val onContainerColor = MaterialColors.getColor(
            this,
            com.google.android.material.R.attr.colorOnPrimaryContainer,
            primaryColor
        )

        toolbar.setNavigationOnClickListener { finish() }
        toolbar.setNavigationIconTint(primaryColor)

        // Oval icon backdrop matching Termux Studio's header badge
        iconContainer.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(ColorUtils.setAlphaComponent(containerColor, 140))
        }

        // Full-pill version badge matching Termux Studio
        versionBadgeTv.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 999f * dp
            setColor(containerColor)
        }
        versionBadgeTv.setTextColor(onContainerColor)

        val primaryLight = ColorUtils.blendARGB(primaryColor, Color.WHITE, 0.34f)
        bodyTv.setLinkTextColor(primaryLight)
        bodyTv.movementMethod = LinkMovementMethod.getInstance()

        listOf(copyButton, closeButton).forEach { btn ->
            btn.backgroundTintList = ColorStateList.valueOf(containerColor)
            btn.setTextColor(onContainerColor)
        }

        copyButton.setOnClickListener {
            if (plainMarkdownReport.isNotEmpty()) {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                cm?.setPrimaryClip(ClipData.newPlainText("Shizuku About Report", plainMarkdownReport))
                Toast.makeText(this, "About info copied to clipboard", Toast.LENGTH_SHORT).show()
            }
        }
        closeButton.setOnClickListener { finish() }

        // Tapping the About header card 5 times triggers the mode-switch dialog (Standard <-> Xtra)
        headerCard.setOnClickListener {
            val now = SystemClock.uptimeMillis()
            if (now - lastHeaderTapMs > 3_500L) {
                headerTapCount = 0
            }
            lastHeaderTapMs = now
            headerTapCount++
            if (headerTapCount >= 5) {
                headerTapCount = 0
                if (ShizukuSettings.getAppHapticFeedback()) {
                    headerCard.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                }
                val currentlyStandard = AppExperienceController.isEffectiveStandardMode()
                AppExperienceController.showModeSwitchDialog(this, currentlyStandard) {
                    refreshHeaderIdentity()
                    loadAboutReport()
                }
            }
        }

        refreshHeaderIdentity()
        setupBuildHistory(primaryColor, containerColor, onContainerColor, secondaryColor = MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurfaceVariant, 0xFF9EA6B2.toInt()))
        loadAboutReport()
    }

    private fun setupBuildHistory(
        primaryColor: Int,
        containerColor: Int,
        onContainerColor: Int,
        secondaryColor: Int
    ) {
        val card = findViewById<MaterialCardView>(R.id.about_build_history_card)
        val header = findViewById<View>(R.id.about_build_history_header)
        val pill = findViewById<TextView>(R.id.about_build_history_pill)
        val chevron = findViewById<ImageView>(R.id.about_build_history_chevron)
        val body = findViewById<android.widget.LinearLayout>(R.id.about_build_history_body)

        val isStandard = AppExperienceController.isEffectiveStandardMode()
        card.visibility = if (isStandard) View.GONE else View.VISIBLE
        if (isStandard) return

        val dp = resources.displayMetrics.density
        fun d(v: Int) = (v * dp).toInt()

        pill.text = "Build ${BuildConfig.VERSION_CODE}"
        pill.setTextColor(onContainerColor)
        pill.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 999f * dp
            setColor(containerColor)
        }

        val entries = listOf(
            BuildEntry(
                version = "v13.7.5-xtra · Build 1374",
                highlights = listOf(
                    "Converted XtraSpace into a lightweight, uninstallable self-contained container plugin under Settings → Plugins and Home → Plugins",
                    "Replaced secondary Android profiles with isolated zero-user-space container slots (:xtra_slot0..3), direct external APK import, and 1-tap Isolated Standalone fallback",
                    "Added a thick outlined theme-matching loading bar overlay (Installing… / Uninstalling…) across all plugins and container staging",
                    "Added a storage, RAM, and battery resource notice dialog with Accept / Abort before enabling XtraSpace Container",
                    "Optimized RAM, battery, and storage with configurable idle slot auto-reap (0 MB idle RAM), onTrimMemory cache trimming, primary-ABI-only library extraction, and APK hard-linking",
                    "Removed all remaining Xtra references and splash elements from the Standard Shizuku interface"
                )
            ),
            BuildEntry(
                version = "v13.7.4-xtra · Build 1370",
                highlights = listOf(
                    "Added Shizuku Link Interceptor plugin (strips tracking parameters, unwraps redirects, expands shortlinks, and screens Threat Intel)",
                    "Added Clipboard Guardian plugin (auto-wipes OTPs/secrets, masks previews, scrubs copied URLs, locks background READ_CLIPBOARD via AppOps, and stores non-sensitive clips in an encrypted Quick-Vault)",
                    "Made Shizuku Installer, Link Interceptor, and Clipboard Guardian fully installable & uninstallable under Settings → Plugins",
                    "Added a dedicated Plugins section on Home that only displays installed plugins",
                    "Matched active/allowed/blocked status pills to the active theme with clean inverted polarity when inactive or blocked",
                    "Kept plugins, Xtra Build History, and Xtra telemetry strictly isolated from Standard Shizuku mode",
                    "Hardened plugin activities and services for foldable fold/unfold resizing, Pixel Material You contrast, and Android 14–17 foreground service rules"
                )
            ),
            BuildEntry(
                version = "v13.7.3-xtra · Build 1369",
                highlights = listOf(
                    "Built native Shizuku Installer with Binder-streamed .apk, .apks, .xapk, and .apkm support and custom arrow-and-line plugin icon",
                    "Fixed App Updater with rate-limit-free GitHub release fallback, OkHttp streaming downloads with progress, and direct Discover/Search installs",
                    "Expanded App Updater repositories and Threat Intel blocklists",
                    "Reorganized Settings (moved behavior toggles out of Appearance) and added an animated spinning Sun/Moon Dark Mode toggle",
                    "Split Experimental Tools into Apps & Packages, System & Display, and Notifications & Labs sections",
                    "Fixed Storage Map Mounts button, Radio Lab Verbose button, full-filesystem Cache Translator scan, and Binder Inspector parsing"
                )
            ),
            BuildEntry(
                version = "v13.7.2-xtra · Build 1368",
                highlights = listOf(
                    "Added XtraSpace Launcher with open-app tabs, Recents cards, floating window option, and foldable layout support",
                    "Added a floating edge arrow and spinning cat switcher with theme-matched eyes, plus left/right/bottom position in Settings",
                    "Added Quick Settings tiles (master full-color picker plus two assignable app slots)",
                    "Added Decoy PIN, Auto-Sleep timer slider, Fake Crash Cover, and Freeze All & Lock",
                    "Added Move to Private Space option, pre-clone compatibility checks, and a quick intro card",
                    "Added private & custom notifications with an XtraSpace tab in Notification Control, per-app vibration patterns, and theme bell badges",
                    "Refined the XtraSpace status card with a spinning settings gear, cleaner bold Xtra header, and smoother boot splash silhouette"
                )
            ),
            BuildEntry(
                version = "v13.7.1-xtra · Build 1367",
                highlights = listOf(
                    "Unified XtraSpace into one space with optional app-drawer visibility",
                    "Added soft theme glow around cloned app icons on press/hold (removed yellow box)",
                    "Adaptive and raster custom icons now bake directly into re-signed APKs for the app drawer",
                    "Joined XtraSpace title with Xtra underlined in theme color",
                    "Added collapsible Build History in About"
                )
            ),
            BuildEntry(
                version = "v13.7.0-xtra · Build 1364",
                highlights = listOf(
                    "Initial XtraSpace cloning, Icon Studio, and Material 3 About screen",
                    "Icon Studio simplified to single clean Material 3 borders and made fully scrollable",
                    "Added smooth pull-to-refresh and toolbar refresh in XtraSpace"
                )
            )
        )

        body.removeAllViews()
        entries.forEachIndexed { idx, entry ->
            if (idx > 0) {
                body.addView(View(this).apply {
                    layoutParams = android.widget.LinearLayout.LayoutParams(
                        android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                        d(1)
                    ).apply {
                        topMargin = d(10)
                        bottomMargin = d(10)
                    }
                    setBackgroundColor(ColorUtils.setAlphaComponent(secondaryColor, 48))
                })
            }
            body.addView(TextView(this).apply {
                text = entry.version
                textSize = 13.5f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(primaryColor)
                setPadding(0, 0, 0, d(4))
            })
            entry.highlights.forEach { bullet ->
                body.addView(TextView(this).apply {
                    text = "• $bullet"
                    textSize = 12.8f
                    setTextColor(secondaryColor)
                    setLineSpacing(0f, 1.16f)
                    setPadding(d(4), d(2), 0, d(2))
                })
            }
        }

        var expanded = false
        header.setOnClickListener {
            expanded = !expanded
            android.transition.TransitionManager.beginDelayedTransition(card)
            body.visibility = if (expanded) View.VISIBLE else View.GONE
            chevron.animate()
                .rotation(if (expanded) 180f else 0f)
                .setDuration(200L)
                .start()
        }
    }

    private data class BuildEntry(
        val version: String,
        val highlights: List<String>
    )

    private fun refreshHeaderIdentity() {
        val isStandard = AppExperienceController.isEffectiveStandardMode()
        val versionName = runCatching {
            packageManager.getPackageInfo(packageName, 0).versionName
        }.getOrNull().orEmpty().ifBlank { BuildConfig.VERSION_NAME }
        val displayVersion = if (isStandard) {
            versionName.substringBefore("-xtra").ifBlank { "13.7.0" }
        } else {
            versionName
        }

        toolbar.title = if (isStandard) "About Shizuku" else "About"
        appNameTv.text = if (isStandard) "Shizuku" else "Shizuku Xtra"
        versionBadgeTv.text = "v$displayVersion"

        val historyCard = findViewById<View>(R.id.about_build_history_card)
        historyCard?.visibility = if (isStandard) View.GONE else View.VISIBLE

        val currentIcon = if (isStandard) AppIconManager.STANDARD_OPTION else AppIconManager.getCurrentOption(this)
        val shape = AppIconManager.IconPreviewShape.fromId(ShizukuSettings.getIconPreviewShape())
        val shapedBmp = AppIconManager.renderShapedPreviewBitmap(this, currentIcon.previewRes, shape, 288)
        if (shapedBmp != null) {
            appIconView.setImageBitmap(shapedBmp)
        } else {
            appIconView.setImageResource(currentIcon.previewRes)
        }
    }

    private fun loadAboutReport() {
        bodyTv.text = "Loading Shizuku info…"
        val appCtx = applicationContext
        val isStandard = AppExperienceController.isEffectiveStandardMode()
        val primaryColor = MaterialColors.getColor(this, androidx.appcompat.R.attr.colorPrimary, 0xFF6B7AE8.toInt())
        val secondaryColor = MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurfaceVariant, 0xFF9EA6B2.toInt())

        lifecycleScope.launch {
            val data = withContext(Dispatchers.IO) {
                collectAboutSnapshot(appCtx, isStandard)
            }
            if (isFinishing || isDestroyed) return@launch
            plainMarkdownReport = data.markdown
            bodyTv.text = buildStyledSpannable(data, primaryColor, secondaryColor)
        }
    }

    private suspend fun collectAboutSnapshot(context: Context, isStandard: Boolean): AboutSnapshot {
        val pm = context.packageManager
        val pkgName = context.packageName
        val pkgInfo = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                pm.getPackageInfo(pkgName, PackageManager.GET_SIGNING_CERTIFICATES)
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(pkgName, PackageManager.GET_SIGNATURES)
            }
        }.getOrNull()

        val appInfo = pkgInfo?.applicationInfo ?: context.applicationInfo
        val versionName = pkgInfo?.versionName ?: BuildConfig.VERSION_NAME
        val versionCode = if (pkgInfo != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            pkgInfo.longVersionCode
        } else {
            @Suppress("DEPRECATION")
            pkgInfo?.versionCode?.toLong() ?: BuildConfig.VERSION_CODE.toLong()
        }
        val isDebuggable = (appInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        val certSha256 = computeSigningCertSha256(pkgInfo)
        val df = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
        val firstInstall = pkgInfo?.firstInstallTime?.takeIf { it > 0 }?.let { df.format(Date(it)) } ?: "-"
        val lastUpdate = pkgInfo?.lastUpdateTime?.takeIf { it > 0 }?.let { df.format(Date(it)) } ?: "-"

        // Live Shizuku Shell 2000 operational report
        val binderAlive = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
        val serverUid = if (binderAlive) runCatching { Shizuku.getUid() }.getOrDefault(-1) else -1
        val apiVersion = if (binderAlive) runCatching { Shizuku.getVersion() }.getOrDefault(-1) else -1
        val seLinux = if (binderAlive) runCatching { Shizuku.getSELinuxContext() }.getOrNull().orEmpty() else "-"
        val shellReady = binderAlive && ShizukuShell.isAvailable()

        var idOutput = ""
        var serverPid = "-"
        var capEff = "-"
        var seccomp = "-"
        var operational = false

        if (shellReady) {
            val probe = try {
                ShizukuShell.exec(
                    "id; echo '---'; pidof shizuku_server 2>/dev/null || echo \$PPID; echo '---'; grep -E '^(CapEff|Seccomp):' /proc/self/status 2>/dev/null",
                    timeoutMs = 4_000L
                )
            } catch (ce: kotlinx.coroutines.CancellationException) {
                throw ce
            } catch (_: Throwable) {
                null
            }
            if (probe?.isSuccess == true) {
                val parts = probe.stdout.split("---")
                idOutput = parts.getOrNull(0)?.trim().orEmpty()
                serverPid = parts.getOrNull(1)?.trim()?.ifBlank { "-" } ?: "-"
                val statusLines = parts.getOrNull(2).orEmpty().lines()
                capEff = statusLines.firstOrNull { it.startsWith("CapEff:") }?.substringAfter(":")?.trim() ?: "-"
                seccomp = statusLines.firstOrNull { it.startsWith("Seccomp:") }?.substringAfter(":")?.trim() ?: "-"
                operational = idOutput.contains("uid=2000") || idOutput.contains("uid=0")
            }
        }

        val tcpPort = runCatching { EnvironmentUtils.getAdbTcpPort() }.getOrDefault(-1)
        val editionName = if (isStandard) "Shizuku" else "Shizuku Xtra"

        val displayVersionName = if (isStandard) {
            versionName.substringBefore("-xtra").ifBlank { "13.7.0" }
        } else {
            versionName
        }

        val appProps = if (isStandard) {
            listOf(
                "APP_NAME" to editionName,
                "PACKAGE_NAME" to pkgName,
                "VERSION_NAME" to displayVersionName,
                "TARGET_SDK / MIN_SDK" to "${appInfo.targetSdkVersion} / ${if (Build.VERSION.SDK_INT >= 24) appInfo.minSdkVersion else 23}",
                "PRIMARY_ABI" to (Build.SUPPORTED_ABIS.firstOrNull() ?: "unknown"),
                "FIRST_INSTALLED" to firstInstall,
                "LAST_UPDATED" to lastUpdate
            )
        } else {
            listOf(
                "APP_NAME" to editionName,
                "PACKAGE_NAME" to pkgName,
                "VERSION_NAME" to displayVersionName,
                "VERSION_CODE" to versionCode.toString(),
                "EDITION_MODE" to "Xtra (Extended Suite)",
                "APP_UID / PID" to "${Process.myUid()} / ${Process.myPid()}",
                "TARGET_SDK / MIN_SDK" to "${appInfo.targetSdkVersion} / ${if (Build.VERSION.SDK_INT >= 24) appInfo.minSdkVersion else 23}",
                "IS_DEBUGGABLE_BUILD" to isDebuggable.toString(),
                "PRIMARY_ABI" to (Build.SUPPORTED_ABIS.firstOrNull() ?: "unknown"),
                "NATIVE_LIB_DIR" to (appInfo.nativeLibraryDir ?: "-"),
                "DATA_DIR" to (appInfo.dataDir ?: "-"),
                "FIRST_INSTALLED" to firstInstall,
                "LAST_UPDATED" to lastUpdate,
                "SIGNING_CERT_SHA256" to certSha256
            )
        }

        val statusLabel = when {
            operational -> "OPERATIONAL — Shell ${if (serverUid == 0) "0 (root)" else "2000 (adb shell)"} is working properly"
            binderAlive -> "BINDER CONNECTED — Shell 2000 probe unavailable"
            else -> "OFFLINE — Shizuku server is not running"
        }

        val shellProps = if (isStandard) {
            listOf(
                "STATUS" to if (binderAlive) "Running (API v$apiVersion)" else "Not running",
                "SERVER_UID" to if (serverUid >= 0) serverUid.toString() else "-",
                "SELINUX_CONTEXT" to seLinux.ifBlank { "-" }
            )
        } else {
            listOf(
                "OPERATIONAL_STATUS" to statusLabel,
                "STATE_MACHINE" to ShizukuStateMachine.get().name,
                "BINDER_IPC" to if (binderAlive) "Connected (Shizuku API v$apiVersion)" else "Disconnected",
                "SERVER_UID" to if (serverUid >= 0) "$serverUid (${if (serverUid == 0) "root" else if (serverUid == 2000) "shell" else "custom"})" else "Not running",
                "SERVER_PID" to serverPid,
                "LIVE_ID_PROBE" to idOutput.ifBlank { "No response (service stopped)" },
                "SELINUX_CONTEXT" to seLinux.ifBlank { "-" },
                "SHELL_CAP_EFF" to capEff,
                "SECCOMP_MODE" to when (seccomp) {
                    "0" -> "0 (disabled)"
                    "1" -> "1 (strict)"
                    "2" -> "2 (filter)"
                    else -> seccomp
                },
                "ADB_TCP_PORT" to if (tcpPort > 0) tcpPort.toString() else "Loopback TLS / Disabled"
            )
        }

        val sysProps = readSystemPropertiesMap()
        val deviceSoftwareProps = buildList {
            System.getProperty("os.version")?.takeIf { it.isNotBlank() }?.let { add("OS_VERSION" to it) }
            add("SDK_INT" to Build.VERSION.SDK_INT.toString())
            if ("REL" == Build.VERSION.CODENAME) {
                add("RELEASE" to Build.VERSION.RELEASE)
            } else {
                add("CODENAME" to Build.VERSION.CODENAME)
            }
            add("ID" to Build.ID)
            add("DISPLAY" to Build.DISPLAY)
            add("INCREMENTAL" to Build.VERSION.INCREMENTAL)
            sysProps["ro.build.version.security_patch"]?.takeIf { it.isNotBlank() }?.let { add("SECURITY_PATCH" to it) }
            sysProps["ro.debuggable"]?.takeIf { it.isNotBlank() }?.let { add("IS_DEBUGGABLE" to it) }
            sysProps["ro.boot.qemu"]?.takeIf { it.isNotBlank() }?.let { add("IS_EMULATOR" to it) }
            sysProps["ro.treble.enabled"]?.takeIf { it.isNotBlank() }?.let { add("IS_TREBLE_ENABLED" to it) }
            add("TYPE" to Build.TYPE)
            add("TAGS" to Build.TAGS)
        }
        val deviceHardwareProps = listOf(
            "MANUFACTURER" to Build.MANUFACTURER,
            "BRAND" to Build.BRAND,
            "MODEL" to Build.MODEL,
            "PRODUCT" to Build.PRODUCT,
            "BOARD" to Build.BOARD,
            "HARDWARE" to Build.HARDWARE,
            "DEVICE" to Build.DEVICE,
            "SUPPORTED_ABIS" to Build.SUPPORTED_ABIS.joinToString(", ")
        )

        val integritySections = if (isStandard) emptyList() else collectIntegritySections(context, shellReady)

        val links = buildList {
            add(LinkSection("Official Shizuku", listOf(
                "Shizuku Official Website & Docs" to "https://shizuku.rikka.app/",
                "Setup & Wireless Debugging Guide" to "https://shizuku.rikka.app/guide/setup/"
            )))
            add(LinkSection("GitHub", buildList {
                add("RikkaApps / Shizuku (Core)" to "https://github.com/RikkaApps/Shizuku")
                add("RikkaApps / Shizuku-API & rish" to "https://github.com/RikkaApps/Shizuku-API")
                add("RikkaApps / Sui (Magisk & KernelSU)" to "https://github.com/RikkaApps/Sui")
                if (!isStandard) {
                    add("Shizuku Xtra Repository" to "https://github.com/jeethnx/ShizukuXtra")
                }
            }))
            add(LinkSection("License and Credits", listOf(
                "Apache License 2.0 (RikkaApps)" to "https://github.com/RikkaApps/Shizuku/blob/master/LICENSE"
            )))
        }

        val md = buildString {
            append("## $editionName App Info\n")
            appProps.forEach { (k, v) -> append("- **$k**: `$v`\n") }
            append(if (isStandard) "\n## Service Status\n" else "\n## Shizuku Shell 2000 Operational Report\n")
            shellProps.forEach { (k, v) -> append("- **$k**: `$v`\n") }
            append("\n## Device Info\n\n### Software\n")
            deviceSoftwareProps.forEach { (k, v) -> append("- **$k**: `$v`\n") }
            append("\n### Hardware\n")
            deviceHardwareProps.forEach { (k, v) -> append("- **$k**: `$v`\n") }
            if (integritySections.isNotEmpty()) {
                append("\n## App Health & Integrity\n")
                integritySections.forEach { sec ->
                    append("\n### ${sec.heading}\n")
                    sec.props.forEach { (k, v) -> append("- **$k**: `$v`\n") }
                }
            }
            append("\n## Important Links\n")
            links.forEach { sec ->
                append("\n### ${sec.heading}\n")
                sec.items.forEach { (label, url) -> append("[$label]($url)\n") }
            }
        }

        return AboutSnapshot(editionName, appProps, shellProps, deviceSoftwareProps, deviceHardwareProps, integritySections, links, md, operational, binderAlive)
    }

    private fun buildStyledSpannable(
        data: AboutSnapshot,
        primaryColor: Int,
        secondaryColor: Int
    ): CharSequence {
        val sb = SpannableStringBuilder()

        fun appendH2(title: String) {
            if (sb.isNotEmpty()) sb.append("\n\n")
            val start = sb.length
            sb.append(title)
            val end = sb.length
            sb.setSpan(StyleSpan(Typeface.BOLD), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            sb.setSpan(RelativeSizeSpan(1.24f), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            sb.setSpan(ForegroundColorSpan(primaryColor), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            sb.append("\n")
        }

        fun appendH3(title: String) {
            sb.append("\n")
            val start = sb.length
            sb.append(title)
            val end = sb.length
            sb.setSpan(StyleSpan(Typeface.BOLD), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            sb.setSpan(RelativeSizeSpan(1.06f), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            sb.append("\n")
        }

        fun appendProp(key: String, value: String, valueHighlightColor: Int? = null) {
            sb.append("\n")
            val kStart = sb.length
            sb.append(key)
            val kEnd = sb.length
            sb.setSpan(StyleSpan(Typeface.BOLD), kStart, kEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            sb.setSpan(RelativeSizeSpan(0.86f), kStart, kEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            sb.setSpan(ForegroundColorSpan(secondaryColor), kStart, kEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            sb.append("\n")

            val vStart = sb.length
            sb.append(value)
            val vEnd = sb.length
            sb.setSpan(TypefaceSpan("monospace"), vStart, vEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            sb.setSpan(RelativeSizeSpan(0.92f), vStart, vEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (valueHighlightColor != null) {
                sb.setSpan(StyleSpan(Typeface.BOLD), vStart, vEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                sb.setSpan(ForegroundColorSpan(valueHighlightColor), vStart, vEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            sb.append("\n")
        }

        appendH2("${data.editionName} App Info")
        data.appProps.forEach { (k, v) -> appendProp(k, v) }

        appendH2(if (data.integritySections.isEmpty()) "Service Status" else "Shizuku Shell 2000 Report")
        val themePrimaryLight = ColorUtils.blendARGB(primaryColor, Color.WHITE, 0.34f)
        val statusColor = when {
            data.operational -> themePrimaryLight
            data.binderAlive -> ColorUtils.blendARGB(primaryColor, Color.WHITE, 0.14f)
            else -> secondaryColor
        }
        data.shellProps.forEachIndexed { idx, (k, v) ->
            appendProp(k, v, if (idx == 0) statusColor else null)
        }

        appendH2("Device Info")
        appendH3("Software")
        data.deviceSoftwareProps.forEach { (k, v) -> appendProp(k, v) }
        appendH3("Hardware")
        data.deviceHardwareProps.forEach { (k, v) -> appendProp(k, v) }

        if (data.integritySections.isNotEmpty()) {
            appendH2("App Health & Integrity")
            data.integritySections.forEach { section ->
                appendH3(section.heading)
                section.props.forEach { (k, v) -> appendProp(k, v) }
            }
        }

        appendH2("Important Links")
        data.links.forEach { section ->
            appendH3(section.heading)
            section.items.forEach { (label, url) ->
                sb.append("\n")
                val lStart = sb.length
                sb.append(label)
                val lEnd = sb.length
                sb.setSpan(URLSpan(url), lStart, lEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                sb.setSpan(StyleSpan(Typeface.BOLD), lStart, lEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                sb.append("\n")
            }
        }

        return sb
    }

    private fun readSystemPropertiesMap(): Map<String, String> {
        val map = LinkedHashMap<String, String>()
        val rx = Regex("""^\[([^]]+)]: \[(.+)]$""")
        runCatching {
            val proc = ProcessBuilder("/system/bin/getprop").redirectErrorStream(true).start()
            proc.inputStream.bufferedReader().useLines { lines ->
                lines.forEach { line ->
                    val m = rx.matchEntire(line.trim()) ?: return@forEach
                    map[m.groupValues[1]] = m.groupValues[2]
                }
            }
            proc.destroy()
        }
        return map
    }

    private fun computeSigningCertSha256(pkgInfo: android.content.pm.PackageInfo?): String {
        if (pkgInfo == null) return "unavailable"
        return runCatching {
            val sigBytes: ByteArray? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                pkgInfo.signingInfo?.apkContentsSigners?.firstOrNull()?.toByteArray()
            } else {
                @Suppress("DEPRECATION")
                pkgInfo.signatures?.firstOrNull()?.toByteArray()
            }
            if (sigBytes == null) return@runCatching "unavailable"
            val digest = MessageDigest.getInstance("SHA-256").digest(sigBytes)
            digest.joinToString(":") { b -> String.format(Locale.US, "%02X", b) }
        }.getOrDefault("unavailable")
    }

    private suspend fun collectIntegritySections(
        context: Context,
        shellReady: Boolean
    ): List<PropSection> {
        val prefs = ShizukuSettings.getPreferences()
        val df = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)

        // 1. Structural Health & Lifecycle Counters
        val crashSnap = runCatching { CrashWatchdog.collectSnapshot(context) }.getOrNull()
        val cachedHealth = HealthMonitorEngine.getCachedSummary()
        val cachedScore = cachedHealth.score
        val isCompat = Build.VERSION.SDK_INT >= 24 && Build.SUPPORTED_ABIS.isNotEmpty()
        val structuralHealth = when {
            !isCompat -> "Incompatible (SDK ${Build.VERSION.SDK_INT} / ABI mismatch)"
            crashSnap?.isCrashLooping == true || (crashSnap?.fatalRecentCount ?: 0) > 0 || (cachedScore in 0..59) ->
                "Bad${if (cachedScore >= 0) " (${cachedScore}%)" else ""}"
            (crashSnap?.unresolvedCount ?: 0) > 0 || (cachedScore in 60..79) || ShizukuStateMachine.get() == ShizukuStateMachine.State.CRASHED ->
                "Moderate${if (cachedScore >= 0) " (${cachedScore}%)" else ""}"
            else ->
                "Good${if (cachedScore >= 0) " (${cachedScore}%)" else ""}"
        }

        val bootCount = prefs?.getInt(PREF_BOOT_COUNT, 0) ?: 0
        val lastBootMs = prefs?.getLong(PREF_LAST_BOOT_MS, 0L) ?: 0L
        val lastBootStr = if (lastBootMs > 0L) df.format(Date(lastBootMs)) else "This session"
        val watchdogRestarts = prefs?.getInt(PREF_WATCHDOG_RESTARTS, 0) ?: 0
        val wadbLinks = prefs?.getInt(PREF_WADB_LINKS, 0) ?: 0
        val killSwitch = if (ShizukuSettings.isEmergencyKillSwitchActive()) "HALTED (Active)" else "Standby (Clear)"
        val watchdogState = if (WatchdogService.isRunning()) "Running" else if (ShizukuSettings.getWatchdog()) "Enabled (Idle)" else "Disabled"
        val crashLoopStr = when {
            crashSnap == null -> "Unavailable"
            crashSnap.isCrashLooping -> "ACTIVE (${crashSnap.unresolvedCount} unresolved)"
            crashSnap.unresolvedCount > 0 -> "Clear (${crashSnap.unresolvedCount} unresolved fault${if (crashSnap.unresolvedCount == 1) "" else "s"})"
            else -> "Clear (0 unresolved)"
        }

        val healthLifecycleProps = listOf(
            "STRUCTURAL_HEALTH" to structuralHealth,
            "APP_BOOTS_AFTER_INSTALL" to "$bootCount",
            "LAST_APP_BOOT" to lastBootStr,
            "WATCHDOG_RESTARTS" to "$watchdogRestarts ($watchdogState)",
            "WIRELESS_ADB_LINKS" to "$wadbLinks",
            "CRASH_LOOP_GUARD" to crashLoopStr,
            "EMERGENCY_KILL_SWITCH" to killSwitch
        )

        // 2. Privilege & Terminal Integrity
        val privReport = try {
            PrivilegeEscalator.inspectPrivilegeLevel(context)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            null
        }
        val currentPriv = privReport?.tierLabel ?: "Disconnected"
        val highestPriv = if (privReport != null) {
            updateAndGetHighestPrivilege(privReport)
        } else {
            prefs?.getString(PREF_HIGHEST_PRIV_LABEL, null) ?: "None recorded yet"
        }

        val hasRishAsset = runCatching {
            context.assets.open("rish_shizuku.dex").use { it.available() > 0 }
        }.getOrDefault(false)
        val hasNativeAdb = if (Build.VERSION.SDK_INT >= 30) {
            File(context.applicationInfo.nativeLibraryDir ?: "", "libadb.so").exists()
        } else true
        val hasPtmx = File("/dev/ptmx").exists()
        val stagedDexOk = if (shellReady) {
            try {
                ShizukuShell.exec("[ -s /data/local/tmp/rish_shizuku.dex ] && echo OK || echo MISSING", timeoutMs = 2_500L)
                    .stdout.trim() == "OK"
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                false
            }
        } else {
            false
        }

        val terminalIntegrity = when {
            !hasRishAsset || !hasNativeAdb -> {
                val missing = buildList {
                    if (!hasRishAsset) add("rish_shizuku.dex")
                    if (!hasNativeAdb) add("libadb.so")
                }
                "Degraded (missing ${missing.joinToString(", ")})"
            }
            shellReady && stagedDexOk && hasPtmx -> "Intact (DEX + staged + PTY + native ready)"
            shellReady && hasPtmx -> "Good (DEX + PTY ready · stage pending)"
            else -> "Standby (asset DEX + native OK · shell offline)"
        }

        val privTerminalProps = listOf(
            "HIGHEST_PRIVILEGE" to highestPriv,
            "CURRENT_PRIVILEGE" to currentPriv,
            "GRANTED_SYSTEM_PERMS" to if (privReport != null) "${privReport.grantedPermissionsCount} / ${privReport.totalPermissionsChecked}" else "-",
            "TERMINAL_INTEGRITY" to terminalIntegrity
        )

        // 3. Certificates & Trust Store
        val certSnap = try {
            CertInspectorEngine.inspectTrustStore(context)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            null
        }
        val certProps = if (certSnap != null) {
            val caItems = certSnap.items.filter { it.category == CertCategory.USER_CA || it.category == CertCategory.SYSTEM_CA }
            val installedTotal = certSnap.userCaCount + certSnap.systemCaCount
            val expiredCount = caItems.count { it.isExpired }
            val activeCount = (installedTotal - expiredCount).coerceAtLeast(0)
            val soonCount = caItems.count { it.isExpiringSoon }
            listOf(
                "CERTS_INSTALLED" to "$installedTotal (${certSnap.userCaCount} user · ${certSnap.systemCaCount} system)",
                "CERTS_ACTIVE" to "$activeCount",
                "CERTS_EXPIRED" to if (soonCount > 0) "$expiredCount ($soonCount expiring soon)" else "$expiredCount",
                "STRONGBOX / AVB" to "StrongBox=${certSnap.hasStrongBox} · AVB=${certSnap.verifiedBoot}"
            )
        } else {
            listOf("CERTS_INSTALLED" to "Unavailable")
        }

        // 4. Scripts & Xtra Space
        val autoStats = runCatching { AutomationEngine.getMonitorStats(context) }.getOrNull()
        val autoHistory = runCatching { AutomationEngine.getMonitorHistory(context) }.getOrDefault(emptyList())
        val recentScriptNames = autoHistory
            .map { it.ruleName.ifBlank { it.ruleId } }
            .distinct()
            .take(6)
        val containerCount = moe.shizuku.manager.cloner.container.XtraContainerManager.listContainerApps(context).size
        val standaloneCount = AppSpaceEngine.getStandaloneClones().size
        val sleepLabel = if (AppSpaceEngine.isCachedSpaceSleeping()) "Asleep" else "Active"

        val scriptsSpaceProps = listOf(
            "SCRIPTS_RUN" to if (autoStats != null) {
                "${autoStats.totalRuns} total (${autoStats.successRuns} ok · ${autoStats.failedRuns} failed)"
            } else "0 total",
            "RECENT_SCRIPTS" to if (recentScriptNames.isNotEmpty()) {
                recentScriptNames.joinToString(", ")
            } else "None executed yet",
            "ACTIVE_TRIGGERS" to "${autoStats?.activeTriggersCount ?: 0}",
            "XTRA_SPACE_APPS" to "${containerCount + standaloneCount} ($containerCount container · $standaloneCount standalone · $sleepLabel)"
        )

        return listOf(
            PropSection("Structural Health & Lifecycle", healthLifecycleProps),
            PropSection("Privilege & Terminal Integrity", privTerminalProps),
            PropSection("Certificates & Trust Store", certProps),
            PropSection("Automation & Xtra Space", scriptsSpaceProps)
        )
    }

    private data class PropSection(
        val heading: String,
        val props: List<Pair<String, String>>
    )

    private data class LinkSection(
        val heading: String,
        val items: List<Pair<String, String>>
    )

    private data class AboutSnapshot(
        val editionName: String,
        val appProps: List<Pair<String, String>>,
        val shellProps: List<Pair<String, String>>,
        val deviceSoftwareProps: List<Pair<String, String>>,
        val deviceHardwareProps: List<Pair<String, String>>,
        val integritySections: List<PropSection>,
        val links: List<LinkSection>,
        val markdown: String,
        val operational: Boolean,
        val binderAlive: Boolean
    )
}
