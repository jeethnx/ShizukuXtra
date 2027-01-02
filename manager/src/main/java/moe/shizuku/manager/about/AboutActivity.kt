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
                version = "v13.8.0-xtra · Build ${BuildConfig.VERSION_CODE}",
                highlights = listOf(
                    "Added installable AI Agent Bridge plugin with 16 Android 16+ Gemini AppFunctions, Google Assistant App Actions, live on-device AI console, opt-in guarded terminal execution, granular permission switches, and audit log",
                    "Upgraded Clipboard Guardian with non-wipe encrypted protection, automatic peeping-tom detection and instant blocking, direct paste alerts, and Link to Windows / linked-clipboard awareness",
                    "Added repository update monitor triggered by press-and-holding the About popup card with Install Update prompt, in-place New: feature dropdown, and direct APK download and installation",
                    "Upgraded Screen X-Ray with zero-scroll Browser URL Fast-Fetch, high-speed in-process Accessibility tree reader with automatic return-to-position, and Shizuku fallback",
                    "Added 1-tap Quick Settings tiles for Ghost Mode, Screen X-Ray, and Clipboard Wipe, and hardened coroutine lifecycles across all 13 Quick Settings tiles",
                    "Upgraded App Updater with a header recycle/refresh control, Obtainium repository importer with 30 curated upstream sources, and a 12-hour background repository auto-scraper",
                    "Upgraded Shizuku Installer with cache cleanup, async SHA-256 verification, and recent installs history; added 1-tap export to Link Interceptor and Clipboard Guardian",
                    "Expanded Health Monitor and App Guardian Auto-Fix across 18 domains including AI Agent Bridge integrity, Obtainium Auto-Scraper scheduling, and Threat-Intel routine workers",
                    "Expanded global UI font engine across all dialogs, popups, options menus, toolbars, and RecyclerViews with instant apply and styled per-font previews in the font picker",
                    "Normalized Light Mode with a lower-glare matte stone surface palette across Home and experimental modules",
                    "Upgraded Storage Analyzer (Android/media orphan scan and deep external cache sweep), App Freezer, APK Toolkit, Auto-Start Manager, and Battery Monitor",
                    "Added mute toggle for the Secret Lab Easter egg and hardened shell quoting, Binder availability guards, Accessibility tree reads, and audio track initialization"
                )
            ),
            BuildEntry(
                version = "v13.7.5-xtra · Build 1374",
                highlights = listOf(
                    "Converted XtraSpace into an uninstallable self-contained container plugin under Settings → Plugins and Home → Plugins",
                    "Implemented isolated zero-user-space container slots (:xtra_slot0..3), direct external APK import, and 1-tap Isolated Standalone fallback",
                    "Added a theme-matched installation progress overlay across all plugins and container staging",
                    "Added a resource usage confirmation dialog before activating XtraSpace Container",
                    "Added idle slot auto-reap, onTrimMemory cache trimming, primary-ABI-only library extraction, and APK hard-linking",
                    "Added Ghost Mode (data-only mode with Telecom call screening), 7 hardware triggers for Screen X-Ray, Clipboard History Strip, and Command Deck Secret Lab layout",
                    "Expanded Health Monitor and Auto-Fix across 16 system domains and hardened Emergency Kill Switch"
                )
            ),
            BuildEntry(
                version = "v13.7.4-xtra · Build 1370",
                highlights = listOf(
                    "Added Shizuku Link Interceptor plugin with tracking parameter stripping, redirect unwrapping, shortlink expansion, and Threat Intel screening",
                    "Added Clipboard Guardian plugin with auto-wipe timer, sensitive pattern masking, URL scrubbing, background READ_CLIPBOARD AppOps locking, and AES-GCM encrypted Quick-Vault",
                    "Made Shizuku Installer, Link Interceptor, and Clipboard Guardian installable and uninstallable under Settings → Plugins",
                    "Added a dynamic Plugins section on Home displaying only installed plugins",
                    "Matched active, allowed, and blocked status badges to the active accent theme with inverted inactive states",
                    "Added Google Public DNS and custom Private DNS configuration with hostname resolution",
                    "Adapted layouts and foreground service declarations for Pixel, Samsung, foldable displays, and Android 14–17"
                )
            ),
            BuildEntry(
                version = "v13.7.3-xtra · Build 1369",
                highlights = listOf(
                    "Built native Shizuku Installer with Binder-streamed .apk, .apks, .xapk, and .apkm split-bundle support and OS default-installer toggle",
                    "Upgraded App Updater with GitHub release fallback, streaming downloads with progress, and direct Discover/Search installs",
                    "Expanded App Updater source catalogs and Threat Intel tracker/malware blocklists",
                    "Added animated Sun/Moon Light and Dark Mode toggle and reorganized Settings categories",
                    "Organized Experimental Tools into Apps & Packages, System & Display, and Notifications & Labs",
                    "Upgraded Storage Map, Radio Lab, full-filesystem Cache Translator scan, and Binder IPC Inspector"
                )
            ),
            BuildEntry(
                version = "v13.7.2-xtra · Build 1368",
                highlights = listOf(
                    "Added XtraSpace Launcher with collapsible open-app tabs, Recents cards, floating window option, and foldable layout support",
                    "Added floating edge launcher arrow with configurable left, right, or bottom edge anchoring",
                    "Added Quick Settings tiles for XtraSpace and two assignable app slots with custom icon and label selection",
                    "Added Decoy PIN, Auto-Sleep timer slider, per-app Fake Crash Cover, and Freeze All & Lock controls",
                    "Added private and custom notifications with an XtraSpace tab in Notification Control, per-app vibration patterns, and unread home badge"
                )
            ),
            BuildEntry(
                version = "v13.7.1-xtra · Build 1367",
                highlights = listOf(
                    "Unified XtraSpace management with APK re-signing, custom badge & icon baking, and full App Info/uninstall synchronization",
                    "Added theme-accented icon glow and collapsible Build History timeline in About",
                    "Expanded Device Info across Pixel, Samsung, and foldable hardware, SoC, kernel, thermal zones, display, and filesystem telemetry"
                )
            ),
            BuildEntry(
                version = "v13.7.0-xtra · Build 1364",
                highlights = listOf(
                    "Introduced XtraSpace app cloning, Icon Studio, and Material 3 About screen",
                    "Added 10 selectable app-wide UI fonts, 20+ accent palettes, Charcoal and Pitch Black dark surfaces, and Auto-Match dynamic launcher icon syncing",
                    "Added Dual Experience mode switching between Shizuku Xtra and Standard Shizuku interfaces with preserved settings and launcher alias switching"
                )
            ),
            BuildEntry(
                version = "v13.6.x · System Suite, Security & Forensics Expansion",
                highlights = listOf(
                    "Added System Score 7-domain security and posture audit with sanitized Markdown and JSON report export",
                    "Added Cert Inspector (system & user trust stores) and Cert Lab (custom CA and PKCS#12 certificate bundle creation)",
                    "Added Radio Lab (live cell tower, NR/5G band, signal telemetry, and modem controls) and Sensor Lab (live hardware sensor oscilloscope)",
                    "Added Service Watchdog (live background service monitor with restart guards) and Ghost Sweeper for orphaned package leftovers and stale APKs",
                    "Added Crash Forensics (DropBox, ANR traces, and ApplicationExitInfo viewer) and Live Diagnostics real-time logcat & own-PID sentinel",
                    "Added Encrypted File Vault, Intent Sniffer, Hidden Pages scanner, Hidden Feature Flags (device_config), Activity Launcher, and Binder IPC Inspector",
                    "Added APK Toolkit (APK export, split bundle inspection, SHA-256 signature verification, and reinstall) and Cache Translator",
                    "Added Emergency Kill Switch with instant multi-subsystem halt and guided Revival Options"
                )
            ),
            BuildEntry(
                version = "v13.5.x · Privacy, Networking, Terminal & Automation",
                highlights = listOf(
                    "Added Per-App Network Firewall (Blocklist and Lockdown modes) with UID netpolicy enforcement, live traffic metrics, and Quick Tile",
                    "Added Device Protection suite: Private DNS manager (DoT presets), Tracker Blocker, Live Tracker Monitor, Threat-Intel feed engine, and Malware Shield",
                    "Added Privacy Anti-Features countermeasures (OS-wide hardware mic/cam privacy switches, OEM telemetry suppression, AdServices opt-out, restricted settings unlock)",
                    "Added Automations engine with scheduled, periodic, boot, and on-connect shell rules plus Quick Tile picker",
                    "Added One-Tap System Profiles (Gaming, Battery Ultra, Privacy Lockdown, Focus) with baseline snapshot and timed automatic revert",
                    "Added Interactive Shizuku Terminal (rish) with full ANSI/PTY rendering, saved scripts manager, and 40+ shz-* privileged CLI shims",
                    "Added Privilege Escalator & Authority module (shell permission ceiling maximization, Doze whitelist, standby bucket, and LMK priority locking)"
                )
            ),
            BuildEntry(
                version = "v13.0–v13.4 · Core Modules & Material 3 Foundation",
                highlights = listOf(
                    "Migrated entire interface to Material 3 Expressive with edge-to-edge insets, collapsible dashboard sub-headers, categorized Home layout, and custom splash animation",
                    "Added App Debloater (safe system/OEM bloatware remover with restore queue) and App Freezer & Hibernation (suspend, disable, and batch hibernate)",
                    "Added Auto-Start Manager (boot receivers, JobScheduler jobs, and background wakelock controls) and App Permissions & AppOps Manager",
                    "Added Battery & Power Monitor (hardware sysfs current/voltage/cycles, app drainers, WakeLocks, Doze tuning, and charge limiter)",
                    "Added Storage Analyzer & interactive Filesystem Map, Input & Display Refresh Rate (Hz) / Function Mapper, and Kernel Parameter Tuner",
                    "Added Health Monitor & Self-Healing Watchdog (multi-domain auditor, own-PID log sentinel, and Crash Watchdog)",
                    "Added Notification Control (scheduled alerts, channel manager, and silent rules) and Quick Settings Tile suite"
                )
            ),
            BuildEntry(
                version = "v12.0–v12.9 · Modern Android & Wireless ADB Evolution",
                highlights = listOf(
                    "Expanded Wireless Debugging (ADB over TLS) pairing, mDNS port auto-discovery, and zero-expiry auto-start across Android 11–14",
                    "Upgraded Shizuku UserService API lifecycle, remote Binder death-recipient handling, and multi-user client authorization",
                    "Added persistent background Watchdog service, Direct Boot unlock handling, and TCP ADB fallback compatibility",
                    "Improved privileged shell process reliability, SELinux context compatibility, and per-app runtime permission management",
                    "Added automated ADB wireless port re-fetch and seamless reconnection after device reboot or Wi-Fi roaming"
                )
            ),
            BuildEntry(
                version = "v11.0–v11.9 · ADB Wireless Pairing & Binder API v11",
                highlights = listOf(
                    "Introduced PC-free Android 11 Wireless Debugging pairing using mDNS discovery and direct inline notification pairing code entry",
                    "Upgraded Shizuku Binder IPC protocol to v11–v13 with transacted remote service binding and improved serialization safety",
                    "Hardened server startup architecture for Android 11 and 12 scoped storage and background execution limits",
                    "Added accessibility-assisted Wireless Debugging pairing support for Android TV and restricted OEM settings layouts",
                    "Expanded privileged AIDL proxy stability across standard and vendor-customized Android frameworks"
                )
            ),
            BuildEntry(
                version = "v10.0 · Standard Shizuku Baseline",
                highlights = listOf(
                    "Core Shizuku server daemon exposing privileged ADB Shell (UID 2000) and Root (UID 0) Binder APIs directly to authorized client apps",
                    "Replaced slow per-command su/adb shell process spawning with direct Java/AIDL system service IPC transactions",
                    "Provided baseline Root start, Computer ADB start, and authorized application permission management",
                    "Established lightweight native starter binary and client-server Binder handshake protocol"
                )
            )
        )

        body.removeAllViews()
        val cardSurface = MaterialColors.getColor(
            this,
            com.google.android.material.R.attr.colorSurfaceContainerLow,
            0xFFEAE7E0.toInt()
        )
        entries.forEachIndexed { idx, entry ->
            val entryCard = MaterialCardView(this).apply {
                radius = d(20).toFloat()
                cardElevation = 0f
                strokeWidth = 0
                setCardBackgroundColor(cardSurface)
                layoutParams = android.widget.LinearLayout.LayoutParams(
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                    android.view.ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    if (idx > 0) topMargin = d(8)
                }
            }
            val entryCol = android.widget.LinearLayout(this).apply {
                orientation = android.widget.LinearLayout.VERTICAL
                setPadding(d(14), d(12), d(14), d(12))
            }
            val entryHeader = android.widget.LinearLayout(this).apply {
                orientation = android.widget.LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                isClickable = true
                isFocusable = true
            }
            val verText = TextView(this).apply {
                text = entry.version
                textSize = 13.5f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(primaryColor)
                layoutParams = android.widget.LinearLayout.LayoutParams(
                    0,
                    android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
                    1f
                )
            }
            val countPill = TextView(this).apply {
                text = "${entry.highlights.size}"
                textSize = 11f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(onContainerColor)
                setPadding(d(8), d(2), d(8), d(2))
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = 999f * dp
                    setColor(containerColor)
                }
                layoutParams = android.widget.LinearLayout.LayoutParams(
                    android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
                    android.view.ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = d(6) }
            }
            val entryChevron = ImageView(this).apply {
                setImageResource(R.drawable.ic_drawer_chevron_down_24)
                imageTintList = ColorStateList.valueOf(secondaryColor)
                layoutParams = android.widget.LinearLayout.LayoutParams(d(18), d(18))
            }
            entryHeader.addView(verText)
            entryHeader.addView(countPill)
            entryHeader.addView(entryChevron)
            entryCol.addView(entryHeader)

            val entryItems = android.widget.LinearLayout(this).apply {
                orientation = android.widget.LinearLayout.VERTICAL
                setPadding(0, d(6), 0, 0)
                visibility = if (idx == 0) View.VISIBLE else View.GONE
            }
            entryChevron.rotation = if (idx == 0) 180f else 0f

            entry.highlights.forEach { bullet ->
                entryItems.addView(TextView(this).apply {
                    text = "• $bullet"
                    textSize = 12.6f
                    setTextColor(secondaryColor)
                    setLineSpacing(0f, 1.16f)
                    setPadding(d(4), d(2), 0, d(2))
                })
            }
            entryCol.addView(entryItems)

            var itemExpanded = idx == 0
            entryHeader.setOnClickListener {
                itemExpanded = !itemExpanded
                android.transition.TransitionManager.beginDelayedTransition(entryCard)
                entryItems.visibility = if (itemExpanded) View.VISIBLE else View.GONE
                entryChevron.animate()
                    .rotation(if (itemExpanded) 180f else 0f)
                    .setDuration(180L)
                    .start()
            }

            entryCard.addView(entryCol)
            body.addView(entryCard)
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

        toolbar.title = "About"
        appNameTv.text = if (isStandard) "Shizuku" else "Shizuku Xtra"
        versionBadgeTv.text = "v$displayVersion"

        val historyCard = findViewById<View>(R.id.about_build_history_card)
        historyCard?.visibility = if (isStandard) View.GONE else View.VISIBLE

        val activeBmp = AppIconManager.loadActiveDisplayIconBitmap(this, 288)
        if (activeBmp != null) {
            appIconView.setImageBitmap(activeBmp)
        } else {
            val currentIcon = if (isStandard) AppIconManager.STANDARD_OPTION else AppIconManager.getCurrentOption(this)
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
