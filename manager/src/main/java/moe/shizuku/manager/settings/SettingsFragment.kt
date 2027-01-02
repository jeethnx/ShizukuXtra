package moe.shizuku.manager.settings

import android.content.pm.PackageManager
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.text.Editable
import android.text.InputType
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.TextWatcher
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.result.ActivityResultLauncher
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.view.MenuProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat.Type
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.preference.*
import androidx.preference.Preference.SummaryProvider
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.card.MaterialCardView
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.CancellableContinuation
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.ShizukuSettings.Keys.*
import moe.shizuku.manager.adb.AdbStarter
import moe.shizuku.manager.app.SnackbarHelper
import moe.shizuku.manager.app.ThemeHelper
import moe.shizuku.manager.firewall.FirewallManager
import moe.shizuku.manager.flags.FeatureFlagsEngine
import moe.shizuku.manager.freezer.AppFreezerManager
import moe.shizuku.manager.health.EmergencyKillSwitchEngine
import moe.shizuku.manager.health.HealthCheckWorker
import moe.shizuku.manager.health.HealthMonitorActivity
import moe.shizuku.manager.health.HealthMonitorEngine
import moe.shizuku.manager.health.KillSwitchFlowController
import moe.shizuku.manager.home.HomeAdapter
import moe.shizuku.manager.lab.ShizukuSecretLabEngine
import moe.shizuku.manager.ktx.isComponentEnabled
import moe.shizuku.manager.ktx.setComponentEnabled
import moe.shizuku.manager.ktx.toHtml
import moe.shizuku.manager.receiver.BootCompleteReceiver
import moe.shizuku.manager.receiver.NotifCancelReceiver
import moe.shizuku.manager.receiver.ShizukuReceiverStarter
import moe.shizuku.manager.rish.ShellToolkitEngine
import moe.shizuku.manager.tools.PrivilegeEscalator
import moe.shizuku.manager.utils.CustomTabsHelper
import moe.shizuku.manager.utils.DiagnosticsLogStore
import moe.shizuku.manager.utils.EnvironmentUtils
import moe.shizuku.manager.utils.SettingsHelper
import moe.shizuku.manager.utils.ShizukuShell
import moe.shizuku.manager.utils.ShizukuStateMachine
import android.os.Environment
import java.io.File
import java.text.SimpleDateFormat
import rikka.core.util.ResourceUtils
import rikka.html.text.HtmlCompat
import rikka.material.app.LocaleDelegate
import rikka.recyclerview.addEdgeSpacing
import rikka.recyclerview.addItemSpacing
import rikka.recyclerview.fixEdgeEffect
import rikka.shizuku.manager.ShizukuLocales
import java.util.*

class SettingsFragment : PreferenceFragmentCompat(), SharedPreferences.OnSharedPreferenceChangeListener {

    private lateinit var startOnBootPreference: TwoStatePreference
    private lateinit var watchdogPreference: TwoStatePreference
    private lateinit var tcpModePreference: TwoStatePreference
    private lateinit var tcpPortPreference: EditTextPreference
    private lateinit var languagePreference: ListPreference
    private lateinit var translationPreference: Preference
    private lateinit var translationContributorsPreference: Preference
    private lateinit var nightModePreference: IntegerSimpleMenuPreference
    private lateinit var blackNightThemePreference: TwoStatePreference
    private lateinit var legacyPairingPreference: TwoStatePreference
    private lateinit var advancedCategory: PreferenceCategory

    private lateinit var batteryOptimizationListener: ActivityResultLauncher<Intent>
    private var appIconPreference: AppIconPreviewPreference? = null
    private var batteryOptimizationContinuation: CancellableContinuation<Boolean>? = null
    private var killSwitchPref: Preference? = null
    private val baselinePreferenceVisibility = HashMap<Preference, Boolean>()
    private val originalPlainSummaries = HashMap<String, String>()
    private var currentSearchQuery: String = ""
    private var searchCountBadge: TextView? = null
    private var searchCardView: View? = null
    private var searchInputView: EditText? = null
    private var isSettingsSearchExpanded: Boolean = false

    private val settingsSearchBackCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            collapseSettingsSearch(clearQuery = true)
        }
    }

    companion object {
        private val EXPERIMENTAL_PREF_KEYS: Set<String> = setOf(
            // Kill Switch, Self-Healing & Privileges
            "action_emergency_kill_switch",
            KEY_AUTO_HEAL_INTERVAL_MIN,
            KEY_AUTO_MAX_PRIVILEGES_ON_CONNECT,
            KEY_SHIZUKU_PRIORITY_BOOST,
            KEY_LOW_POWER_STANDBY_EXEMPT,
            // Experimental Protection
            KEY_AUTO_HARDEN_PRIVACY_ON_CONNECT,
            // Experimental Shell CLI / SU Bridge
            KEY_SHELL_AUTO_BOOTSTRAP,
            KEY_SU_BRIDGE_ENABLED,
            "action_rebuild_shell_toolkit",
            // Experimental Advanced (Activity Monitor, Live Log, APK Toolkit, Authority, Overrides Reset)
            KEY_AUTHORITY_BOOT_SCAN,
            KEY_AUTO_TRIM_RAM_ON_CONNECT,
            KEY_ACTIVITY_MONITOR_INTERVAL_MS,
            KEY_LIVE_LOG_MAX_LINES,
            KEY_APK_INSTALL_AUTO_GRANT,
            KEY_MONITOR_INCLUDE_KERNEL_THREADS,
            "action_reset_all_overrides"
        )
    }

    private val stateListener: (ShizukuStateMachine.State) -> Unit = {
        if (ShizukuStateMachine.isRunning()) {
            tcpModePreference.icon = maybeGetRestartIcon(KEY_TCP_MODE)
            tcpPortPreference.icon = maybeGetRestartIcon(KEY_TCP_PORT)
        }
    }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        val context = requireContext()

        preferenceManager.setStorageDeviceProtected()
        preferenceManager.sharedPreferencesName = ShizukuSettings.NAME
        preferenceManager.sharedPreferencesMode = Context.MODE_PRIVATE
        setPreferencesFromResource(R.xml.settings, null)

        startOnBootPreference = findPreference(KEY_START_ON_BOOT)!!
        watchdogPreference = findPreference(KEY_WATCHDOG)!!
        tcpModePreference = findPreference(KEY_TCP_MODE)!!
        tcpPortPreference = findPreference(KEY_TCP_PORT)!!
        languagePreference = findPreference(KEY_LANGUAGE)!!
        translationPreference = findPreference(KEY_TRANSLATION)!!
        translationContributorsPreference = findPreference(KEY_TRANSLATION_CONTRIBUTORS)!!
        nightModePreference = findPreference(KEY_NIGHT_MODE)!!
        blackNightThemePreference = findPreference(KEY_BLACK_NIGHT_THEME)!!
        legacyPairingPreference = findPreference(KEY_LEGACY_PAIRING)!!
        advancedCategory = findPreference(KEY_CATEGORY_ADVANCED)!!

        batteryOptimizationListener = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            val accepted = SettingsHelper.isIgnoringBatteryOptimizations(requireContext())
            batteryOptimizationContinuation?.resume(accepted)
        }

        startOnBootPreference.apply {
            if (
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.R ||
                EnvironmentUtils.isTelevision() ||
                EnvironmentUtils.isRooted()
            ) {
                isChecked = ShizukuSettings.getStartOnBoot(context)

                setOnPreferenceChangeListener { _, newValue ->
                    if (newValue is Boolean) {
                        val doToggle = {
                            maybeToggleBatterySensitiveSetting(newValue) { result ->
                                if (result) {
                                    ShizukuSettings.setStartOnBoot(context, newValue)
                                    isChecked = ShizukuSettings.getStartOnBoot(context)
                                }
                            }
                        }

                        // https://r.android.com/2128832
                        if (
                            newValue &&
                            !EnvironmentUtils.isTelevision() &&
                            Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU
                        ) {
                            MaterialAlertDialogBuilder(context)
                                .setTitle(android.R.string.dialog_alert_title)
                                .setMessage(R.string.settings_start_on_boot_bug)
                                .setPositiveButton(android.R.string.ok) { _, _ -> doToggle() }
                                .setNegativeButton(android.R.string.cancel) { _, _ -> isChecked = !newValue }
                                .show()
                        } else { doToggle() }
                    }
                    false
                }
            } else {
                isEnabled = false
                isChecked = false
                summary = context.getString(R.string.settings_start_on_boot_summary)
            }
        }

        watchdogPreference.apply {
            isChecked = ShizukuSettings.isWatchdogRunning()

            setOnPreferenceChangeListener { _, newValue ->
                if (newValue is Boolean) {
                    maybeToggleBatterySensitiveSetting(newValue) { result ->
                        if (result) {
                            ShizukuSettings.setWatchdog(context, newValue)
                            isChecked = newValue
                        }
                    }
                }
                false
            }
        }

        tcpModePreference.apply {
            if (EnvironmentUtils.isTlsSupported()) {
                summary = context.getString(R.string.settings_tcp_mode_summary)
                icon = maybeGetRestartIcon(KEY_TCP_MODE)
                setOnPreferenceChangeListener { _, newValue ->
                    if (newValue is Boolean) {
                        val applyChange: () -> Unit = {
                            ShizukuSettings.setTcpMode(newValue)
                            isChecked = newValue
                            isEnabled = true
                            summary = context.getString(R.string.settings_tcp_mode_summary)
                            icon = maybeGetRestartIcon(KEY_TCP_MODE)
                            tcpPortPreference.isVisible = newValue
                        }
                        
                        if (!newValue && !ShizukuStateMachine.isRunning() && needsRestart(KEY_TCP_MODE, newValue)) {
                            promptStopTcp { applyChange() }
                        } else maybePromptRestart (KEY_TCP_MODE, newValue) { applyChange() }
                    }
                    false
                }
            } else if (EnvironmentUtils.isTelevision()) {
                isEnabled = false
                isChecked = true
            } else {
                isVisible = false
            }
        }

        tcpPortPreference.apply {
            isVisible = tcpModePreference.isVisible && tcpModePreference.isChecked
            icon = maybeGetRestartIcon(KEY_TCP_PORT)

            setOnBindEditTextListener { editText ->
                editText.hint = context.getString(R.string.settings_tcp_port_hint)
                editText.inputType = InputType.TYPE_CLASS_NUMBER
                editText.setSelection(editText.text.length)
            }

            summaryProvider = SummaryProvider<EditTextPreference> { pref ->
                val text = pref.text
                if (text.isNullOrEmpty()) context.getString(R.string.settings_tcp_port_default) else text
            }

            setOnPreferenceChangeListener { _, newValue ->
                val port = (newValue as? String)?.toIntOrNull()
                if (port == null || port in 1..65535) {
                    val applyChange: () -> Unit = {
                        ShizukuSettings.setTcpPort(port)
                        text = port?.toString()
                        icon = maybeGetRestartIcon(KEY_TCP_PORT)
                    }
                    maybePromptRestart (KEY_TCP_PORT, port ?: 5555) { applyChange() }
                } else {
                    SnackbarHelper.show(context, requireView(), context.getString(R.string.snackbar_invalid_port))
                }
                false
            }
        }

        languagePreference.setOnPreferenceChangeListener { _, newValue ->
            if (newValue is String) {
                val locale: Locale = if ("SYSTEM" == newValue) {
                    LocaleDelegate.systemLocale
                } else {
                    Locale.forLanguageTag(newValue)
                }
                LocaleDelegate.defaultLocale = locale
                activity?.recreate()
            }
            true
        }

        setupLocalePreference(languagePreference)

        val themeTogglePref = findPreference<ThemeTogglePreference>("theme_mode_toggle")
        themeTogglePref?.apply {
            val isCurrentlyDark = ResourceUtils.isNightMode(requireContext().resources.configuration)
            isDarkMode = isCurrentlyDark
            onThemeToggled = { nextDark ->
                val targetMode = if (nextDark) AppCompatDelegate.MODE_NIGHT_YES else AppCompatDelegate.MODE_NIGHT_NO
                ShizukuSettings.getPreferences()?.edit()?.putInt(KEY_NIGHT_MODE, targetMode)?.apply()
                nightModePreference.value = targetMode
                AppCompatDelegate.setDefaultNightMode(targetMode)
                activity?.recreate()
            }
        }

        nightModePreference.apply {
            value = ShizukuSettings.getNightMode()
            setOnPreferenceChangeListener { _, value ->
                if (value is Int) {
                    if (ShizukuSettings.getNightMode() != value) {
                        AppCompatDelegate.setDefaultNightMode(value)
                        activity?.recreate()
                    }
                }
                true
            }
        }

        blackNightThemePreference.apply {
            if (ShizukuSettings.getNightMode() != AppCompatDelegate.MODE_NIGHT_NO) {
                isChecked = ThemeHelper.isBlackNightTheme(context)
                setOnPreferenceChangeListener { _, _ ->
                    if (ResourceUtils.isNightMode(context.resources.configuration))
                        activity?.recreate()
                    true
                }
            } else isVisible = false
        }

        translationPreference.apply {
            summary = context.getString(
                R.string.settings_translation_summary,
                moe.shizuku.manager.app.AppExperienceController.getDisplayAppName(context)
            )
            setOnPreferenceClickListener {
                CustomTabsHelper.launchUrlOrCopy(context, context.getString(R.string.translation_url))
                true
            }
        }

        translationContributorsPreference.apply {
            val contributors = context.getString(R.string.translation_contributors).toHtml().toString()
            if (contributors.isNotBlank()) {
                summary = contributors
            } else isVisible = false
        }

        findPreference<IntegerSimpleMenuPreference>(KEY_WATCHDOG_MAX_RESTARTS)?.value =
            ShizukuSettings.getWatchdogMaxRestarts()
        findPreference<MaterialSliderPreference>(KEY_TERMINAL_FONT_SIZE)
            ?.setSliderValue(ShizukuSettings.getTerminalFontSize().toFloat())

        findPreference<TwoStatePreference>(KEY_SU_BRIDGE_ENABLED)?.apply {
            isChecked = ShizukuSettings.isSuBridgeEnabled()
            setOnPreferenceChangeListener { _, newValue ->
                val enabled = newValue as? Boolean ?: return@setOnPreferenceChangeListener false
                lifecycleScope.launch {
                    val (_, msg) = ShellToolkitEngine.setSuBinaryEnabled(enabled)
                    isChecked = enabled
                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                }
                false
            }
        }

        findPreference<TwoStatePreference>(KEY_TERMINAL_PERSIST_HISTORY)?.setOnPreferenceChangeListener { _, _ ->
            if (ShizukuShell.isAvailable()) {
                lifecycleScope.launch { ShellToolkitEngine.ensureBootstrapped(force = true) }
            }
            true
        }

        findPreference<Preference>("action_rebuild_shell_toolkit")?.setOnPreferenceClickListener {
            if (!ShizukuShell.isAvailable()) {
                Toast.makeText(context, R.string.tool_requires_shizuku, Toast.LENGTH_SHORT).show()
                return@setOnPreferenceClickListener true
            }
            Toast.makeText(context, "Rebuilding Shizuku Xtra CLI workspace…", Toast.LENGTH_SHORT).show()
            lifecycleScope.launch {
                val ok = ShellToolkitEngine.ensureBootstrapped(force = true)
                Toast.makeText(
                    context,
                    if (ok) "Rebuilt shz-* tools, sudo, su bridge & Java Binder bridge"
                    else "Failed to rebuild CLI workspace",
                    Toast.LENGTH_LONG
                ).show()
            }
            true
        }

        // App Icon Theme Picker (17 selectable themes synced 1:1 with accent palettes)
        appIconPreference = findPreference("action_app_icon")
        val autoMatchPref = findPreference<TwoStatePreference>(KEY_AUTO_MATCH_ICON_THEME)
        autoMatchPref?.isChecked = ShizukuSettings.isAutoMatchIconThemeEnabled()
        autoMatchPref?.setOnPreferenceChangeListener { _, newValue ->
            val enabled = newValue as? Boolean ?: false
            ShizukuSettings.setAutoMatchIconThemeEnabled(enabled)
            if (enabled) {
                val matched = AppIconManager.syncIconToAccentPalette(
                    context.applicationContext,
                    ShizukuSettings.getAccentPalette()
                )
                refreshAppIconPreferenceSummary()
                if (matched != null) {
                    Toast.makeText(
                        context,
                        "Auto-match ON · Icon synced to ${matched.displayName}",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
            true
        }
        refreshAppIconPreferenceSummary()
        appIconPreference?.setOnPreferenceClickListener {
            val act = activity ?: return@setOnPreferenceClickListener true
            showAppIconChoiceDialog(act, autoMatchPref)
            true
        }

        // Charcoal & Dark Pastel Accent customization — instant hot-reload (+ automatic icon sync)
        findPreference<ListPreference>(KEY_ACCENT_PALETTE)?.setOnPreferenceChangeListener { _, newValue ->
            val palette = newValue as? String
            if (ShizukuSettings.isAutoMatchIconThemeEnabled()) {
                AppIconManager.syncIconToAccentPalette(context.applicationContext, palette)
                refreshAppIconPreferenceSummary()
                activity?.let { AppIconManager.syncTaskDescription(it) }
            }
            view?.post { activity?.recreate() }
            true
        }
        findPreference<TwoStatePreference>(KEY_CHARCOAL_SURFACE)?.setOnPreferenceChangeListener { _, _ ->
            view?.post { activity?.recreate() }
            true
        }
        findPreference<Preference>(KEY_UI_FONT)?.let { fontPref ->
            refreshUiFontPreferenceSummary(fontPref)
            fontPref.setOnPreferenceClickListener {
                showUiFontPickerDialog(context, fontPref)
                true
            }
        }

        // Home Section Visibility & Collapsing manager
        findPreference<Preference>("action_manage_home_sections")?.setOnPreferenceClickListener {
            showManageHomeSectionsDialog(context)
            true
        }
        findPreference<TwoStatePreference>(KEY_CONFIRM_DESTRUCTIVE_ACTIONS)?.apply {
            isChecked = ShizukuSettings.getConfirmDestructiveActions()
            setOnPreferenceChangeListener { _, newValue ->
                if (newValue is Boolean) {
                    ShizukuSettings.setConfirmDestructiveActions(newValue)
                }
                true
            }
        }
        findPreference<TwoStatePreference>(KEY_APP_HAPTIC_FEEDBACK)?.apply {
            isChecked = ShizukuSettings.getAppHapticFeedback()
            setOnPreferenceChangeListener { _, newValue ->
                if (newValue is Boolean) {
                    ShizukuSettings.setAppHapticFeedback(newValue)
                    if (newValue) {
                        view?.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    }
                }
                true
            }
        }

        // App Lock (Biometric + PIN with silent wrong-PIN Standard Shizuku fallback)
        val appLockSwitch = findPreference<TwoStatePreference>(KEY_APP_LOCK_ENABLED)
        val setPinPref = findPreference<Preference>("action_set_app_lock_pin")
        val bioSwitch = findPreference<TwoStatePreference>(KEY_APP_LOCK_BIOMETRIC)

        fun refreshAppLockSummary() {
            appLockSwitch?.isChecked = ShizukuSettings.isAppLockEnabled()
            setPinPref?.summary = if (ShizukuSettings.hasAppLockPin()) {
                "PIN configured · tap to change (wrong PIN silently opens Standard Shizuku)"
            } else {
                "No PIN set yet · tap to create your unlock PIN"
            }
            bioSwitch?.isChecked = ShizukuSettings.isAppLockBiometricEnabled()
            bioSwitch?.isEnabled = ShizukuSettings.isAppLockEnabled()
        }
        refreshAppLockSummary()

        appLockSwitch?.setOnPreferenceChangeListener { _, newValue ->
            val enable = newValue as? Boolean ?: false
            val act = activity ?: return@setOnPreferenceChangeListener false
            if (enable && !ShizukuSettings.hasAppLockPin()) {
                moe.shizuku.manager.app.AppExperienceController.showSetPinDialog(act) { saved ->
                    refreshAppLockSummary()
                    if (!saved) {
                        ShizukuSettings.setAppLockEnabled(false)
                        appLockSwitch.isChecked = false
                    }
                }
                return@setOnPreferenceChangeListener false
            }
            ShizukuSettings.setAppLockEnabled(enable)
            refreshAppLockSummary()
            true
        }

        setPinPref?.setOnPreferenceClickListener {
            val act = activity ?: return@setOnPreferenceClickListener true
            moe.shizuku.manager.app.AppExperienceController.showSetPinDialog(act) {
                refreshAppLockSummary()
            }
            true
        }

        bioSwitch?.setOnPreferenceChangeListener { _, newValue ->
            val enable = newValue as? Boolean ?: true
            ShizukuSettings.setAppLockBiometricEnabled(enable)
            true
        }

        // Native XtraSpace Container Plugin (installable & uninstallable; thick outlined loading bar on install/uninstall)
        val xtraSpacePluginPref = findPreference<PluginTogglePreference>("plugin_xtraspace")
        fun refreshXtraSpacePluginUi() {
            val ctx = context ?: return
            val installed = moe.shizuku.manager.cloner.container.XtraContainerManager.isPluginInstalled(ctx)
            val active = moe.shizuku.manager.cloner.container.XtraContainerManager.isPluginActive(ctx)
            val appCount = moe.shizuku.manager.cloner.container.XtraContainerManager.listContainerApps(ctx).size +
                moe.shizuku.manager.cloner.AppSpaceEngine.getStandaloneCloneRecords().size
            xtraSpacePluginPref?.isToggleChecked = active
            xtraSpacePluginPref?.summary = if (!installed) {
                "Not installed · Tap to install lightweight container plugin"
            } else {
                buildString {
                    append(if (active) "Container: ACTIVE" else "Container: PAUSED")
                    if (appCount > 0) append(" · $appCount app(s)")
                    append(" · Installed · Tap for options")
                }
            }
        }
        refreshXtraSpacePluginUi()
        fun runXtraSpaceInstallFlow(ctx: Context) {
            val overlay = moe.shizuku.manager.plugins.PluginInstallOverlay.show(
                context = ctx,
                pluginTitle = "XtraSpace Container",
                iconRes = R.drawable.ic_app_space_24,
                actionLabel = "Installing…",
                initialDetail = "Preparing zero-user-space container…"
            )
            lifecycleScope.launch {
                val (_, msg) = moe.shizuku.manager.cloner.container.XtraContainerManager.installPlugin(ctx.applicationContext) { pct, stage ->
                    withContext(Dispatchers.Main) { overlay.update(pct, stage) }
                }
                overlay.dismissSafe()
                if (isAdded) {
                    Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
                    refreshXtraSpacePluginUi()
                }
            }
        }
        fun promptAndRunXtraSpaceInstall(ctx: Context) {
            moe.shizuku.manager.cloner.container.XtraContainerManager.showResourceWarningDialog(
                context = ctx,
                title = "Install XtraSpace Container?",
                confirmLabel = "Accept & Install",
                onAccept = { runXtraSpaceInstallFlow(ctx) },
                onAbort = { refreshXtraSpacePluginUi() }
            )
        }
        xtraSpacePluginPref?.onToggleChanged = { enable ->
            val installed = moe.shizuku.manager.cloner.container.XtraContainerManager.isPluginInstalled(context)
            if (enable && !installed) {
                promptAndRunXtraSpaceInstall(context)
            } else {
                moe.shizuku.manager.cloner.container.XtraContainerManager.setPluginActive(context.applicationContext, enable)
                Toast.makeText(
                    context,
                    if (enable) "XtraSpace Container active" else "XtraSpace Container paused (slots freed)",
                    Toast.LENGTH_SHORT
                ).show()
                refreshXtraSpacePluginUi()
            }
        }
        xtraSpacePluginPref?.setOnPreferenceClickListener {
            val ctx = context ?: return@setOnPreferenceClickListener false
            val installed = moe.shizuku.manager.cloner.container.XtraContainerManager.isPluginInstalled(ctx)
            if (!installed) {
                promptAndRunXtraSpaceInstall(ctx)
            } else {
                val opts = arrayOf(
                    "Open XtraSpace Container",
                    "Optimize RAM, Battery & Cache",
                    "Uninstall Plugin"
                )
                com.google.android.material.dialog.MaterialAlertDialogBuilder(ctx)
                    .setIcon(R.drawable.ic_app_space_24)
                    .setTitle("XtraSpace Container")
                    .setItems(opts) { _, which ->
                        when (which) {
                            0 -> startActivity(Intent(ctx, moe.shizuku.manager.cloner.AppSpaceActivity::class.java))
                            1 -> {
                                lifecycleScope.launch {
                                    val summary = moe.shizuku.manager.cloner.container.XtraContainerManager.optimizeResources(ctx.applicationContext)
                                    if (isAdded) Toast.makeText(ctx, summary, Toast.LENGTH_LONG).show()
                                }
                            }
                            2 -> {
                                com.google.android.material.dialog.MaterialAlertDialogBuilder(ctx)
                                    .setTitle("Uninstall XtraSpace Container?")
                                    .setMessage("Stops all container processes, disables XtraSpace components, clears container files, and removes its card from Home.")
                                    .setPositiveButton("Uninstall") { _, _ ->
                                        val overlay = moe.shizuku.manager.plugins.PluginInstallOverlay.show(
                                            context = ctx,
                                            pluginTitle = "XtraSpace Container",
                                            iconRes = R.drawable.ic_app_space_24,
                                            actionLabel = "Uninstalling…",
                                            initialDetail = "Stopping isolated slots…"
                                        )
                                        lifecycleScope.launch {
                                            val (_, msg) = moe.shizuku.manager.cloner.container.XtraContainerManager.uninstallPlugin(
                                                ctx.applicationContext,
                                                wipeContainerData = true
                                            ) { pct, stage ->
                                                withContext(Dispatchers.Main) { overlay.update(pct, stage) }
                                            }
                                            overlay.dismissSafe()
                                            if (isAdded) {
                                                Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
                                                refreshXtraSpacePluginUi()
                                            }
                                        }
                                    }
                                    .setNegativeButton(android.R.string.cancel, null)
                                    .show()
                            }
                        }
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            }
            true
        }

        // Native Shizuku Installer Plugin (installable & uninstallable; switch = default Android installer)
        val installerPluginPref = findPreference<PluginTogglePreference>("plugin_shizuku_installer")
        fun refreshInstallerPluginUi() {
            val ctx = context ?: return
            val installed = moe.shizuku.manager.apk.ShizukuPackageInstaller.isPluginInstalled(ctx)
            val isDefault = moe.shizuku.manager.apk.ShizukuPackageInstaller.isDefaultAndroidInstallerEnabled(ctx)
            installerPluginPref?.isToggleChecked = isDefault
            installerPluginPref?.summary = if (!installed) {
                "Not installed · Tap to install native plugin"
            } else {
                buildString {
                    append(if (isDefault) "Default Android installer: ON" else "Default Android installer: OFF")
                    append(" · Installed · Tap for options")
                }
            }
        }
        refreshInstallerPluginUi()
        fun runInstallerInstallFlow(ctx: Context) {
            val overlay = moe.shizuku.manager.plugins.PluginInstallOverlay.show(
                context = ctx,
                pluginTitle = "Shizuku Installer",
                iconRes = R.drawable.ic_plugin_shizuku_installer,
                actionLabel = "Installing…",
                initialDetail = "Fetching native installer plugin…"
            )
            lifecycleScope.launch {
                var pct = 15
                overlay.update(pct, "Fetching native installer plugin…")
                val (_, msg) = moe.shizuku.manager.apk.ShizukuPackageInstaller.downloadAndInstallNativePlugin(
                    ctx.applicationContext
                ) { step ->
                    pct = (pct + 22).coerceAtMost(95)
                    lifecycleScope.launch(Dispatchers.Main) { overlay.update(pct, step) }
                }
                overlay.update(100, "Finishing installation…")
                kotlinx.coroutines.delay(180L)
                overlay.dismissSafe()
                if (isAdded) {
                    Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show()
                    refreshInstallerPluginUi()
                }
            }
        }
        installerPluginPref?.onToggleChanged = { enable ->
            lifecycleScope.launch {
                val msg = moe.shizuku.manager.apk.ShizukuPackageInstaller.setDefaultAndroidInstaller(context.applicationContext, enable)
                if (isAdded) {
                    Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                    refreshInstallerPluginUi()
                }
            }
        }
        installerPluginPref?.setOnPreferenceClickListener {
            val ctx = context ?: return@setOnPreferenceClickListener false
            val installed = moe.shizuku.manager.apk.ShizukuPackageInstaller.isPluginInstalled(ctx)
            if (!installed) {
                com.google.android.material.dialog.MaterialAlertDialogBuilder(ctx)
                    .setIcon(R.drawable.ic_plugin_shizuku_installer)
                    .setTitle("Shizuku Installer")
                    .setMessage("Install the native Shizuku Installer plugin to handle .apk, .apks, .xapk, and .apkm bundles and show its quick card on Home.")
                    .setPositiveButton("Install Plugin") { _, _ -> runInstallerInstallFlow(ctx) }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            } else {
                val options = arrayOf(
                    "Open Shizuku Installer",
                    "Reinstall / Update Plugin",
                    "Uninstall Plugin"
                )
                com.google.android.material.dialog.MaterialAlertDialogBuilder(ctx)
                    .setIcon(R.drawable.ic_plugin_shizuku_installer)
                    .setTitle("Shizuku Installer")
                    .setItems(options) { _, which ->
                        when (which) {
                            0 -> startActivity(Intent(ctx, moe.shizuku.manager.apk.ShizukuInstallerActivity::class.java))
                            1 -> runInstallerInstallFlow(ctx)
                            2 -> {
                                com.google.android.material.dialog.MaterialAlertDialogBuilder(ctx)
                                    .setTitle("Uninstall Shizuku Installer?")
                                    .setMessage("This reverts Android's default installer, uninstalls the plugin package, and removes its card from Home.")
                                    .setPositiveButton("Uninstall") { _, _ ->
                                        val overlay = moe.shizuku.manager.plugins.PluginInstallOverlay.show(
                                            context = ctx,
                                            pluginTitle = "Shizuku Installer",
                                            iconRes = R.drawable.ic_plugin_shizuku_installer,
                                            actionLabel = "Uninstalling…",
                                            initialDetail = "Removing installer plugin…"
                                        )
                                        lifecycleScope.launch {
                                            overlay.update(45, "Reverting default installer & removing package…")
                                            val (_, msg) = moe.shizuku.manager.apk.ShizukuPackageInstaller.uninstallNativePlugin(ctx.applicationContext)
                                            overlay.update(100, "Uninstalled")
                                            kotlinx.coroutines.delay(160L)
                                            overlay.dismissSafe()
                                            if (isAdded) {
                                                Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show()
                                                refreshInstallerPluginUi()
                                            }
                                        }
                                    }
                                    .setNegativeButton(android.R.string.cancel, null)
                                    .show()
                            }
                        }
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            }
            true
        }

        // Native Shizuku Link Interceptor Plugin (installable & uninstallable; switch = OS link/share intercept)
        val linkPluginPref = findPreference<PluginTogglePreference>("plugin_link_interceptor")
        fun refreshLinkPluginUi() {
            val ctx = context ?: return
            val installed = moe.shizuku.manager.plugins.linkinterceptor.LinkInterceptorEngine.isPluginInstalled(ctx)
            val enabled = moe.shizuku.manager.plugins.linkinterceptor.LinkInterceptorEngine.isInterceptorEnabled(ctx)
            val cleaned = moe.shizuku.manager.plugins.linkinterceptor.LinkInterceptorEngine.getTotalCleanedCount()
            val stripped = moe.shizuku.manager.plugins.linkinterceptor.LinkInterceptorEngine.getTotalTrackersStripped()
            linkPluginPref?.isToggleChecked = enabled
            linkPluginPref?.summary = if (!installed) {
                "Not installed · Tap to install plugin"
            } else {
                buildString {
                    append(if (enabled) "Link intercept: ON" else "Link intercept: OFF")
                    if (cleaned > 0) append(" · $cleaned cleaned ($stripped trackers)")
                    append(" · Installed · Tap for options")
                }
            }
        }
        refreshLinkPluginUi()
        fun runLinkInstallFlow(ctx: Context, autoEnableIntercept: Boolean = false) {
            val overlay = moe.shizuku.manager.plugins.PluginInstallOverlay.show(
                context = ctx,
                pluginTitle = "Shizuku Link Interceptor",
                iconRes = R.drawable.ic_plugin_link_interceptor,
                actionLabel = "Installing…",
                initialDetail = "Registering tracker scrubbing rules…"
            )
            lifecycleScope.launch {
                overlay.update(35, "Configuring URL & Threat Intel filter…")
                kotlinx.coroutines.delay(220L)
                overlay.update(75, "Enabling Link Interceptor components…")
                moe.shizuku.manager.plugins.linkinterceptor.LinkInterceptorEngine.installPlugin()
                if (autoEnableIntercept) {
                    moe.shizuku.manager.plugins.linkinterceptor.LinkInterceptorEngine.setInterceptorEnabled(ctx.applicationContext, true)
                }
                kotlinx.coroutines.delay(200L)
                overlay.update(100, "Installed")
                kotlinx.coroutines.delay(150L)
                overlay.dismissSafe()
                if (isAdded) {
                    refreshLinkPluginUi()
                    Toast.makeText(ctx, "Shizuku Link Interceptor installed", Toast.LENGTH_SHORT).show()
                }
            }
        }
        linkPluginPref?.onToggleChanged = { enable ->
            val installed = moe.shizuku.manager.plugins.linkinterceptor.LinkInterceptorEngine.isPluginInstalled(context)
            if (enable && !installed) {
                runLinkInstallFlow(context, autoEnableIntercept = true)
            } else {
                moe.shizuku.manager.plugins.linkinterceptor.LinkInterceptorEngine.setInterceptorEnabled(context.applicationContext, enable)
                Toast.makeText(
                    context,
                    if (enable) "Link Interceptor active" else "Link Interceptor OS interception paused",
                    Toast.LENGTH_SHORT
                ).show()
                refreshLinkPluginUi()
            }
        }
        linkPluginPref?.setOnPreferenceClickListener {
            val ctx = context ?: return@setOnPreferenceClickListener false
            val installed = moe.shizuku.manager.plugins.linkinterceptor.LinkInterceptorEngine.isPluginInstalled(ctx)
            if (!installed) {
                com.google.android.material.dialog.MaterialAlertDialogBuilder(ctx)
                    .setIcon(R.drawable.ic_plugin_link_interceptor)
                    .setTitle("Shizuku Link Interceptor")
                    .setMessage("Install the Link Interceptor plugin to auto-strip tracking params, unwrap shortlinks, screen URLs against Threat Intel, and add its card to Home.")
                    .setPositiveButton("Install Plugin") { _, _ -> runLinkInstallFlow(ctx, autoEnableIntercept = false) }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            } else {
                val enabled = moe.shizuku.manager.plugins.linkinterceptor.LinkInterceptorEngine.isInterceptorEnabled(ctx)
                val opts = arrayOf(
                    "Open Link Interceptor",
                    "Set as Default Browser",
                    if (enabled) "Disable OS Interception" else "Enable OS Interception",
                    "Uninstall Plugin"
                )
                com.google.android.material.dialog.MaterialAlertDialogBuilder(ctx)
                    .setIcon(R.drawable.ic_plugin_link_interceptor)
                    .setTitle("Shizuku Link Interceptor")
                    .setItems(opts) { _, which ->
                        when (which) {
                            0 -> startActivity(Intent(ctx, moe.shizuku.manager.plugins.linkinterceptor.LinkInterceptorActivity::class.java))
                            1 -> {
                                if (!enabled) {
                                    moe.shizuku.manager.plugins.linkinterceptor.LinkInterceptorEngine.setInterceptorEnabled(ctx.applicationContext, true)
                                    refreshLinkPluginUi()
                                }
                                moe.shizuku.manager.plugins.linkinterceptor.LinkInterceptorEngine.openDefaultBrowserSettings(ctx)
                            }
                            2 -> {
                                moe.shizuku.manager.plugins.linkinterceptor.LinkInterceptorEngine.setInterceptorEnabled(ctx.applicationContext, !enabled)
                                refreshLinkPluginUi()
                            }
                            3 -> {
                                com.google.android.material.dialog.MaterialAlertDialogBuilder(ctx)
                                    .setTitle("Uninstall Link Interceptor?")
                                    .setMessage("This disables OS link interception, clears history, and removes the Link Interceptor card from Home.")
                                    .setPositiveButton("Uninstall") { _, _ ->
                                        val overlay = moe.shizuku.manager.plugins.PluginInstallOverlay.show(
                                            context = ctx,
                                            pluginTitle = "Shizuku Link Interceptor",
                                            iconRes = R.drawable.ic_plugin_link_interceptor,
                                            actionLabel = "Uninstalling…",
                                            initialDetail = "Disabling link handler…"
                                        )
                                        lifecycleScope.launch {
                                            overlay.update(55, "Clearing interception handler & history…")
                                            moe.shizuku.manager.plugins.linkinterceptor.LinkInterceptorEngine.clearHistory()
                                            moe.shizuku.manager.plugins.linkinterceptor.LinkInterceptorEngine.uninstallPlugin(ctx.applicationContext)
                                            kotlinx.coroutines.delay(220L)
                                            overlay.update(100, "Uninstalled")
                                            kotlinx.coroutines.delay(150L)
                                            overlay.dismissSafe()
                                            if (isAdded) {
                                                refreshLinkPluginUi()
                                                Toast.makeText(ctx, "Link Interceptor uninstalled", Toast.LENGTH_SHORT).show()
                                            }
                                        }
                                    }
                                    .setNegativeButton(android.R.string.cancel, null)
                                    .show()
                            }
                        }
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            }
            true
        }

        // Native Clipboard Guardian Plugin (installable & uninstallable; switch = live auto-wipe monitor)
        val clipPluginPref = findPreference<PluginTogglePreference>("plugin_clipboard_guardian")
        fun refreshClipPluginUi() {
            val installed = moe.shizuku.manager.plugins.clipboard.ClipboardGuardianEngine.isPluginInstalled()
            val active = moe.shizuku.manager.plugins.clipboard.ClipboardGuardianService.isRunning ||
                moe.shizuku.manager.plugins.clipboard.ClipboardGuardianEngine.isGuardianEnabled()
            val delaySec = moe.shizuku.manager.plugins.clipboard.ClipboardGuardianEngine.getAutoWipeSeconds()
            clipPluginPref?.isToggleChecked = active
            clipPluginPref?.summary = if (!installed) {
                "Not installed · Tap to install plugin"
            } else {
                buildString {
                    append(if (active) "Auto-wipe monitor: ON (${if (delaySec > 0) "${delaySec}s" else "Manual"})" else "Auto-wipe monitor: OFF")
                    append(" · Installed · Tap for options")
                }
            }
        }
        refreshClipPluginUi()
        fun runClipInstallFlow(ctx: Context, autoStart: Boolean = false) {
            val overlay = moe.shizuku.manager.plugins.PluginInstallOverlay.show(
                context = ctx,
                pluginTitle = "Clipboard Guardian",
                iconRes = R.drawable.ic_plugin_clipboard_guardian,
                actionLabel = "Installing…",
                initialDetail = "Initializing AES-GCM Quick-Vault…"
            )
            lifecycleScope.launch {
                overlay.update(35, "Configuring OTP & secret detection…")
                kotlinx.coroutines.delay(220L)
                overlay.update(75, "Enabling Clipboard Guardian plugin…")
                moe.shizuku.manager.plugins.clipboard.ClipboardGuardianEngine.installPlugin()
                if (autoStart) {
                    moe.shizuku.manager.plugins.clipboard.ClipboardGuardianService.start(ctx.applicationContext)
                }
                kotlinx.coroutines.delay(200L)
                overlay.update(100, "Installed")
                kotlinx.coroutines.delay(150L)
                overlay.dismissSafe()
                if (isAdded) {
                    refreshClipPluginUi()
                    Toast.makeText(ctx, "Clipboard Guardian installed", Toast.LENGTH_SHORT).show()
                }
            }
        }
        clipPluginPref?.onToggleChanged = { enable ->
            val installed = moe.shizuku.manager.plugins.clipboard.ClipboardGuardianEngine.isPluginInstalled()
            if (enable && !installed) {
                runClipInstallFlow(context, autoStart = true)
            } else if (enable) {
                moe.shizuku.manager.plugins.clipboard.ClipboardGuardianService.start(context.applicationContext)
                Toast.makeText(context, "Clipboard Guardian active", Toast.LENGTH_SHORT).show()
                refreshClipPluginUi()
            } else {
                moe.shizuku.manager.plugins.clipboard.ClipboardGuardianService.stop(context.applicationContext)
                Toast.makeText(context, "Clipboard Guardian paused", Toast.LENGTH_SHORT).show()
                refreshClipPluginUi()
            }
        }
        clipPluginPref?.setOnPreferenceClickListener {
            val ctx = context ?: return@setOnPreferenceClickListener false
            val installed = moe.shizuku.manager.plugins.clipboard.ClipboardGuardianEngine.isPluginInstalled()
            if (!installed) {
                com.google.android.material.dialog.MaterialAlertDialogBuilder(ctx)
                    .setIcon(R.drawable.ic_plugin_clipboard_guardian)
                    .setTitle("Clipboard Guardian")
                    .setMessage("Install the Clipboard Guardian plugin to auto-wipe copied OTPs & secrets, lock background apps out of READ_CLIPBOARD via Shizuku, and add its card to Home.")
                    .setPositiveButton("Install Plugin") { _, _ -> runClipInstallFlow(ctx, autoStart = false) }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            } else {
                val opts = arrayOf(
                    "Open Clipboard Guardian",
                    "Wipe Clipboard Now",
                    "Lock Background App Access (Shizuku)",
                    "Uninstall Plugin"
                )
                com.google.android.material.dialog.MaterialAlertDialogBuilder(ctx)
                    .setIcon(R.drawable.ic_plugin_clipboard_guardian)
                    .setTitle("Clipboard Guardian")
                    .setItems(opts) { _, which ->
                        when (which) {
                            0 -> startActivity(Intent(ctx, moe.shizuku.manager.plugins.clipboard.ClipboardGuardianActivity::class.java))
                            1 -> {
                                moe.shizuku.manager.plugins.clipboard.ClipboardGuardianEngine.wipeClipboardNow(ctx.applicationContext)
                                moe.shizuku.manager.plugins.clipboard.ClipboardGuardianEngine.recordWipe(false)
                                Toast.makeText(ctx, "Clipboard wiped cleanly", Toast.LENGTH_SHORT).show()
                            }
                            2 -> {
                                lifecycleScope.launch {
                                    val (_, msg) = moe.shizuku.manager.plugins.clipboard.ClipboardGuardianEngine.lockAllBackgroundUserApps(ctx.applicationContext)
                                    if (isAdded) Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show()
                                }
                            }
                            3 -> {
                                com.google.android.material.dialog.MaterialAlertDialogBuilder(ctx)
                                    .setTitle("Uninstall Clipboard Guardian?")
                                    .setMessage("This stops the clipboard monitor service, wipes the Quick-Vault, and removes the Clipboard Guardian card from Home.")
                                    .setPositiveButton("Uninstall") { _, _ ->
                                        val overlay = moe.shizuku.manager.plugins.PluginInstallOverlay.show(
                                            context = ctx,
                                            pluginTitle = "Clipboard Guardian",
                                            iconRes = R.drawable.ic_plugin_clipboard_guardian,
                                            actionLabel = "Uninstalling…",
                                            initialDetail = "Stopping clipboard monitor…"
                                        )
                                        lifecycleScope.launch {
                                            overlay.update(55, "Wiping encrypted Quick-Vault & stopping service…")
                                            moe.shizuku.manager.plugins.clipboard.ClipboardGuardianEngine.clearVault()
                                            moe.shizuku.manager.plugins.clipboard.ClipboardGuardianEngine.uninstallPlugin(ctx.applicationContext)
                                            kotlinx.coroutines.delay(220L)
                                            overlay.update(100, "Uninstalled")
                                            kotlinx.coroutines.delay(150L)
                                            overlay.dismissSafe()
                                            if (isAdded) {
                                                refreshClipPluginUi()
                                                Toast.makeText(ctx, "Clipboard Guardian uninstalled", Toast.LENGTH_SHORT).show()
                                            }
                                        }
                                    }
                                    .setNegativeButton(android.R.string.cancel, null)
                                    .show()
                            }
                        }
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            }
            true
        }

        // Native AI Agent Bridge Plugin (Android 16+ Gemini AppFunctions + universal on-device AI console)
        val aiAgentPref = findPreference<PluginTogglePreference>("plugin_ai_agent")
        fun refreshAiAgentPluginUi() {
            val installed = moe.shizuku.manager.plugins.aiagent.AiAgentBridgeEngine.isPluginInstalled()
            val enabled = moe.shizuku.manager.plugins.aiagent.AiAgentBridgeEngine.isBridgeEnabled()
            val calls = moe.shizuku.manager.plugins.aiagent.AiAgentBridgeEngine.getTotalCalls()
            aiAgentPref?.isToggleChecked = enabled
            aiAgentPref?.summary = if (!installed) {
                "Not installed · Tap to install on-device AI & Gemini AppFunctions bridge"
            } else {
                buildString {
                    append(if (enabled) "Bridge: LIVE" else "Bridge: PAUSED")
                    if (calls > 0) append(" · $calls call${if (calls == 1) "" else "s"}")
                    append(" · Installed · Tap for options")
                }
            }
        }
        refreshAiAgentPluginUi()
        fun runAiAgentInstallFlow(ctx: Context, enableNow: Boolean = true) {
            val overlay = moe.shizuku.manager.plugins.PluginInstallOverlay.show(
                context = ctx,
                pluginTitle = "AI Agent Bridge",
                iconRes = R.drawable.ic_plugin_ai_agent,
                actionLabel = "Installing…",
                initialDetail = "Registering on-device AI tool dispatcher…"
            )
            lifecycleScope.launch {
                overlay.update(40, "Binding diagnostics, automations & module endpoints…")
                kotlinx.coroutines.delay(220L)
                overlay.update(80, "Activating AI Agent Bridge plugin…")
                moe.shizuku.manager.plugins.aiagent.AiAgentBridgeEngine.installPlugin()
                moe.shizuku.manager.plugins.aiagent.AiAgentBridgeEngine.setBridgeEnabled(enableNow)
                kotlinx.coroutines.delay(200L)
                overlay.update(100, "Installed")
                kotlinx.coroutines.delay(150L)
                overlay.dismissSafe()
                if (isAdded) {
                    refreshAiAgentPluginUi()
                    Toast.makeText(ctx, "AI Agent Bridge installed", Toast.LENGTH_SHORT).show()
                }
            }
        }
        aiAgentPref?.onToggleChanged = { enable ->
            val ctx = context
            if (ctx != null) {
                if (!moe.shizuku.manager.plugins.aiagent.AiAgentBridgeEngine.isPluginInstalled()) {
                    if (enable) {
                        runAiAgentInstallFlow(ctx, enableNow = true)
                    } else {
                        refreshAiAgentPluginUi()
                    }
                } else {
                    moe.shizuku.manager.plugins.aiagent.AiAgentBridgeEngine.setBridgeEnabled(enable)
                    Toast.makeText(
                        ctx,
                        if (enable) "AI Agent Bridge enabled" else "AI Agent Bridge paused",
                        Toast.LENGTH_SHORT
                    ).show()
                    refreshAiAgentPluginUi()
                }
            }
        }
        aiAgentPref?.setOnPreferenceClickListener {
            val ctx = context ?: return@setOnPreferenceClickListener false
            val installed = moe.shizuku.manager.plugins.aiagent.AiAgentBridgeEngine.isPluginInstalled()
            if (!installed) {
                com.google.android.material.dialog.MaterialAlertDialogBuilder(ctx)
                    .setIcon(R.drawable.ic_plugin_ai_agent)
                    .setTitle("AI Agent Bridge")
                    .setMessage(
                        "Install the AI Agent Bridge plugin so Gemini (Android 16+ AppFunctions) and on-device AI tools can inspect Shizuku status, run diagnostics & auto-fix, execute your automations, control modules, and open pairing/module screens with full granular permission controls."
                    )
                    .setPositiveButton("Install Plugin") { _, _ -> runAiAgentInstallFlow(ctx, enableNow = true) }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            } else {
                val enabled = moe.shizuku.manager.plugins.aiagent.AiAgentBridgeEngine.isBridgeEnabled()
                val opts = arrayOf(
                    "Open AI Agent Bridge",
                    if (enabled) "Pause AI Access" else "Enable AI Access",
                    "Uninstall Plugin"
                )
                com.google.android.material.dialog.MaterialAlertDialogBuilder(ctx)
                    .setIcon(R.drawable.ic_plugin_ai_agent)
                    .setTitle("AI Agent Bridge")
                    .setItems(opts) { _, which ->
                        when (which) {
                            0 -> startActivity(Intent(ctx, moe.shizuku.manager.plugins.aiagent.AiAgentBridgeActivity::class.java))
                            1 -> {
                                moe.shizuku.manager.plugins.aiagent.AiAgentBridgeEngine.setBridgeEnabled(!enabled)
                                refreshAiAgentPluginUi()
                                Toast.makeText(
                                    ctx,
                                    if (!enabled) "AI Agent Bridge enabled" else "AI Agent Bridge paused",
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                            2 -> {
                                com.google.android.material.dialog.MaterialAlertDialogBuilder(ctx)
                                    .setTitle("Uninstall AI Agent Bridge?")
                                    .setMessage("This revokes AI agent access, clears the agent audit log, and removes the AI Agent Bridge card from Home.")
                                    .setPositiveButton("Uninstall") { _, _ ->
                                        val overlay = moe.shizuku.manager.plugins.PluginInstallOverlay.show(
                                            context = ctx,
                                            pluginTitle = "AI Agent Bridge",
                                            iconRes = R.drawable.ic_plugin_ai_agent,
                                            actionLabel = "Uninstalling…",
                                            initialDetail = "Revoking AI agent endpoints…"
                                        )
                                        lifecycleScope.launch {
                                            overlay.update(60, "Clearing audit log & removing plugin…")
                                            moe.shizuku.manager.plugins.aiagent.AiAgentBridgeEngine.uninstallPlugin()
                                            kotlinx.coroutines.delay(220L)
                                            overlay.update(100, "Uninstalled")
                                            kotlinx.coroutines.delay(150L)
                                            overlay.dismissSafe()
                                            if (isAdded) {
                                                refreshAiAgentPluginUi()
                                                Toast.makeText(ctx, "AI Agent Bridge uninstalled", Toast.LENGTH_SHORT).show()
                                            }
                                        }
                                    }
                                    .setNegativeButton(android.R.string.cancel, null)
                                    .show()
                            }
                        }
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            }
            true
        }

        // About entry — tapping opens AboutActivity (5-tapping the About header card switches Standard <-> Xtra)
        val openAboutPref = findPreference<Preference>("action_open_about")
        val isStdInit = moe.shizuku.manager.app.AppExperienceController.isEffectiveStandardMode()
        openAboutPref?.title = "About"
        openAboutPref?.summary = if (isStdInit) {
            "App info, service status and official links"
        } else {
            "App info, Shell 2000 report and official links"
        }
        openAboutPref?.setOnPreferenceClickListener {
            startActivity(Intent(context, moe.shizuku.manager.about.AboutActivity::class.java))
            true
        }

        // Self-Healing & Privileges actionable settings
        killSwitchPref = findPreference("action_emergency_kill_switch")
        killSwitchPref?.setOnPreferenceClickListener {
            val act = activity as? androidx.appcompat.app.AppCompatActivity
            if (act != null) {
                KillSwitchFlowController.openEntry(act) {
                    applyExperimentalSettingsState()
                }
            }
            true
        }
        findPreference<MaterialSliderPreference>(KEY_AUTO_HEAL_INTERVAL_MIN)?.setOnPreferenceChangeListener { _, newValue ->
            val min = (newValue as? String)?.toIntOrNull() ?: 30
            view?.post { HealthCheckWorker.syncSchedule(context.applicationContext) }
            Toast.makeText(context, "Self-healing interval updated to ${min}m", Toast.LENGTH_SHORT).show()
            true
        }

        findPreference<TwoStatePreference>(KEY_AUTO_SYNC_THREAT_LISTS)?.setOnPreferenceChangeListener { _, _ ->
            view?.post { moe.shizuku.manager.protection.ThreatFeedSyncWorker.syncSchedule(context.applicationContext) }
            true
        }

        findPreference<TwoStatePreference>(KEY_SHIZUKU_PRIORITY_BOOST)?.setOnPreferenceChangeListener { _, newValue ->
            if (newValue == true && ShizukuShell.isAvailable()) {
                lifecycleScope.launch {
                    val proof = PrivilegeEscalator.optimizeShizukuSystemPriority(context.applicationContext)
                    Toast.makeText(
                        context,
                        "Priority boosted (bucket=${proof.standbyBucket}, oom=${proof.oomScoreAdj}, nice=${proof.niceLevel})",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
            true
        }

        findPreference<TwoStatePreference>(KEY_LOW_POWER_STANDBY_EXEMPT)?.setOnPreferenceChangeListener { _, newValue ->
            if (newValue == true && ShizukuShell.isAvailable()) {
                lifecycleScope.launch {
                    PrivilegeEscalator.optimizeShizukuSystemPriority(context.applicationContext)
                    Toast.makeText(context, "Low-Power Standby and Doze exemption applied", Toast.LENGTH_SHORT).show()
                }
            }
            true
        }

        findPreference<ListPreference>(KEY_PREFERRED_DNS_PRESET_ID)?.let { dnsPref ->
            val addCustomSentinel = "__add_custom_dns__"
            val removeCustomSentinel = "__remove_custom_dns__"

            fun refreshDnsPreferenceEntries(selectId: String? = null) {
                val dnsPresets = moe.shizuku.manager.protection.TrackerCatalog.getAllDnsPresets()
                    .filter { it.mode == "hostname" && it.hostname.isNotBlank() }
                val hasCustom = dnsPresets.any { it.isCustom }

                val entryLabels = dnsPresets.map { p ->
                    if (p.isCustom) "${p.title} · Custom (${p.hostname})" else "${p.title} (${p.hostname})"
                }.toMutableList()
                val entryIds = dnsPresets.map { it.id }.toMutableList()

                entryLabels.add("+ Add Custom DNS…")
                entryIds.add(addCustomSentinel)
                if (hasCustom) {
                    entryLabels.add("Manage / Remove Custom DNS…")
                    entryIds.add(removeCustomSentinel)
                }

                dnsPref.entries = entryLabels.toTypedArray()
                dnsPref.entryValues = entryIds.toTypedArray()

                val savedId = (selectId ?: ShizukuSettings.getPreferredDnsPresetId())
                    .takeIf { id -> dnsPresets.any { it.id == id } }
                    ?: dnsPresets.firstOrNull { it.id == "adguard" }?.id
                    ?: dnsPresets.first().id
                dnsPref.value = savedId
                dnsPref.summaryProvider = SummaryProvider<ListPreference> { pref ->
                    val liveList = moe.shizuku.manager.protection.TrackerCatalog.getAllDnsPresets()
                    val chosen = liveList.firstOrNull { it.id == pref.value }
                    if (chosen != null) "${chosen.title} · ${chosen.hostname}" else pref.entry ?: "Not set"
                }
            }

            fun showAddCustomDnsDialog() {
                val ctx = context ?: return
                val dp = ctx.resources.displayMetrics.density
                fun d(v: Int) = (v * dp).toInt()

                val wrap = android.widget.LinearLayout(ctx).apply {
                    orientation = android.widget.LinearLayout.VERTICAL
                    setPadding(d(22), d(12), d(22), d(6))
                }

                val hostTil = com.google.android.material.textfield.TextInputLayout(
                    ctx,
                    null,
                    com.google.android.material.R.attr.textInputOutlinedStyle
                ).apply {
                    hint = "Private DNS Hostname (DoT)"
                    helperText = "e.g. dns.google, myid.dns.nextdns.io, or your own DoT domain"
                    setBoxCornerRadii(d(16).toFloat(), d(16).toFloat(), d(16).toFloat(), d(16).toFloat())
                }
                val hostInput = com.google.android.material.textfield.TextInputEditText(hostTil.context).apply {
                    inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI
                    isSingleLine = true
                }
                hostTil.addView(hostInput)
                wrap.addView(hostTil)

                val autoRow = android.widget.LinearLayout(ctx).apply {
                    orientation = android.widget.LinearLayout.HORIZONTAL
                    gravity = android.view.Gravity.CENTER_VERTICAL
                    setPadding(d(2), d(14), d(2), d(6))
                }
                val autoTextCol = android.widget.LinearLayout(ctx).apply {
                    orientation = android.widget.LinearLayout.VERTICAL
                    layoutParams = android.widget.LinearLayout.LayoutParams(
                        0,
                        android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
                        1f
                    ).apply { marginEnd = d(12) }
                }
                autoTextCol.addView(android.widget.TextView(ctx).apply {
                    text = "Auto-resolve DNS name"
                    textSize = 14f
                    setTypeface(typeface, android.graphics.Typeface.BOLD)
                })
                autoTextCol.addView(android.widget.TextView(ctx).apply {
                    text = "Resolves the domain & TLS cert to detect its name automatically"
                    textSize = 11.5f
                    alpha = 0.72f
                })
                val autoSwitch = com.google.android.material.materialswitch.MaterialSwitch(ctx).apply {
                    isChecked = true
                }
                autoRow.addView(autoTextCol)
                autoRow.addView(autoSwitch)
                wrap.addView(autoRow)

                val nameTil = com.google.android.material.textfield.TextInputLayout(
                    ctx,
                    null,
                    com.google.android.material.R.attr.textInputOutlinedStyle
                ).apply {
                    hint = "Custom DNS Name"
                    helperText = "Shown in Preferred DNS profile & Quick DNS pickers"
                    setBoxCornerRadii(d(16).toFloat(), d(16).toFloat(), d(16).toFloat(), d(16).toFloat())
                    layoutParams = android.widget.LinearLayout.LayoutParams(
                        android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                        android.view.ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = d(8) }
                    visibility = View.GONE
                }
                val nameInput = com.google.android.material.textfield.TextInputEditText(nameTil.context).apply {
                    inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_WORDS
                    isSingleLine = true
                }
                nameTil.addView(nameInput)
                wrap.addView(nameTil)

                val statusTv = android.widget.TextView(ctx).apply {
                    textSize = 12f
                    setPadding(d(4), d(10), d(4), d(2))
                    visibility = View.GONE
                }
                wrap.addView(statusTv)

                autoSwitch.setOnCheckedChangeListener { _, checked ->
                    nameTil.visibility = if (checked) View.GONE else View.VISIBLE
                    if (!checked) {
                        nameInput.requestFocus()
                    }
                }

                val dlg = com.google.android.material.dialog.MaterialAlertDialogBuilder(ctx)
                    .setTitle("Add Custom Private DNS")
                    .setView(android.widget.ScrollView(ctx).apply { addView(wrap) })
                    .setPositiveButton("Resolve & Add", null)
                    .setNegativeButton(android.R.string.cancel, null)
                    .create()

                dlg.setOnShowListener {
                    moe.shizuku.manager.app.AppFontHelper.applyToView(ctx, dlg.window?.decorView)
                    val posBtn = dlg.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE)
                    autoSwitch.setOnCheckedChangeListener { _, checked ->
                        nameTil.visibility = if (checked) View.GONE else View.VISIBLE
                        posBtn.text = if (checked) "Resolve & Add" else "Add DNS"
                        if (!checked) nameInput.requestFocus()
                    }
                    posBtn.setOnClickListener {
                        val rawHost = hostInput.text?.toString().orEmpty()
                        val cleanHost = moe.shizuku.manager.protection.TrackerCatalog.normalizeDnsHostname(rawHost)
                        if (!moe.shizuku.manager.protection.TrackerCatalog.isValidDnsHostname(cleanHost)) {
                            hostTil.error = "Enter a valid domain (e.g. dns.example.com)"
                            return@setOnClickListener
                        }
                        hostTil.error = null

                        if (!autoSwitch.isChecked) {
                            val manualName = nameInput.text?.toString()?.trim().orEmpty()
                            if (manualName.isEmpty()) {
                                nameTil.error = "Enter a name or enable Auto-resolve"
                                return@setOnClickListener
                            }
                            nameTil.error = null
                            val added = moe.shizuku.manager.protection.TrackerCatalog.addCustomDnsPreset(manualName, cleanHost)
                            ShizukuSettings.setPreferredDnsPresetId(added.id)
                            refreshDnsPreferenceEntries(added.id)
                            dlg.dismiss()
                            Toast.makeText(ctx, "Added & selected: ${added.title} (${added.hostname})", Toast.LENGTH_LONG).show()
                        } else {
                            posBtn.isEnabled = false
                            statusTv.visibility = View.VISIBLE
                            statusTv.text = "Resolving $cleanHost & inspecting TLS (port 853)…"
                            lifecycleScope.launch {
                                val res = moe.shizuku.manager.protection.TrackerCatalog.resolveDnsHostname(cleanHost)
                                if (!isAdded) return@launch
                                posBtn.isEnabled = true
                                if (!res.ok) {
                                    statusTv.text = res.error
                                    hostTil.error = res.error
                                } else {
                                    val added = moe.shizuku.manager.protection.TrackerCatalog.addCustomDnsPreset(
                                        res.resolvedName,
                                        res.normalizedHost
                                    )
                                    ShizukuSettings.setPreferredDnsPresetId(added.id)
                                    refreshDnsPreferenceEntries(added.id)
                                    dlg.dismiss()
                                    val dotNote = if (res.dotPort853Reachable) "DoT verified" else "IP ${res.resolvedIp}"
                                    Toast.makeText(
                                        ctx,
                                        "Resolved & added: ${added.title} ($dotNote)",
                                        Toast.LENGTH_LONG
                                    ).show()
                                }
                            }
                        }
                    }
                }
                dlg.show()
            }

            fun showRemoveCustomDnsDialog() {
                val ctx = context ?: return
                val customs = moe.shizuku.manager.protection.TrackerCatalog.getCustomDnsPresets()
                if (customs.isEmpty()) {
                    Toast.makeText(ctx, "No custom DNS profiles saved", Toast.LENGTH_SHORT).show()
                    return
                }
                val labels = customs.map { "${it.title} (${it.hostname})" }.toTypedArray()
                com.google.android.material.dialog.MaterialAlertDialogBuilder(ctx)
                    .setTitle("Remove Custom DNS Profile")
                    .setItems(labels) { _, which ->
                        val target = customs.getOrNull(which) ?: return@setItems
                        moe.shizuku.manager.protection.TrackerCatalog.removeCustomDnsPreset(target.id)
                        if (ShizukuSettings.getPreferredDnsPresetId() == target.id) {
                            ShizukuSettings.setPreferredDnsPresetId("adguard")
                        }
                        refreshDnsPreferenceEntries()
                        Toast.makeText(ctx, "Removed ${target.title}", Toast.LENGTH_SHORT).show()
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            }

            refreshDnsPreferenceEntries()
            dnsPref.setOnPreferenceChangeListener { _, newValue ->
                val id = newValue as? String ?: return@setOnPreferenceChangeListener false
                when (id) {
                    addCustomSentinel -> {
                        showAddCustomDnsDialog()
                        false
                    }
                    removeCustomSentinel -> {
                        showRemoveCustomDnsDialog()
                        false
                    }
                    else -> {
                        ShizukuSettings.setPreferredDnsPresetId(id)
                        val chosen = moe.shizuku.manager.protection.TrackerCatalog.getAllDnsPresets()
                            .firstOrNull { it.id == id }
                        if (chosen != null) {
                            Toast.makeText(
                                context,
                                "Preferred DNS profile: ${chosen.title}",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                        true
                    }
                }
            }
        }

        legacyPairingPreference.apply {
            isVisible = !EnvironmentUtils.isTelevision()
        }

        // Keep Advanced category visible because it hosts Runtime, Diagnostics & Reset tools
        advancedCategory.isVisible = true

        setupAdvancedRuntimeActions(context)
        applyExperimentalSettingsState()
    }

    private fun showAppIconChoiceDialog(act: android.app.Activity, autoMatchPref: TwoStatePreference?) {
        val dp = act.resources.displayMetrics.density
        fun d(v: Int) = (v * dp).toInt()

        val primary = com.google.android.material.color.MaterialColors.getColor(
            act, androidx.appcompat.R.attr.colorPrimary, 0xFF6B7AE8.toInt()
        )
        val primaryLight = androidx.core.graphics.ColorUtils.blendARGB(primary, android.graphics.Color.WHITE, 0.32f)
        val container = com.google.android.material.color.MaterialColors.getColor(
            act, com.google.android.material.R.attr.colorPrimaryContainer, 0x336B7AE8
        )
        val cardBg = com.google.android.material.color.MaterialColors.getColor(
            act, com.google.android.material.R.attr.colorSurfaceContainerLow, 0xFF191C24.toInt()
        )
        val onSurface = com.google.android.material.color.MaterialColors.getColor(
            act, com.google.android.material.R.attr.colorOnSurface, android.graphics.Color.WHITE
        )
        val onSurfaceVar = com.google.android.material.color.MaterialColors.getColor(
            act, com.google.android.material.R.attr.colorOnSurfaceVariant, 0xFFA3AAB5.toInt()
        )

        val root = android.widget.LinearLayout(act).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(d(20), d(18), d(20), d(10))
        }
        root.addView(android.widget.TextView(act).apply {
            text = "App Icon"
            textSize = 20f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(onSurface)
            setPadding(d(4), 0, d(4), d(2))
        })
        root.addView(android.widget.TextView(act).apply {
            text = "Choose how to customize your launcher icon"
            textSize = 13f
            setTextColor(onSurfaceVar)
            setPadding(d(4), 0, d(4), d(14))
        })

        var dialogRef: androidx.appcompat.app.AlertDialog? = null

        fun buildOptionCard(
            title: String,
            subtitle: String,
            badgeText: String,
            leadingView: View,
            onClick: () -> Unit
        ): com.google.android.material.card.MaterialCardView {
            val card = com.google.android.material.card.MaterialCardView(act).apply {
                radius = d(26).toFloat()
                cardElevation = 0f
                strokeWidth = 0
                setCardBackgroundColor(cardBg)
                isClickable = true
                isFocusable = true
                layoutParams = android.widget.LinearLayout.LayoutParams(
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                    android.view.ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = d(10) }
                setOnClickListener {
                    dialogRef?.dismiss()
                    onClick()
                }
            }
            val row = android.widget.LinearLayout(act).apply {
                orientation = android.widget.LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                setPadding(d(16), d(14), d(16), d(14))
            }
            val col = android.widget.LinearLayout(act).apply {
                orientation = android.widget.LinearLayout.VERTICAL
                layoutParams = android.widget.LinearLayout.LayoutParams(0, android.view.ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = d(14)
                    marginEnd = d(8)
                }
            }
            val titleRow = android.widget.LinearLayout(act).apply {
                orientation = android.widget.LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
            }
            titleRow.addView(android.widget.TextView(act).apply {
                text = title
                textSize = 15.5f
                typeface = android.graphics.Typeface.DEFAULT_BOLD
                setTextColor(onSurface)
                layoutParams = android.widget.LinearLayout.LayoutParams(
                    android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
                    android.view.ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = d(8) }
            })
            titleRow.addView(android.widget.TextView(act).apply {
                text = badgeText
                textSize = 10f
                typeface = android.graphics.Typeface.DEFAULT_BOLD
                setTextColor(primaryLight)
                setPadding(d(8), d(2), d(8), d(2))
                background = android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.RECTANGLE
                    cornerRadius = 999f
                    setColor(androidx.core.graphics.ColorUtils.setAlphaComponent(primary, 36))
                }
            })
            col.addView(titleRow)
            col.addView(android.widget.TextView(act).apply {
                text = subtitle
                textSize = 12.5f
                setTextColor(onSurfaceVar)
                setPadding(0, d(3), 0, 0)
            })
            row.addView(leadingView)
            row.addView(col)
            card.addView(row)
            return card
        }

        val current = AppIconManager.getCurrentOption(act)
        val shape = AppIconManager.IconPreviewShape.fromId(ShizukuSettings.getIconPreviewShape())

        val studioIconWrap = android.widget.FrameLayout(act).apply {
            layoutParams = android.widget.LinearLayout.LayoutParams(d(50), d(50))
            background = android.graphics.drawable.GradientDrawable().apply {
                this.shape = android.graphics.drawable.GradientDrawable.OVAL
                setColor(container)
            }
            addView(android.widget.ImageView(act).apply {
                setImageResource(R.drawable.ic_overlay_studio_24)
                setColorFilter(primaryLight)
                layoutParams = android.widget.FrameLayout.LayoutParams(d(26), d(26), android.view.Gravity.CENTER)
            })
        }

        val galleryIconView = android.widget.ImageView(act).apply {
            layoutParams = android.widget.LinearLayout.LayoutParams(d(50), d(50))
            scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
            val bmp = AppIconManager.renderShapedPreviewBitmap(act, current.previewRes, shape, 200)
            if (bmp != null) setImageBitmap(bmp) else setImageResource(current.previewRes)
        }

        root.addView(
            buildOptionCard(
                title = "Icon Studio",
                subtitle = "Shape, colors, borders, and badges",
                badgeText = "CUSTOM",
                leadingView = studioIconWrap
            ) {
                moe.shizuku.manager.cloner.ShortcutIconStudio.showNativeAppIconStudioDialog(act) {
                    // Manual custom Icon Studio icon takes priority over Auto-Match
                    ShizukuSettings.setAutoMatchIconThemeEnabled(false)
                    autoMatchPref?.isChecked = false
                    refreshAppIconPreferenceSummary()
                }
            }
        )
        root.addView(
            buildOptionCard(
                title = "Icon Gallery",
                subtitle = "21 built-in launcher icon themes",
                badgeText = "PRESETS",
                leadingView = galleryIconView
            ) {
                AppIconManager.showIconPickerDialog(act) {
                    moe.shizuku.manager.cloner.ShortcutIconStudio.clearCustomNativeIcon(act)
                    autoMatchPref?.isChecked = ShizukuSettings.isAutoMatchIconThemeEnabled()
                    refreshAppIconPreferenceSummary()
                }
            }
        )

        val scrollWrap = android.widget.ScrollView(act).apply {
            isVerticalScrollBarEnabled = true
            addView(root)
        }

        dialogRef = MaterialAlertDialogBuilder(act)
            .setView(scrollWrap)
            .setNegativeButton("Cancel", null)
            .create()
        dialogRef?.setOnShowListener {
            moe.shizuku.manager.app.AppFontHelper.applyToView(act, dialogRef?.window?.decorView)
        }
        dialogRef?.show()
    }

    private fun refreshAppIconPreferenceSummary() {
        val pref = appIconPreference ?: return
        val ctx = context ?: return
        val isStd = moe.shizuku.manager.app.AppExperienceController.isEffectiveStandardMode()
        val autoMatch = !isStd && ShizukuSettings.isAutoMatchIconThemeEnabled()
        val current = when {
            isStd -> AppIconManager.STANDARD_OPTION
            autoMatch -> AppIconManager.getOptionForAccentPalette(ShizukuSettings.getAccentPalette(), ctx)
            else -> AppIconManager.getCurrentOption(ctx)
        }
        // When Auto-Match Icon with Theme is ON, strictly show the exact theme-matched icon
        // and never allow a stale Icon Studio bitmap to override it.
        val customBmp = if (isStd || autoMatch) {
            null
        } else {
            moe.shizuku.manager.cloner.ShortcutIconStudio.loadCustomNativeIconBitmap(ctx)
        }
        val label = if (customBmp != null) "${current.displayName} · Icon Studio" else current.displayName
        pref.updatePreview(current.previewRes, label, customBmp)
    }

    private fun refreshUiFontPreferenceSummary(pref: Preference) {
        val ctx = context ?: return
        val entries = ctx.resources.getStringArray(R.array.ui_font_entries)
        val values = ctx.resources.getStringArray(R.array.ui_font_values)
        val currentId = ShizukuSettings.getUiFont()
        val idx = values.indexOf(currentId).coerceAtLeast(0)
        val label = entries.getOrElse(idx) { "System Default" }
        pref.summary = if (moe.shizuku.manager.app.AppFontHelper.isDefaultSystem(currentId)) {
            label
        } else {
            moe.shizuku.manager.app.AppFontHelper.formatInFont(ctx, label, currentId)
        }
    }

    private fun showUiFontPickerDialog(context: Context, pref: Preference) {
        val entries = context.resources.getStringArray(R.array.ui_font_entries)
        val values = context.resources.getStringArray(R.array.ui_font_values)
        val currentId = ShizukuSettings.getUiFont()
        val checkedIdx = values.indexOf(currentId).coerceAtLeast(0)

        val adapter = object : android.widget.ArrayAdapter<String>(
            context,
            android.R.layout.select_dialog_singlechoice,
            entries
        ) {
            override fun getView(
                position: Int,
                convertView: View?,
                parent: android.view.ViewGroup
            ): View {
                val view = super.getView(position, convertView, parent)
                view.setTag(R.id.tag_font_preview_skip, true)
                val tv = view.findViewById<android.widget.TextView>(android.R.id.text1)
                if (tv != null) {
                    val fontId = values.getOrElse(position) { moe.shizuku.manager.app.AppFontHelper.FONT_SYSTEM }
                    val style = if (moe.shizuku.manager.app.AppFontHelper.isForcedBold(fontId)) {
                        android.graphics.Typeface.BOLD
                    } else {
                        android.graphics.Typeface.NORMAL
                    }
                    tv.setTag(R.id.tag_font_preview_skip, true)
                    tv.typeface = moe.shizuku.manager.app.AppFontHelper.resolveStyledTypeface(context, fontId, style)
                    tv.paint.isFakeBoldText = fontId == moe.shizuku.manager.app.AppFontHelper.FONT_BOLD_STUDIO
                    tv.textSize = 16.5f
                }
                return view
            }
        }

        val dlg = MaterialAlertDialogBuilder(context)
            .setTitle("App Font")
            .setSingleChoiceItems(adapter, checkedIdx) { dialog, which ->
                val chosenId = values.getOrElse(which) { moe.shizuku.manager.app.AppFontHelper.FONT_SYSTEM }
                ShizukuSettings.setUiFont(chosenId)
                refreshUiFontPreferenceSummary(pref)
                dialog.dismiss()
                moe.shizuku.manager.app.AppFontHelper.onFontChanged(context)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        dlg.setOnShowListener {
            moe.shizuku.manager.app.AppFontHelper.applyToView(context, dlg.window?.decorView)
        }
        dlg.show()
    }

    private fun setupAdvancedRuntimeActions(context: Context) {
        findPreference<MaterialSliderPreference>(KEY_SHELL_TIMEOUT_SEC)?.setOnPreferenceChangeListener { _, newValue ->
            val sec = (newValue as? String)?.toIntOrNull() ?: 20
            Toast.makeText(context, "Shell timeout updated to ${sec}s", Toast.LENGTH_SHORT).show()
            true
        }

        findPreference<TwoStatePreference>(KEY_AUTO_HIBERNATE_ON_CONNECT)?.setOnPreferenceChangeListener { _, newValue ->
            val enabled = newValue as? Boolean ?: false
            val count = AppFreezerManager.getManagedFreezeList().size
            Toast.makeText(
                context,
                if (enabled) "Auto-hibernate enabled ($count managed apps)"
                else "Auto-hibernate disabled",
                Toast.LENGTH_SHORT
            ).show()
            true
        }

        findPreference<Preference>("action_export_diagnostics")?.setOnPreferenceClickListener {
            Toast.makeText(context, "Generating diagnostics bundle…", Toast.LENGTH_SHORT).show()
            lifecycleScope.launch {
                val appCtx = context.applicationContext
                val result = withContext(Dispatchers.IO) {
                    runCatching {
                        val health = HealthMonitorEngine.runFullHealthCheck(appCtx)
                        val priv = PrivilegeEscalator.inspectPrivilegeLevel(appCtx)
                        val logs = DiagnosticsLogStore.getEntries()
                        val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                        val report = buildString {
                            appendLine("=== Shizuku Xtra Diagnostics Bundle ===")
                            appendLine("Timestamp: $ts")
                            appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE} / SDK ${Build.VERSION.SDK_INT})")
                            val uid = runCatching { if (ShizukuShell.isAvailable()) rikka.shizuku.Shizuku.getUid() else -1 }.getOrDefault(-1)
                            appendLine("Shizuku Running: ${ShizukuStateMachine.isRunning()} | UID: $uid | Root: ${ShizukuShell.isRoot()}")
                            appendLine("Privilege Tier: ${priv.tierLabel} (${priv.grantedPermissionsCount}/${priv.totalPermissionsChecked} grants, Doze=${priv.dozeWhitelisted}, PhantomUnlimited=${priv.phantomKillerDisabled})")
                            appendLine("Shell Timeout: ${ShizukuSettings.getShellTimeoutMs() / 1000}s")
                            appendLine("Firewall Master: ${FirewallManager.isMasterEnabled()} (${FirewallManager.getBlockedPackages().size} blocked)")
                            appendLine("Freezer Managed Apps: ${AppFreezerManager.getManagedFreezeList().size} (AutoHibernate=${ShizukuSettings.getAutoHibernateOnConnect()})")
                            appendLine()
                            appendLine("--- 8-Module Health Score: ${health.overallScore}% (${health.healthyCount}/${health.totalChecks} OK) ---")
                            health.checks.forEach { c ->
                                appendLine("  [${c.state.label}] ${c.title}: ${c.detail}")
                            }
                            appendLine()
                            appendLine("--- Recent Diagnostics Logs (${logs.size}) ---")
                            logs.forEach { appendLine(it) }
                        }
                        val fileName = "ShizukuXtra_Diagnostics_$ts.txt"
                        val publicDownloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                        val target = runCatching {
                            if (!publicDownloads.exists()) publicDownloads.mkdirs()
                            val f = File(publicDownloads, fileName)
                            f.writeText(report)
                            f
                        }.getOrElse {
                            val fallbackDir = appCtx.getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS) ?: appCtx.filesDir
                            val f = File(fallbackDir, fileName)
                            f.writeText(report)
                            f
                        }
                        target.absolutePath
                    }
                }
                result.onSuccess { path ->
                    Toast.makeText(context, "Saved diagnostics to:\n$path", Toast.LENGTH_LONG).show()
                }.onFailure { err ->
                    Toast.makeText(context, "Export failed: ${err.message}", Toast.LENGTH_LONG).show()
                }
            }
            true
        }

        findPreference<Preference>("action_reset_app_settings_only")?.setOnPreferenceClickListener {
            val performAppReset = {
                ShizukuSettings.resetAppPreferencesOnly()
                Toast.makeText(
                    context,
                    "App settings restored to defaults (Android system settings untouched)",
                    Toast.LENGTH_LONG
                ).show()
                activity?.recreate()
            }
            if (ShizukuSettings.getConfirmDestructiveActions()) {
                MaterialAlertDialogBuilder(context)
                    .setTitle("Reset App Settings Only?")
                    .setMessage(
                        "Resets Shizuku Xtra preferences (theme, home sections, sliders, switches) back to defaults.\n\n" +
                            "Your ADB pairing key and Android system settings will NOT be modified."
                    )
                    .setPositiveButton("Reset App Settings") { _, _ -> performAppReset() }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            } else {
                performAppReset()
            }
            true
        }

        findPreference<Preference>("action_reset_all_overrides")?.setOnPreferenceClickListener {
            val performOverridesReset = {
                if (!ShizukuShell.isAvailable()) {
                    Toast.makeText(context, R.string.tool_requires_shizuku, Toast.LENGTH_SHORT).show()
                } else {
                    lifecycleScope.launch {
                        val res = ShizukuShell.exec(
                            "settings put global window_animation_scale 1.0; " +
                                "settings put global transition_animation_scale 1.0; " +
                                "settings put global animator_duration_scale 1.0; " +
                                "settings put global private_dns_mode opportunistic; " +
                                "settings delete global private_dns_specifier; " +
                                "settings put system min_refresh_rate 0; " +
                                "settings delete global http_proxy"
                        )
                        val labMsg = ShizukuSecretLabEngine.resetAllLabOverrides()
                        val unfreezeMsg = AppFreezerManager.unfreezeAllManaged()
                        DiagnosticsLogStore.record("Settings", "Unified reset ok=${res.isSuccess}; $labMsg; $unfreezeMsg")
                        Toast.makeText(
                            context,
                            "All system and lab overrides reset. $unfreezeMsg",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
            }
            if (ShizukuSettings.getConfirmDestructiveActions()) {
                MaterialAlertDialogBuilder(context)
                    .setTitle("Reset All Shizuku Xtra System Overrides?")
                    .setMessage(
                        "Restores stock Android defaults via Shizuku:\n" +
                            "• System animations → 1.0× and Refresh rate → Dynamic\n" +
                            "• Private DNS → Automatic and HTTP proxy → Cleared\n" +
                            "• Secret Lab overrides (DPI/size, battery spoof, Doze, status bar, Wi-Fi scan, heads-up, stay-awake)\n" +
                            "• Managed App Freezer apps → Unfrozen"
                    )
                    .setPositiveButton("Reset All") { _, _ -> performOverridesReset() }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            } else {
                performOverridesReset()
            }
            true
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        val prefRoot = super.onCreateView(inflater, container, savedInstanceState)
        val ctx = requireContext()
        val dp = ctx.resources.displayMetrics.density
        fun d(v: Int) = (v * dp).toInt()

        val wrapper = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        val surfaceVariant = MaterialColors.getColor(ctx, com.google.android.material.R.attr.colorSurfaceContainerHigh, 0xFF1E2228.toInt())
        val themePrimary = MaterialColors.getColor(ctx, androidx.appcompat.R.attr.colorPrimary, 0xFF8AB4F8.toInt())
        val onSurface = MaterialColors.getColor(ctx, com.google.android.material.R.attr.colorOnSurface, 0xFFE6E9EF.toInt())
        val onSurfaceVariant = MaterialColors.getColor(ctx, com.google.android.material.R.attr.colorOnSurfaceVariant, 0xFF9EA6B2.toInt())

        val searchCard = MaterialCardView(ctx).apply {
            radius = d(24).toFloat()
            cardElevation = 0f
            strokeWidth = d(1)
            setStrokeColor(androidx.core.graphics.ColorUtils.setAlphaComponent(themePrimary, 0x66))
            setCardBackgroundColor(surfaceVariant)
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                setMargins(d(16), d(10), d(16), d(6))
            }
        }
        searchCardView = searchCard

        val searchRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(d(14), d(4), d(8), d(4))
        }

        val searchIcon = ImageView(ctx).apply {
            setImageResource(R.drawable.ic_search_24)
            setColorFilter(themePrimary)
            layoutParams = LinearLayout.LayoutParams(d(20), d(20)).apply {
                marginEnd = d(10)
            }
        }

        val searchInput = EditText(ctx).apply {
            hint = "Search settings…"
            setTextColor(onSurface)
            setHintTextColor(onSurfaceVariant)
            background = null
            textSize = 14.5f
            isSingleLine = true
            setPadding(0, d(8), 0, d(8))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        searchInputView = searchInput

        val countBadge = TextView(ctx).apply {
            textSize = 11.5f
            setTextColor(themePrimary)
            typeface = Typeface.MONOSPACE
            visibility = View.GONE
            setPadding(d(6), 0, d(6), 0)
        }
        searchCountBadge = countBadge

        val closeBtn = ImageButton(ctx).apply {
            setImageResource(R.drawable.ic_close_24)
            setColorFilter(onSurfaceVariant)
            background = null
            contentDescription = "Clear or collapse search"
            setPadding(d(8), d(8), d(8), d(8))
            layoutParams = LinearLayout.LayoutParams(d(34), d(34))
            setOnClickListener {
                if (!searchInput.text.isNullOrEmpty()) {
                    searchInput.setText("")
                } else {
                    collapseSettingsSearch(clearQuery = true)
                }
            }
        }

        searchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                val q = s?.toString().orEmpty()
                applySettingsSearchFilter(q)
            }
        })

        searchRow.addView(searchIcon)
        searchRow.addView(searchInput)
        searchRow.addView(countBadge)
        searchRow.addView(closeBtn)
        searchCard.addView(searchRow)

        wrapper.addView(searchCard)
        wrapper.addView(
            prefRoot,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
        )
        return wrapper
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner, settingsSearchBackCallback)
        requireActivity().addMenuProvider(object : MenuProvider {
            override fun onCreateMenu(menu: Menu, menuInflater: MenuInflater) {
                val item = menu.add(Menu.NONE, R.id.action_search, Menu.NONE, R.string.action_search)
                item.setIcon(R.drawable.ic_search_24)
                item.setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
            }

            override fun onMenuItemSelected(menuItem: MenuItem): Boolean {
                if (menuItem.itemId == R.id.action_search) {
                    if (isSettingsSearchExpanded) {
                        collapseSettingsSearch(clearQuery = true)
                    } else {
                        expandSettingsSearch(focusInput = true)
                    }
                    return true
                }
                return false
            }
        }, viewLifecycleOwner, Lifecycle.State.RESUMED)
    }

    private fun expandSettingsSearch(focusInput: Boolean) {
        val card = searchCardView ?: return
        val input = searchInputView ?: return
        val dp = resources.displayMetrics.density
        isSettingsSearchExpanded = true
        settingsSearchBackCallback.isEnabled = true
        card.animate().cancel()
        if (card.visibility != View.VISIBLE) {
            card.visibility = View.VISIBLE
            card.translationY = -20f * dp
            card.alpha = 0f
        }
        card.animate()
            .translationY(0f)
            .alpha(1f)
            .setDuration(200L)
            .setInterpolator(DecelerateInterpolator())
            .withEndAction {
                if (focusInput && isSettingsSearchExpanded) {
                    input.requestFocus()
                    val imm = requireContext().getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                    imm?.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT)
                }
            }
            .start()
    }

    private fun collapseSettingsSearch(clearQuery: Boolean) {
        val card = searchCardView ?: return
        val input = searchInputView ?: return
        val dp = resources.displayMetrics.density
        isSettingsSearchExpanded = false
        settingsSearchBackCallback.isEnabled = false
        val imm = requireContext().getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(input.windowToken, 0)
        input.clearFocus()
        if (clearQuery && !input.text.isNullOrEmpty()) {
            input.setText("")
        }
        card.animate().cancel()
        card.animate()
            .translationY(-18f * dp)
            .alpha(0f)
            .setDuration(170L)
            .setInterpolator(DecelerateInterpolator())
            .withEndAction {
                if (!isSettingsSearchExpanded) {
                    card.visibility = View.GONE
                    card.translationY = 0f
                    card.alpha = 1f
                }
            }
            .start()
    }

    private fun formatExperimentalSummary(baseSummary: CharSequence?, themePrimary: Int): CharSequence {
        val cleanBase = baseSummary?.toString().orEmpty()
            .removeSuffix("\nexperimental")
            .removeSuffix("experimental")
            .trimEnd()
        val sb = SpannableStringBuilder()
        if (cleanBase.isNotEmpty()) {
            sb.append(cleanBase)
            sb.append('\n')
        }
        val tagStart = sb.length
        sb.append("experimental")
        val tagEnd = sb.length
        sb.setSpan(ForegroundColorSpan(themePrimary), tagStart, tagEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        sb.setSpan(RelativeSizeSpan(0.78f), tagStart, tagEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        sb.setSpan(StyleSpan(Typeface.BOLD), tagStart, tagEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        return sb
    }

    private fun isExperimentalPrefAllowed(key: String?): Boolean {
        if (key == null || !EXPERIMENTAL_PREF_KEYS.contains(key)) return true
        if (key == "action_emergency_kill_switch") {
            return ShizukuSettings.isPowerUserUnlocked() || EmergencyKillSwitchEngine.isHalted()
        }
        return ShizukuSettings.isPowerUserUnlocked()
    }

    /**
     * Enforces strict gating of ALL experimental settings until experimental features are unlocked,
     * and applies a small theme-colored "experimental" label underneath each unlocked experimental setting.
     */
    private fun applyExperimentalSettingsState() {
        val ctx = context ?: return
        val screen = preferenceScreen ?: return
        val themePrimary = MaterialColors.getColor(ctx, androidx.appcompat.R.attr.colorPrimary, 0xFF8AB4F8.toInt())

        // Update Kill Switch title/summary before formatting
        killSwitchPref?.apply {
            title = if (EmergencyKillSwitchEngine.isHalted()) "Kill Switch (HALTED)" else "Kill Switch"
            val baseText = if (EmergencyKillSwitchEngine.isHalted()) {
                "App is currently halted — tap to open Revival Options"
            } else {
                "Halt all app functions, monitors, workers, firewall/proxy overrides and daemon"
            }
            originalPlainSummaries["action_emergency_kill_switch"] = baseText
            summary = formatExperimentalSummary(baseText, themePrimary)
        }

        // Capture baseline visibility for non-experimental preferences on first pass
        if (baselinePreferenceVisibility.isEmpty()) {
            for (i in 0 until screen.preferenceCount) {
                val item = screen.getPreference(i)
                baselinePreferenceVisibility[item] = item.isVisible
                if (item is PreferenceGroup) {
                    for (j in 0 until item.preferenceCount) {
                        val child = item.getPreference(j)
                        baselinePreferenceVisibility[child] = child.isVisible
                    }
                }
            }
        }

        val isStandardMode = moe.shizuku.manager.app.AppExperienceController.isEffectiveStandardMode()
        val standardOnlyCategories = setOf(
            "category_behavior",
            "category_ui",
            "category_language",
            "category_advanced",
            "category_about_info"
        )
        val xtraOnlyPrefsInSharedCategories = setOf(
            // behavior extras
            "firewall_auto_reapply",
            "run_connect_automations",
            "automation_notifications",
            // ui extras
            "action_app_icon",
            "auto_match_icon_theme",
            "accent_palette",
            "charcoal_surface",
            "action_manage_home_sections",
            "keep_screen_on_in_app",
            "active_overrides_drawer_enabled",
            "confirm_destructive_actions",
            "app_haptic_feedback",
            // advanced extras
            "shell_timeout_sec",
            "activity_monitor_interval_ms",
            "live_log_max_lines",
            "authority_boot_scan",
            "auto_trim_ram_on_connect",
            "auto_hibernate_on_connect",
            "apk_install_auto_grant",
            "monitor_include_kernel_threads",
            "action_export_diagnostics",
            "action_reset_app_settings_only",
            "action_reset_all_overrides"
        )

        findPreference<Preference>("action_open_about")?.apply {
            title = "About"
            summary = if (isStandardMode) {
                "App info, service status and official links"
            } else {
                "App info, Shell 2000 report and official links"
            }
        }
        findPreference<Preference>("translation")?.summary = requireContext().getString(
            R.string.settings_translation_summary,
            moe.shizuku.manager.app.AppExperienceController.getDisplayAppName(requireContext())
        )

        for (i in 0 until screen.preferenceCount) {
            val item = screen.getPreference(i)
            if (item is PreferenceGroup) {
                val catKey = item.key
                if (isStandardMode && catKey != null && !standardOnlyCategories.contains(catKey)) {
                    item.isVisible = false
                    continue
                }
                var visibleCount = 0
                for (j in 0 until item.preferenceCount) {
                    val child = item.getPreference(j)
                    val key = child.key
                    if (isStandardMode && key != null && xtraOnlyPrefsInSharedCategories.contains(key)) {
                        child.isVisible = false
                        continue
                    }
                    val isExp = key != null && EXPERIMENTAL_PREF_KEYS.contains(key)
                    if (isExp) {
                        val allowed = !isStandardMode && isExperimentalPrefAllowed(key)
                        baselinePreferenceVisibility[child] = allowed
                        child.isVisible = allowed
                        if (allowed && key != "action_emergency_kill_switch") {
                            if (child is ListPreference) {
                                child.summaryProvider = SummaryProvider<ListPreference> { lp ->
                                    formatExperimentalSummary(lp.entry?.toString().orEmpty(), themePrimary)
                                }
                            } else {
                                val rawSummary = originalPlainSummaries.getOrPut(key) {
                                    child.summary?.toString().orEmpty()
                                }
                                child.summary = formatExperimentalSummary(rawSummary, themePrimary)
                            }
                        }
                        if (allowed) visibleCount++
                    } else {
                        val baseVis = baselinePreferenceVisibility[child] ?: true
                        child.isVisible = baseVis
                        if (baseVis) visibleCount++
                    }
                }
                val catVisible = visibleCount > 0
                baselinePreferenceVisibility[item] = catVisible
                item.isVisible = catVisible
            } else {
                val key = item.key
                if (key != null && EXPERIMENTAL_PREF_KEYS.contains(key)) {
                    val allowed = !isStandardMode && isExperimentalPrefAllowed(key)
                    baselinePreferenceVisibility[item] = allowed
                    item.isVisible = allowed
                }
            }
        }

        if (currentSearchQuery.isNotBlank()) {
            applySettingsSearchFilter(currentSearchQuery)
        }
    }

    private fun applySettingsSearchFilter(rawQuery: String) {
        val screen = preferenceScreen ?: return
        val query = rawQuery.trim().lowercase(Locale.ROOT)
        currentSearchQuery = query

        if (query.isEmpty()) {
            applyExperimentalSettingsState()
            searchCountBadge?.visibility = View.GONE
            return
        }

        val tokens = query.split(Regex("\\s+")).filter { it.isNotBlank() }
        var totalMatches = 0

        val isStandardMode = moe.shizuku.manager.app.AppExperienceController.isEffectiveStandardMode()
        val standardOnlyCategories = setOf(
            "category_behavior",
            "category_ui",
            "category_language",
            "category_advanced",
            "category_about_info"
        )
        val xtraOnlyPrefsInSharedCategories = setOf(
            "firewall_auto_reapply", "run_connect_automations", "automation_notifications",
            "action_app_icon", "auto_match_icon_theme", "accent_palette", "charcoal_surface",
            "action_manage_home_sections", "keep_screen_on_in_app", "active_overrides_drawer_enabled",
            "confirm_destructive_actions", "app_haptic_feedback",
            "shell_timeout_sec", "activity_monitor_interval_ms", "live_log_max_lines",
            "authority_boot_scan", "auto_trim_ram_on_connect", "auto_hibernate_on_connect",
            "apk_install_auto_grant", "monitor_include_kernel_threads",
            "action_export_diagnostics", "action_reset_app_settings_only", "action_reset_all_overrides"
        )

        for (i in 0 until screen.preferenceCount) {
            val item = screen.getPreference(i)
            if (item.key == "empty") {
                item.isVisible = false
                continue
            }
            if (item is PreferenceGroup) {
                if (isStandardMode && item.key != null && !standardOnlyCategories.contains(item.key)) {
                    item.isVisible = false
                    continue
                }
                val catTitle = item.title?.toString().orEmpty().lowercase(Locale.ROOT)
                var visibleInGroup = 0
                for (j in 0 until item.preferenceCount) {
                    val child = item.getPreference(j)
                    if (isStandardMode && child.key != null && xtraOnlyPrefsInSharedCategories.contains(child.key)) {
                        child.isVisible = false
                        continue
                    }
                    val allowed = (!isStandardMode || !EXPERIMENTAL_PREF_KEYS.contains(child.key)) &&
                        isExperimentalPrefAllowed(child.key) &&
                        (baselinePreferenceVisibility[child] ?: true)
                    if (!allowed) {
                        child.isVisible = false
                        continue
                    }
                    val haystack = buildString {
                        append(child.title?.toString().orEmpty()).append(' ')
                        append(child.summary?.toString().orEmpty()).append(' ')
                        append(child.key.orEmpty()).append(' ')
                        append(catTitle)
                    }.lowercase(Locale.ROOT)
                    val matches = tokens.all { haystack.contains(it) }
                    child.isVisible = matches
                    if (matches) {
                        visibleInGroup++
                        totalMatches++
                    }
                }
                item.isVisible = visibleInGroup > 0
            } else {
                val allowed = isExperimentalPrefAllowed(item.key) &&
                    (baselinePreferenceVisibility[item] ?: true)
                val haystack = "${item.title?.toString().orEmpty()} ${item.summary?.toString().orEmpty()} ${item.key.orEmpty()}".lowercase(Locale.ROOT)
                val matches = allowed && tokens.all { haystack.contains(it) }
                item.isVisible = matches
                if (matches) totalMatches++
            }
        }

        searchCountBadge?.apply {
            text = "$totalMatches"
            visibility = View.VISIBLE
        }
    }

    private fun showManageHomeSectionsDialog(context: Context) {
        val sectionDefs = listOf(
            HomeAdapter.SECTION_DEFAULT_SECURITY to "Security (Firewall, Tracker Blocker, Permissions, Policy)",
            HomeAdapter.SECTION_DEFAULT_MONITORING to "Monitoring (Device, Kernel, Battery)",
            HomeAdapter.SECTION_DEFAULT_PLUGINS to "Plugins (XtraSpace, Installer, Link Interceptor, Clipboard Guardian)",
            HomeAdapter.SECTION_DEFAULT_APP_CONTROL to "App Control (Debloater, App Freezer)",
            HomeAdapter.SECTION_DEFAULT_AUTOMATION to "Automation (Scripts, Automation Center)",
            HomeAdapter.SECTION_DEFAULT_MORE to "More (Hide Shizuku, Developer Guide)"
        )
        val labels = sectionDefs.map { it.second }.toTypedArray()
        val currentlyHidden = ShizukuSettings.getHiddenHomeSections()
        val checked = BooleanArray(sectionDefs.size) { idx ->
            !currentlyHidden.contains(sectionDefs[idx].first)
        }

        MaterialAlertDialogBuilder(context)
            .setTitle("Home Sections")
            .setMultiChoiceItems(labels, checked) { _, which, isChecked ->
                checked[which] = isChecked
            }
            .setPositiveButton("Save") { _, _ ->
                val newHidden = HashSet<String>()
                sectionDefs.forEachIndexed { idx, pair ->
                    if (!checked[idx]) newHidden.add(pair.first)
                }
                ShizukuSettings.setHiddenHomeSections(newHidden)
                Toast.makeText(
                    context,
                    if (newHidden.isEmpty()) "All Home sections visible"
                    else "${newHidden.size} Home section(s) hidden",
                    Toast.LENGTH_SHORT
                ).show()
            }
            .setNeutralButton("Expand All") { _, _ ->
                ShizukuSettings.setCollapsedHomeSections(emptySet())
                Toast.makeText(context, "Expanded all collapsed Home sections", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    override fun onResume() {
        super.onResume()
        preferenceScreen.sharedPreferences?.registerOnSharedPreferenceChangeListener(this)
        ShizukuStateMachine.addListener(stateListener)
        findPreference<TwoStatePreference>(KEY_SU_BRIDGE_ENABLED)?.isChecked = ShizukuSettings.isSuBridgeEnabled()
        context?.let { ctx ->
            if (!moe.shizuku.manager.app.AppExperienceController.isEffectiveStandardMode() &&
                ShizukuSettings.isAutoMatchIconThemeEnabled()
            ) {
                val expected = AppIconManager.getOptionForAccentPalette(ShizukuSettings.getAccentPalette(), ctx)
                val savedId = ShizukuSettings.getAppIconId()
                val hasCustom = moe.shizuku.manager.cloner.ShortcutIconStudio.loadCustomNativeIconBitmap(ctx) != null
                if (savedId != expected.id || hasCustom) {
                    AppIconManager.syncIconToAccentPalette(ctx.applicationContext, ShizukuSettings.getAccentPalette())
                }
            }
            refreshAppIconPreferenceSummary()
        }
        applyExperimentalSettingsState()
    }

    override fun onPause() {
        ShizukuStateMachine.removeListener(stateListener)
        preferenceScreen.sharedPreferences?.unregisterOnSharedPreferenceChangeListener(this)
        super.onPause()
    }

    override fun onSharedPreferenceChanged(sharedPreferences: SharedPreferences, key: String?) {
        when (key) {
            KEY_WATCHDOG -> watchdogPreference.isChecked = ShizukuSettings.isWatchdogRunning()
        }
    }

    override fun onCreateRecyclerView(
        inflater: LayoutInflater,
        parent: ViewGroup,
        savedInstanceState: Bundle?
    ): RecyclerView {
        val recyclerView = super.onCreateRecyclerView(inflater, parent, savedInstanceState)

        val initLeft = recyclerView.paddingLeft
        val initTop = recyclerView.paddingTop
        val initRight = recyclerView.paddingRight
        val initBottom = recyclerView.paddingBottom
        val widthDp = resources.configuration.screenWidthDp
        val wideSideBonusPx = if (widthDp > 680) {
            (((widthDp - 680) / 2f).coerceAtMost(84f) * resources.displayMetrics.density).toInt()
        } else {
            0
        }
        recyclerView.clipToPadding = false

        ViewCompat.setOnApplyWindowInsetsListener(recyclerView) { v, insets ->
            val systemBarsInsets = insets.getInsets(Type.systemBars() or Type.displayCutout())
            v.setPadding(
                initLeft + systemBarsInsets.left + wideSideBonusPx,
                initTop,
                initRight + systemBarsInsets.right + wideSideBonusPx,
                initBottom + systemBarsInsets.bottom
            )
            insets
        }
        ViewCompat.requestApplyInsets(recyclerView)

        recyclerView.itemAnimator = null
        recyclerView.setHasFixedSize(false)
        recyclerView.overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS

        moe.shizuku.manager.app.AppFontHelper.attachToRecyclerView(requireContext(), recyclerView)

        // Add clean visual breathing room (gap) between Settings subsections (PreferenceCategory headers)
        val sectionGapPx = (22f * resources.displayMetrics.density).toInt()
        recyclerView.addItemDecoration(object : RecyclerView.ItemDecoration() {
            override fun getItemOffsets(
                outRect: android.graphics.Rect,
                view: View,
                parent: RecyclerView,
                state: RecyclerView.State
            ) {
                val pos = parent.getChildAdapterPosition(view)
                if (pos <= 1) return
                // PreferenceCategory headers are non-clickable rows without a summary/widget frame,
                // or explicitly carry a TextView title inside a header layout.
                if (!view.isClickable && view.findViewById<View>(android.R.id.summary) == null &&
                    view.findViewById<View>(android.R.id.title) != null
                ) {
                    outRect.top = sectionGapPx
                }
            }
        })

        // Sync AppBarLayout lift state smoothly with the preference RecyclerView
        activity?.findViewById<com.google.android.material.appbar.AppBarLayout>(R.id.toolbar_container)
            ?.setLiftOnScrollTargetView(recyclerView)

        return recyclerView
    }

    private fun needsRestart(setting: String, newValue: Any? = null): Boolean {
        val currentPort = EnvironmentUtils.getAdbTcpPort()
        return when (setting) {
            KEY_TCP_MODE -> {
                val newMode = newValue as? Boolean ?: ShizukuSettings.getTcpMode()
                (currentPort > 0) != newMode
            }
            KEY_TCP_PORT -> {
                val newPort = newValue as? Int ?: ShizukuSettings.getTcpPort()
                (currentPort > 0) && (currentPort != newPort)
            }
            else -> false
        }
    }

    private fun maybeGetRestartIcon(setting: String): Drawable? {
        val context = requireContext()
        if (!needsRestart(setting)) return null
        
        val icon = context.getDrawable(R.drawable.ic_server_restart)
        return tint(icon)
    }

    private fun tint(icon: Drawable?): Drawable? {
        val context = requireContext()
        val tintColor = TypedValue()
        context.theme.resolveAttribute(R.attr.colorOnSurfaceVariant, tintColor, true)
        icon?.mutate()?.setTint(tintColor.data)
        return icon
    }

    private fun promptStopTcp (applyChange: () -> Unit) {
        val context = requireContext()
        MaterialAlertDialogBuilder(context)
            .setTitle(android.R.string.dialog_alert_title)
            .setMessage(context.getString(R.string.settings_tcp_mode_dialog_close_port))
            .setPositiveButton(android.R.string.ok) { _, _ ->
                lifecycleScope.launch {
                    tcpModePreference.apply {
                        isEnabled = false
                        summary = context.getString(R.string.settings_tcp_mode_closing_port)
                    }
                    AdbStarter.stopTcp(context, EnvironmentUtils.getAdbTcpPort())
                    if (EnvironmentUtils.getAdbTcpPort() <= 0) applyChange()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun maybePromptRestart (setting: String, newValue: Any? = null, applyChange: () -> Unit) {
        val context = requireContext()
        if (!ShizukuStateMachine.isRunning() || !needsRestart(setting, newValue)) {
            applyChange()
            context.sendBroadcast(Intent(context, NotifCancelReceiver::class.java))
        } else {
            val message = buildString {
                append(context.getString(R.string.settings_restart_dialog_message))
                if (setting == KEY_TCP_MODE)
                    append(context.getString(R.string.settings_restart_dialog_message_wifi_required))
            }

            MaterialAlertDialogBuilder(context)
            .setTitle(R.string.settings_restart_dialog_title)
            .setMessage(HtmlCompat.fromHtml(message))
            .setPositiveButton(android.R.string.ok) { _, _ ->
                applyChange()
                ShizukuReceiverStarter.start(context, true)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
        }
    }

    private fun maybeToggleBatterySensitiveSetting (
        newValue: Boolean,
        onResult: (Boolean) -> Unit
    ) {
        val context = requireContext()
        if (!newValue || SettingsHelper.isIgnoringBatteryOptimizations(context) || EnvironmentUtils.isTelevision()) {
            onResult(true)
            return
        }
            
        lifecycleScope.launch {
            val result = suspendCancellableCoroutine<Boolean> { continuation ->
                batteryOptimizationContinuation = continuation
                SnackbarHelper.show(
                    context,
                    requireView(),
                    msg = context.getString(R.string.snackbar_battery_optimization_settings),
                    duration = 6000,
                    actionText = context.getString(R.string.snackbar_action_fix),
                    action = { SettingsHelper.requestIgnoreBatteryOptimizations(context, batteryOptimizationListener) },
                    onDismiss = { event ->
                        if (event != Snackbar.Callback.DISMISS_EVENT_ACTION && continuation.isActive)
                            continuation.resume(false)
                    }
                )
            }
            onResult(result)
        }
    }

    private fun setupLocalePreference(languagePreference: ListPreference) {
        val localeTags = ShizukuLocales.LOCALES
        val displayLocaleTags = ShizukuLocales.DISPLAY_LOCALES

        languagePreference.entries = displayLocaleTags
        languagePreference.entryValues = localeTags

        val currentLocaleTag = languagePreference.value
        val currentLocaleIndex = localeTags.indexOf(currentLocaleTag)
        val currentLocale = ShizukuSettings.getLocale()
        val localizedLocales = mutableListOf<CharSequence>()

        for ((index, displayLocale) in displayLocaleTags.withIndex()) {
            if (index == 0) {
                localizedLocales.add(getString(R.string.follow_system))
                continue
            }

            val locale = Locale.forLanguageTag(displayLocale.toString())
            val localeName = if (!TextUtils.isEmpty(locale.script))
                locale.getDisplayScript(locale)
            else
                locale.getDisplayName(locale)

            val localizedLocaleName = if (!TextUtils.isEmpty(locale.script))
                locale.getDisplayScript(currentLocale)
            else
                locale.getDisplayName(currentLocale)

            localizedLocales.add(
                if (index != currentLocaleIndex) {
                    "$localeName<br><small>$localizedLocaleName<small>".toHtml()
                } else {
                    localizedLocaleName
                }
            )
        }

        languagePreference.entries = localizedLocales.toTypedArray()

        languagePreference.summary = when {
            TextUtils.isEmpty(currentLocaleTag) || "SYSTEM" == currentLocaleTag -> {
                getString(R.string.follow_system)
            }
            currentLocaleIndex != -1 -> {
                val localizedLocale = localizedLocales[currentLocaleIndex]
                val newLineIndex = localizedLocale.indexOf('\n')
                if (newLineIndex == -1) {
                    localizedLocale.toString()
                } else {
                    localizedLocale.subSequence(0, newLineIndex).toString()
                }
            }
            else -> {
                ""
            }
        }
    }
}
