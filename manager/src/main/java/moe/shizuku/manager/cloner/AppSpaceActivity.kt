package moe.shizuku.manager.cloner

import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.text.Editable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.TextWatcher
import android.text.style.ForegroundColorSpan
import android.text.style.ImageSpan
import android.text.style.UnderlineSpan
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.Menu
import android.view.MenuItem
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.NestedScrollView
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.textfield.TextInputEditText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.shizuku.manager.R
import moe.shizuku.manager.app.AppBarActivity
import moe.shizuku.manager.utils.ShizukuShell
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

/**
 * Xtra Space:
 * - Toolbar Refresh & animated Lock/Unlock actions
 * - Smooth elastic Pull-to-Refresh with circular Material 3 indicator badge
 * - Live reconciliation against installed sandbox & standalone clone packages
 * - Dual clone modes:
 *   1. Re-signed APK (MT Manager–style): live progress bar → UI Color Scheme Studio → Icon Studio →
 *      build/sign (base + split APKs) & install on User 0 with zero Work/profile features.
 *   2. Keep Signature (Xtra Sandbox): live progress bar → intact APK clone inside Clone/Private Sandbox
 *      → Icon Studio shortcut customization.
 */
class AppSpaceActivity : AppBarActivity() {

    override val applyDefaultContentInsets: Boolean get() = false
    override val enableCollapsibleSubHeader: Boolean get() = false

    private lateinit var scrollView: NestedScrollView
    private lateinit var pullBadge: MaterialCardView
    private lateinit var refreshIndicator: ProgressBar
    private lateinit var bottomSearchDock: LinearLayout
    private lateinit var searchResultsCard: MaterialCardView
    private lateinit var introCard: MaterialCardView
    private lateinit var introDismissBtn: MaterialButton
    private lateinit var openTabsCard: MaterialCardView
    private lateinit var openTabsScroll: android.widget.HorizontalScrollView
    private lateinit var openTabsContainer: LinearLayout
    private var openTabsExpanded: Boolean = false
    private val pendingNotifReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: android.content.Context?, intent: android.content.Intent?) {
            if (::openTabsCard.isInitialized && !isDecoyMode) renderOpenTabs()
            if (::clonedGrid.isInitialized && !isDecoyMode) gridAdapter.notifyDataSetChanged()
        }
    }
    private lateinit var scrollContent: LinearLayout
    private lateinit var workWarningCard: MaterialCardView
    private lateinit var workWarningTitle: TextView
    private lateinit var workWarningDesc: TextView
    private lateinit var removeWorkBtn: MaterialButton
    private lateinit var statusTitle: TextView
    private lateinit var statusSubtitle: TextView
    private lateinit var statusCard: MaterialCardView
    private lateinit var cardSettingsBtn: android.widget.ImageButton
    private lateinit var cardSettingsPanel: LinearLayout
    private var cardSettingsExpanded: Boolean = false
    private lateinit var bubbleSwitch: MaterialSwitch
    private lateinit var bubbleEdgeRow: LinearLayout
    private lateinit var bubbleEdgeValue: TextView
    private lateinit var decoyRow: LinearLayout
    private lateinit var decoySubtitle: TextView
    private lateinit var decoySwitch: MaterialSwitch
    private lateinit var autoSleepSubtitle: TextView
    private lateinit var autoSleepSwitch: MaterialSwitch
    private lateinit var autoSleepSlider: com.google.android.material.slider.Slider
    private lateinit var statusActions: LinearLayout
    private var isDecoyMode: Boolean = false
    private lateinit var primaryBtn: MaterialButton
    private lateinit var manageBtn: MaterialButton
    private lateinit var searchInput: TextInputEditText
    private lateinit var searchProgress: ProgressBar
    private lateinit var searchHint: TextView
    private lateinit var searchResultsContainer: LinearLayout
    private lateinit var clonedCard: MaterialCardView
    private lateinit var clonedHeader: TextView
    private lateinit var clonedGrid: RecyclerView

    private var lockActionView: ImageView? = null
    private var refreshActionView: ImageView? = null
    private var activeSpaceUser: AppSpaceEngine.SpaceUser? = null
    private var allUsers: List<AppSpaceEngine.SpaceUser> = emptyList()
    private var searchJob: Job? = null
    private var refreshJob: Job? = null
    private var isRefreshing = false
    private var pendingAuthCallback: (() -> Unit)? = null
    private var currentMode: AppSpaceEngine.CloneMode = AppSpaceEngine.CloneMode.STANDALONE_APK
    private var lastUpdatedLabel: String = ""

    // Smooth elastic pull-to-refresh tracking
    private var touchSlop = 24
    private var pullDownX = 0f
    private var pullDownY = 0f
    private var isPullTracking = false
    private var isPullDragging = false
    private var pullCrossedThreshold = false

    private data class ClonedGridItem(
        val packageName: String,
        val displayLabel: String,
        val hasDisguise: Boolean,
        val isStandalone: Boolean,
        val isContainer: Boolean = false
    )

    private val gridItems = mutableListOf<ClonedGridItem>()
    private lateinit var gridAdapter: ClonedGridAdapter

    private val legacyCredentialLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val cb = pendingAuthCallback
            pendingAuthCallback = null
            if (result.resultCode == RESULT_OK) {
                cb?.invoke()
            } else {
                Toast.makeText(this, "Authentication required to open Xtra Space", Toast.LENGTH_SHORT).show()
                finish()
            }
        }

    private val externalApkPicker =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri == null) return@registerForActivityResult
            val overlay = moe.shizuku.manager.plugins.PluginInstallOverlay.show(
                context = this,
                pluginTitle = "Container APK Import",
                iconRes = R.drawable.ic_app_space_24,
                actionLabel = "Installing…",
                initialDetail = "Reading external APK…"
            )
            lifecycleScope.launch {
                val (ok, msg) = moe.shizuku.manager.cloner.container.XtraContainerManager.importExternalApkIntoContainer(
                    context = applicationContext,
                    apkUri = uri
                ) { prog ->
                    withContext(Dispatchers.Main) { overlay.update(prog.percent, prog.stage) }
                }
                overlay.dismissSafe()
                if (isFinishing || isDestroyed) return@launch
                Toast.makeText(this@AppSpaceActivity, msg, Toast.LENGTH_LONG).show()
                if (ok) refreshState(showIndicator = true)
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Strictly Xtra-only plugin
        if (moe.shizuku.manager.app.AppExperienceController.isEffectiveStandardMode()) {
            finish()
            return
        }

        val promotePkg = intent.getStringExtra(
            moe.shizuku.manager.cloner.container.BaseXtraContainerSlotActivity.EXTRA_PROMOTE_STANDALONE_PKG
        )?.takeIf { it.isNotBlank() }

        val shortcutPkg = intent.getStringExtra(AppSpaceEngine.EXTRA_LAUNCH_PKG)
        val shortcutUid = intent.getIntExtra(AppSpaceEngine.EXTRA_LAUNCH_USER_ID, -1)
        val launchPkg = shortcutPkg?.takeIf { it.isNotBlank() && shortcutUid >= 0 }

        val proceedIntoUi = {
            val openBody = {
                initSpaceUi()
                if (promotePkg != null) {
                    val lbl = runCatching {
                        packageManager.getApplicationInfo(promotePkg, 0).loadLabel(packageManager).toString()
                    }.getOrDefault(promotePkg)
                    runResignedCloneWizard(promotePkg, lbl, targetUserId = 0)
                }
            }
            if (!moe.shizuku.manager.cloner.container.XtraContainerManager.hasAcceptedResourceWarning()) {
                moe.shizuku.manager.cloner.container.XtraContainerManager.showResourceWarningDialog(
                    context = this,
                    title = "XtraSpace Container Notice",
                    confirmLabel = "Accept & Continue",
                    onAccept = { openBody() },
                    onAbort = { finish() }
                )
            } else {
                openBody()
            }
        }

        val continueLaunch = {
            if (AppSpaceEngine.isSpaceLockEnabled()) {
                authenticateBeforeProceeding(
                    title = if (launchPkg != null) "Unlock App" else "Unlock XtraSpace"
                ) {
                    if (launchPkg != null) {
                        launchFromShortcut(launchPkg, shortcutUid)
                    } else {
                        proceedIntoUi()
                    }
                }
            } else if (launchPkg != null) {
                launchFromShortcut(launchPkg, shortcutUid)
            } else {
                proceedIntoUi()
            }
        }

        continueLaunch()
    }

    /**
     * Per-app realistic Android-style crash cover dialog protecting an individual cloned app
     * (never the entire XtraSpace module).
     * Secret unlock gesture: long-press "Close app" OR triple-tap the title!
     */
    private fun showFakeCrashCoverDialog(
        appLabel: String,
        pkg: String?,
        userId: Int,
        isStandalone: Boolean,
        isPreview: Boolean,
        onBypass: () -> Unit
    ) {
        val dlg = MaterialAlertDialogBuilder(this)
            .setTitle("$appLabel keeps stopping")
            .setMessage("Close the app or view app info.")
            .setCancelable(isPreview)
            .setPositiveButton("Close app") { _, _ ->
                if (!isPreview && intent.getStringExtra(AppSpaceEngine.EXTRA_LAUNCH_PKG) != null) {
                    finish()
                }
            }
            .setNegativeButton("App info") { _, _ ->
                if (isPreview) return@setNegativeButton
                if (pkg != null) {
                    lifecycleScope.launch {
                        val (_, msg) = AppSpaceEngine.openSystemAppInfo(
                            context = applicationContext,
                            originalPkg = pkg,
                            userId = userId,
                            isStandalone = isStandalone
                        )
                        Toast.makeText(this@AppSpaceActivity, msg, Toast.LENGTH_SHORT).show()
                    }
                } else {
                    runCatching {
                        startActivity(
                            android.content.Intent(
                                android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                android.net.Uri.parse("package:$packageName")
                            )
                        )
                    }
                }
            }
            .create()

        dlg.setOnShowListener {
            // Secret bypass #1: long-press "Close app"
            dlg.getButton(AlertDialog.BUTTON_POSITIVE)?.setOnLongClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                dlg.dismiss()
                if (isPreview) {
                    Toast.makeText(this, "Secret bypass triggered!", Toast.LENGTH_SHORT).show()
                } else {
                    onBypass()
                }
                true
            }
            // Secret bypass #2: triple-tap the dialog title
            val titleView = dlg.findViewById<TextView>(androidx.appcompat.R.id.alertTitle)
            var taps = 0
            var lastTapMs = 0L
            titleView?.setOnClickListener {
                val now = System.currentTimeMillis()
                taps = if (now - lastTapMs < 650L) taps + 1 else 1
                lastTapMs = now
                if (taps >= 3) {
                    it.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    dlg.dismiss()
                    if (isPreview) {
                        Toast.makeText(this, "Secret bypass triggered!", Toast.LENGTH_SHORT).show()
                    } else {
                        onBypass()
                    }
                }
            }
        }
        dlg.show()
    }

    private var packageRemovedReceiverRegistered = false

    private val packageRemovedReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: android.content.Context?, intent: android.content.Intent?) {
            if (!isFinishing && !isDestroyed && !isDecoyMode) {
                lifecycleScope.launch {
                    AppSpaceEngine.reconcileClonedPackages(applicationContext, activeSpaceUser?.id)
                    if (!isFinishing && !isDestroyed) {
                        renderOpenTabs()
                        renderClonedGrid()
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        XtraSpaceAutoSleepWorker.cancel(applicationContext)
        ContextCompat.registerReceiver(
            this,
            pendingNotifReceiver,
            android.content.IntentFilter(AppSpaceEngine.ACTION_PENDING_NOTIF_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        if (!packageRemovedReceiverRegistered) {
            val pkgFilter = android.content.IntentFilter().apply {
                addAction(android.content.Intent.ACTION_PACKAGE_REMOVED)
                addAction(android.content.Intent.ACTION_PACKAGE_FULLY_REMOVED)
                addDataScheme("package")
            }
            ContextCompat.registerReceiver(
                this,
                packageRemovedReceiver,
                pkgFilter,
                ContextCompat.RECEIVER_EXPORTED
            )
            packageRemovedReceiverRegistered = true
        }
        if (::openTabsCard.isInitialized && !isDecoyMode) {
            renderOpenTabs()
            // Re-sync installed standalone & Private Space clones so uninstalls from App Drawer / App Info disappear immediately
            if (::clonedGrid.isInitialized && !isRefreshing) {
                refreshState(showIndicator = false)
            }
        }
        // Keep bubble alive across all screens as long as any tab is open
        if (!isDecoyMode &&
            AppSpaceEngine.isFloatingBubbleEnabled() &&
            AppSpaceEngine.getOpenSessions().isNotEmpty() &&
            android.provider.Settings.canDrawOverlays(this)
        ) {
            XtraSpaceBubbleService.start(applicationContext)
        }
    }

    override fun onPause() {
        super.onPause()
        runCatching { unregisterReceiver(pendingNotifReceiver) }
        if (packageRemovedReceiverRegistered) {
            runCatching { unregisterReceiver(packageRemovedReceiver) }
            packageRemovedReceiverRegistered = false
        }
        if (!isDecoyMode && AppSpaceEngine.isAutoSleepEnabled()) {
            XtraSpaceAutoSleepWorker.schedule(applicationContext)
        }
        // Ensure floating cat bubble persists on Home screen & other apps while tabs remain open
        if (!isDecoyMode &&
            AppSpaceEngine.isFloatingBubbleEnabled() &&
            AppSpaceEngine.getOpenSessions().isNotEmpty() &&
            android.provider.Settings.canDrawOverlays(this)
        ) {
            XtraSpaceBubbleService.start(applicationContext)
        }
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        if (::scrollContent.isInitialized) {
            applyAdaptiveLayoutForWindow()
        }
    }

    override fun onDestroy() {
        searchJob?.cancel()
        refreshJob?.cancel()
        searchJob = null
        refreshJob = null
        super.onDestroy()
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        val refreshItem = menu.add(0, 1002, 0, "Refresh")
        refreshItem.setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
        val riv = ImageView(this).apply {
            val pad = dp(10)
            setPadding(pad, pad, pad, pad)
            isClickable = true
            isFocusable = true
            contentDescription = "Refresh Xtra Space"
            setImageResource(R.drawable.ic_refresh_lines_24)
            setColorFilter(MaterialColors.getColor(this@AppSpaceActivity, android.R.attr.textColorPrimary, Color.WHITE))
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                refreshState(showIndicator = true)
            }
        }
        refreshActionView = riv
        refreshItem.actionView = riv

        val lockItem = menu.add(0, 1001, 1, "Space Lock")
        lockItem.setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
        val iv = ImageView(this).apply {
            val pad = dp(10)
            setPadding(pad, pad, pad, pad)
            isClickable = true
            isFocusable = true
            contentDescription = "Toggle Xtra Space lock"
            setOnClickListener { toggleLockFromHeader() }
        }
        lockActionView = iv
        syncHeaderLockIcon(animated = false)
        lockItem.actionView = iv
        return true
    }

    private fun toggleLockFromHeader() {
        val currentlyLocked = AppSpaceEngine.isSpaceLockEnabled()
        val next = !currentlyLocked
        val km = getSystemService(KEYGUARD_SERVICE) as? KeyguardManager
        if (next && (km == null || !km.isDeviceSecure)) {
            Toast.makeText(this, "Set a device PIN/pattern/biometric lock in Android Settings first", Toast.LENGTH_LONG).show()
            return
        }
        AppSpaceEngine.setSpaceLockEnabled(next)
        lockActionView?.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        syncHeaderLockIcon(animated = true)
        Toast.makeText(
            this,
            if (next) "Xtra Space locked" else "Xtra Space unlocked",
            Toast.LENGTH_SHORT
        ).show()
    }

    private fun syncHeaderLockIcon(animated: Boolean) {
        val iv = lockActionView ?: return
        val locked = AppSpaceEngine.isSpaceLockEnabled()
        val primary = MaterialColors.getColor(this, androidx.appcompat.R.attr.colorPrimary, Color.WHITE)
        val normal = MaterialColors.getColor(this, android.R.attr.textColorPrimary, Color.WHITE)

        if (animated) {
            iv.animate()
                .scaleX(0.6f)
                .scaleY(0.6f)
                .rotation(if (locked) -16f else 16f)
                .setDuration(110L)
                .withEndAction {
                    iv.setImageResource(if (locked) R.drawable.ic_space_lock_24 else R.drawable.ic_space_unlock_24)
                    iv.setColorFilter(if (locked) primary else normal)
                    iv.animate()
                        .scaleX(1f)
                        .scaleY(1f)
                        .rotation(0f)
                        .setInterpolator(OvershootInterpolator(2.0f))
                        .setDuration(240L)
                        .start()
                }
                .start()
        } else {
            iv.setImageResource(if (locked) R.drawable.ic_space_lock_24 else R.drawable.ic_space_unlock_24)
            iv.setColorFilter(if (locked) primary else normal)
        }
    }

    private fun launchFromShortcut(pkg: String, uid: Int) {
        val isStandalone = uid == 0 || AppSpaceEngine.isStandaloneClone(pkg)
        val doLaunch = {
            lifecycleScope.launch {
                val (ok, msg) = AppSpaceEngine.launchClonedApp(
                    context = applicationContext,
                    packageName = pkg,
                    userId = uid,
                    autoUnhide = true,
                    isStandalone = isStandalone
                )
                if (ok) {
                    AppSpaceEngine.notifyOpenSessionsChanged(applicationContext)
                    if (AppSpaceEngine.isFloatingBubbleEnabled() && android.provider.Settings.canDrawOverlays(this@AppSpaceActivity)) {
                        XtraSpaceBubbleService.start(applicationContext)
                    }
                } else {
                    Toast.makeText(this@AppSpaceActivity, msg, Toast.LENGTH_LONG).show()
                }
                finish()
            }
        }
        if (AppSpaceEngine.isFakeCrashEnabledForApp(pkg)) {
            val label = AppSpaceEngine.getCustomLabel(pkg) ?: runCatching {
                packageManager.getApplicationInfo(pkg, 0).loadLabel(packageManager).toString()
            }.getOrDefault(pkg)
            showFakeCrashCoverDialog(
                appLabel = label,
                pkg = pkg,
                userId = uid,
                isStandalone = isStandalone,
                isPreview = false,
                onBypass = { doLaunch() }
            )
        } else {
            doLaunch()
        }
    }

    private fun authenticateBeforeProceeding(title: String, onUnlocked: () -> Unit) {
        if (AppSpaceEngine.isDecoyPinEnabled() && AppSpaceEngine.hasRealPin() && AppSpaceEngine.hasDecoyPin()) {
            showPinEntryDialog(title, onUnlocked)
            return
        }
        val subtitle = "Confirm device biometric, PIN, or pattern"
        val km = getSystemService(KEYGUARD_SERVICE) as? KeyguardManager
        if (km == null || !km.isDeviceSecure) {
            onUnlocked()
            return
        }
        val fallbackToCredentialIntent = {
            pendingAuthCallback = onUnlocked
            @Suppress("DEPRECATION")
            val authIntent = km.createConfirmDeviceCredentialIntent(title, subtitle)
            if (authIntent != null) {
                legacyCredentialLauncher.launch(authIntent)
            } else {
                pendingAuthCallback = null
                onUnlocked()
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val started = runCatching {
                val prompt = BiometricPrompt.Builder(this)
                    .setTitle(title)
                    .setSubtitle(subtitle)
                    .setAllowedAuthenticators(
                        BiometricManager.Authenticators.BIOMETRIC_STRONG or
                            BiometricManager.Authenticators.BIOMETRIC_WEAK or
                            BiometricManager.Authenticators.DEVICE_CREDENTIAL
                    )
                    .build()
                prompt.authenticate(
                    CancellationSignal(),
                    mainExecutor,
                    object : BiometricPrompt.AuthenticationCallback() {
                        override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) {
                            if (isFinishing || isDestroyed) return
                            onUnlocked()
                        }
                        override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
                            if (isFinishing || isDestroyed) return
                            Toast.makeText(this@AppSpaceActivity, errString ?: "Authentication canceled", Toast.LENGTH_SHORT).show()
                            finish()
                        }
                    }
                )
            }.isSuccess
            if (!started) fallbackToCredentialIntent()
            return
        }
        fallbackToCredentialIntent()
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (::scrollView.isInitialized && ::pullBadge.isInitialized && !isRefreshing) {
            val triggerPx = dp(82).toFloat()
            val maxPullPx = dp(112).toFloat()
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    // Auto-collapse open tabs bar on regular taps outside the tabs bar
                    if (openTabsExpanded && ::openTabsCard.isInitialized && openTabsCard.visibility == View.VISIBLE) {
                        val loc = IntArray(2)
                        openTabsCard.getLocationOnScreen(loc)
                        val insideTabs = ev.rawY >= loc[1] && ev.rawY <= loc[1] + openTabsCard.height
                        if (!insideTabs) {
                            setOpenTabsExpanded(false)
                        }
                    }
                    pullDownX = ev.rawX
                    pullDownY = ev.rawY
                    isPullTracking = scrollView.scrollY == 0 && !scrollView.canScrollVertically(-1)
                    isPullDragging = false
                    pullCrossedThreshold = false
                }
                MotionEvent.ACTION_MOVE -> {
                    if (isPullTracking) {
                        val dx = ev.rawX - pullDownX
                        val dy = ev.rawY - pullDownY
                        if (!isPullDragging) {
                            if (dy > touchSlop && dy > abs(dx) * 1.5f) {
                                isPullDragging = true
                            } else if (abs(dx) > touchSlop || dy < -touchSlop) {
                                isPullTracking = false
                            }
                        }
                        if (isPullDragging) {
                            val damped = (dy * 0.48f).coerceIn(0f, maxPullPx)
                            val progress = (damped / triggerPx).coerceIn(0f, 1f)
                            scrollView.translationY = damped * 0.55f
                            pullBadge.translationY = -dp(64).toFloat() + damped * 0.72f
                            pullBadge.alpha = progress
                            val sc = 0.65f + 0.35f * progress
                            pullBadge.scaleX = sc
                            pullBadge.scaleY = sc
                            refreshIndicator.rotation = damped * 2.2f
                            if (damped >= triggerPx && !pullCrossedThreshold) {
                                pullCrossedThreshold = true
                                pullBadge.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            } else if (damped < triggerPx && pullCrossedThreshold) {
                                pullCrossedThreshold = false
                            }
                            return true
                        }
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (isPullDragging) {
                        val shouldRefresh = pullCrossedThreshold
                        isPullDragging = false
                        isPullTracking = false
                        pullCrossedThreshold = false
                        if (shouldRefresh) {
                            refreshState(showIndicator = true)
                        } else {
                            hidePullBadge()
                        }
                        return true
                    }
                    isPullTracking = false
                }
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    private fun showPullBadgeRefreshing() {
        if (!::pullBadge.isInitialized) return
        pullBadge.animate()
            .translationY(dp(6).toFloat())
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(180L)
            .setInterpolator(DecelerateInterpolator())
            .start()
        scrollView.animate()
            .translationY(dp(44).toFloat())
            .setDuration(180L)
            .setInterpolator(DecelerateInterpolator())
            .start()
        refreshActionView?.animate()?.rotationBy(360f)?.setDuration(550L)?.start()
    }

    private fun hidePullBadge() {
        if (!::pullBadge.isInitialized) return
        pullBadge.animate()
            .translationY(-dp(64).toFloat())
            .alpha(0f)
            .scaleX(0.6f)
            .scaleY(0.6f)
            .setDuration(220L)
            .setInterpolator(DecelerateInterpolator())
            .start()
        scrollView.animate()
            .translationY(0f)
            .setDuration(220L)
            .setInterpolator(DecelerateInterpolator())
            .start()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun initSpaceUi() {
        touchSlop = ViewConfiguration.get(this).scaledTouchSlop
        currentMode = AppSpaceEngine.getPreferredCloneMode()

        setContentView(R.layout.app_space_activity)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        supportActionBar?.title = buildStyledSpaceTitle(isSleeping = AppSpaceEngine.isCachedSpaceSleeping())
        supportActionBar?.subtitle = "Private apps & icon studio"
        // Tapping "XtraSpace" in the toolbar toggles the Open Tabs drawer
        appToolbar.setOnClickListener {
            if (AppSpaceEngine.getOpenSessions().isNotEmpty()) {
                it.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                setOpenTabsExpanded(!openTabsExpanded)
            }
        }

        scrollView = findViewById(R.id.space_scroll_view)
        pullBadge = findViewById(R.id.space_pull_badge)
        refreshIndicator = findViewById(R.id.space_refresh_indicator)
        bottomSearchDock = findViewById(R.id.space_bottom_search_dock)
        searchResultsCard = findViewById(R.id.space_search_results_card)
        introCard = findViewById(R.id.space_intro_card)
        introDismissBtn = findViewById(R.id.btn_space_intro_dismiss)
        openTabsCard = findViewById(R.id.space_open_tabs_card)
        openTabsScroll = findViewById(R.id.space_open_tabs_scroll)
        openTabsContainer = findViewById(R.id.space_open_tabs_container)
        scrollContent = findViewById(R.id.space_scroll_content)
        workWarningCard = findViewById(R.id.space_work_warning_card)
        workWarningTitle = findViewById(R.id.space_work_warning_title)
        workWarningDesc = findViewById(R.id.space_work_warning_desc)
        removeWorkBtn = findViewById(R.id.btn_space_remove_work)
        statusTitle = findViewById(R.id.space_status_title)
        statusSubtitle = findViewById(R.id.space_status_subtitle)
        statusCard = findViewById(R.id.space_status_card)
        cardSettingsBtn = findViewById(R.id.btn_space_card_settings)
        cardSettingsPanel = findViewById(R.id.space_card_settings_panel)
        bubbleSwitch = findViewById(R.id.space_bubble_switch)
        bubbleEdgeRow = findViewById(R.id.space_bubble_edge_row)
        bubbleEdgeValue = findViewById(R.id.space_bubble_edge_value)
        bubbleEdgeValue.text = AppSpaceEngine.getBubbleEdge().label
        bubbleEdgeRow.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            val edges = AppSpaceEngine.BubbleEdge.entries
            val curIdx = edges.indexOf(AppSpaceEngine.getBubbleEdge()).coerceAtLeast(0)
            MaterialAlertDialogBuilder(this)
                .setTitle("XtraSpace Bubble Edge")
                .setSingleChoiceItems(edges.map { e -> e.label }.toTypedArray(), curIdx) { dlg, which ->
                    val chosen = edges[which]
                    AppSpaceEngine.setBubbleEdge(applicationContext, chosen)
                    bubbleEdgeValue.text = chosen.label
                    dlg.dismiss()
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }

        cardSettingsBtn.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            cardSettingsExpanded = !cardSettingsExpanded
            cardSettingsBtn.animate()
                .rotationBy(if (cardSettingsExpanded) 180f else -180f)
                .setDuration(260L)
                .setInterpolator(DecelerateInterpolator())
                .start()
            android.transition.TransitionManager.beginDelayedTransition(statusCard)
            cardSettingsPanel.visibility = if (cardSettingsExpanded) View.VISIBLE else View.GONE
        }
        decoyRow = findViewById(R.id.space_decoy_row)
        decoySubtitle = findViewById(R.id.space_decoy_subtitle)
        decoySwitch = findViewById(R.id.space_decoy_switch)
        autoSleepSubtitle = findViewById(R.id.space_autosleep_subtitle)
        autoSleepSwitch = findViewById(R.id.space_autosleep_switch)
        autoSleepSlider = findViewById(R.id.space_autosleep_slider)
        statusActions = findViewById(R.id.space_status_actions)
        primaryBtn = findViewById(R.id.btn_space_primary)
        manageBtn = findViewById(R.id.btn_space_manage)
        searchInput = findViewById(R.id.space_search_input)
        searchProgress = findViewById(R.id.space_search_progress)
        searchHint = findViewById(R.id.space_search_hint)
        searchResultsContainer = findViewById(R.id.space_search_results)
        clonedCard = findViewById(R.id.space_cloned_card)
        clonedHeader = findViewById(R.id.space_cloned_header)
        clonedGrid = findViewById(R.id.space_cloned_grid)

        gridAdapter = ClonedGridAdapter()
        clonedGrid.layoutManager = GridLayoutManager(this, 2, RecyclerView.HORIZONTAL, false)
        clonedGrid.adapter = gridAdapter
        applyAdaptiveLayoutForWindow()
        renderOpenTabs()

        introCard.visibility = if (AppSpaceEngine.isIntroDismissed()) View.GONE else View.VISIBLE
        introDismissBtn.setOnClickListener {
            AppSpaceEngine.setIntroDismissed(true)
            introCard.animate()
                .alpha(0f)
                .scaleY(0.96f)
                .setDuration(180L)
                .withEndAction {
                    introCard.visibility = View.GONE
                    introCard.alpha = 1f
                    introCard.scaleY = 1f
                }
                .start()
        }

        val rootContainer = findViewById<View>(R.id.space_root_container)
        moe.shizuku.manager.app.AppFontHelper.applyToView(this, rootContainer)
        val dockBasePadBottom = bottomSearchDock.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(rootContainer) { v, insets ->
            val sys = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            val bottomOffset = maxOf(sys.bottom, ime.bottom)
            v.setPadding(sys.left, 0, sys.right, 0)
            bottomSearchDock.setPadding(
                bottomSearchDock.paddingLeft,
                bottomSearchDock.paddingTop,
                bottomSearchDock.paddingRight,
                dockBasePadBottom + bottomOffset
            )
            if (ime.bottom > 0 && searchResultsCard.visibility == View.VISIBLE) {
                scrollView.post { scrollView.fullScroll(View.FOCUS_DOWN) }
            }
            insets
        }
        ViewCompat.requestApplyInsets(rootContainer)

        // Floating glass bubble toggle (upright cat, spins 360° & drops open tabs)
        bubbleSwitch.isChecked = AppSpaceEngine.isFloatingBubbleEnabled() && android.provider.Settings.canDrawOverlays(this)
        bubbleSwitch.setOnCheckedChangeListener { _, checked ->
            if (checked && !android.provider.Settings.canDrawOverlays(this)) {
                AppSpaceEngine.setFloatingBubbleEnabled(true)
                bubbleSwitch.isChecked = false
                Toast.makeText(this, "Grant 'Display over other apps' to enable the floating bubble", Toast.LENGTH_LONG).show()
                startActivity(
                    android.content.Intent(
                        android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        android.net.Uri.parse("package:$packageName")
                    )
                )
                return@setOnCheckedChangeListener
            }
            AppSpaceEngine.setFloatingBubbleEnabled(checked)
            if (checked) {
                if (AppSpaceEngine.getOpenSessions().isNotEmpty()) {
                    XtraSpaceBubbleService.start(applicationContext)
                    Toast.makeText(this, "Floating bubble ready — tap to spin & view tabs", Toast.LENGTH_SHORT).show()
                } else {
                    XtraSpaceBubbleService.stop(applicationContext)
                    Toast.makeText(this, "Floating bubble enabled — appears when a tab opens", Toast.LENGTH_SHORT).show()
                }
            } else {
                XtraSpaceBubbleService.stop(applicationContext)
            }
        }

        // Decoy PIN toggle & setup (opens convincing empty space on decoy code)
        syncDecoySubtitle()
        decoySwitch.isChecked = AppSpaceEngine.isDecoyPinEnabled()
        decoyRow.setOnClickListener {
            if (!isDecoyMode) showPinSetupDialog()
        }
        decoySwitch.setOnCheckedChangeListener { _, checked ->
            if (isDecoyMode) {
                decoySwitch.isChecked = false
                return@setOnCheckedChangeListener
            }
            if (checked) {
                if (!AppSpaceEngine.hasRealPin() || !AppSpaceEngine.hasDecoyPin()) {
                    decoySwitch.isChecked = false
                    showPinSetupDialog()
                } else {
                    AppSpaceEngine.setDecoyPinEnabled(true)
                    AppSpaceEngine.setSpaceLockEnabled(true)
                    syncHeaderLockIcon(animated = true)
                    syncDecoySubtitle()
                }
            } else {
                AppSpaceEngine.setDecoyPinEnabled(false)
                syncDecoySubtitle()
            }
        }

        // Auto-sleep timer toggle & Material 3 slider (5..60 min)
        val sleepMins = AppSpaceEngine.getAutoSleepMinutes()
        autoSleepSwitch.isChecked = AppSpaceEngine.isAutoSleepEnabled()
        autoSleepSlider.value = sleepMins.toFloat()
        autoSleepSlider.visibility = if (autoSleepSwitch.isChecked) View.VISIBLE else View.GONE
        autoSleepSubtitle.text = "Sleep & close tabs after $sleepMins min idle"
        autoSleepSwitch.setOnCheckedChangeListener { _, checked ->
            AppSpaceEngine.setAutoSleepEnabled(checked)
            autoSleepSlider.visibility = if (checked) View.VISIBLE else View.GONE
            if (checked) {
                XtraSpaceAutoSleepWorker.schedule(applicationContext)
            } else {
                XtraSpaceAutoSleepWorker.cancel(applicationContext)
            }
        }
        autoSleepSlider.addOnChangeListener { _, value, fromUser ->
            val mins = value.toInt().coerceIn(5, 60)
            autoSleepSubtitle.text = "Sleep & close tabs after $mins min idle"
            if (fromUser) {
                AppSpaceEngine.setAutoSleepMinutes(mins)
                if (AppSpaceEngine.isAutoSleepEnabled()) {
                    XtraSpaceAutoSleepWorker.schedule(applicationContext)
                }
            }
        }

        primaryBtn.setOnClickListener {
            if (AppSpaceEngine.isCachedSpaceSleeping()) {
                val msg = moe.shizuku.manager.cloner.container.XtraContainerManager.wakeContainerSpace()
                Toast.makeText(this@AppSpaceActivity, msg, Toast.LENGTH_SHORT).show()
                renderStatusCard()
            } else {
                primaryBtn.isEnabled = false
                lifecycleScope.launch {
                    val msg = moe.shizuku.manager.cloner.container.XtraContainerManager.optimizeResources(applicationContext)
                    primaryBtn.isEnabled = true
                    Toast.makeText(this@AppSpaceActivity, msg, Toast.LENGTH_LONG).show()
                    renderStatusCard()
                }
            }
        }

        manageBtn.setOnClickListener {
            showManageSpaceDialog()
        }

        removeWorkBtn.setOnClickListener {
            val legacy = allUsers.firstOrNull { it.isManagedProfile } ?: return@setOnClickListener
            showLegacyWorkProfileDialog(legacy)
        }

        searchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                runDebouncedSearch(s?.toString().orEmpty())
            }
        })

        refreshState(showIndicator = false)
    }

    // Mode selector replaced with unified single-space flow

    // =========================================================================
    // Live Progress Dialog & MT-Style Clone → Color Scheme → Icon Studio Wizard
    // =========================================================================

    private class CloneProgressDialog(
        val dialog: AlertDialog,
        val progressBar: LinearProgressIndicator,
        val percentTv: TextView,
        val stageTv: TextView,
        val detailTv: TextView
    ) {
        fun update(p: AppSpaceEngine.CloneProgress) {
            progressBar.setProgressCompat(p.percent.coerceIn(0, 100), true)
            percentTv.text = "${p.percent.coerceIn(0, 100)}%"
            stageTv.text = p.stage
            detailTv.text = p.detail
            detailTv.visibility = if (p.detail.isBlank()) View.GONE else View.VISIBLE
        }

        fun dismissSafe() {
            runCatching { if (dialog.isShowing) dialog.dismiss() }
        }
    }

    private fun showProgressDialog(title: String, initialStage: String): CloneProgressDialog {
        val onSurface = MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurface, Color.WHITE)
        val onSurfaceVar = MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurfaceVariant, Color.LTGRAY)
        val primary = MaterialColors.getColor(this, androidx.appcompat.R.attr.colorPrimary, Color.BLUE)

        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(14), dp(24), dp(18))
        }
        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val stageTv = TextView(this).apply {
            text = initialStage
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(onSurface)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val percentTv = TextView(this).apply {
            text = "0%"
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(primary)
        }
        topRow.addView(stageTv)
        topRow.addView(percentTv)

        val progressBar = LinearProgressIndicator(this).apply {
            max = 100
            progress = 5
            trackCornerRadius = dp(6)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(12)
                bottomMargin = dp(8)
            }
        }
        val detailTv = TextView(this).apply {
            textSize = 12f
            setTextColor(onSurfaceVar)
        }

        wrap.addView(topRow)
        wrap.addView(progressBar)
        wrap.addView(detailTv)

        val dlg = MaterialAlertDialogBuilder(this)
            .setTitle(title)
            .setView(wrap)
            .setCancelable(false)
            .create()
        dlg.setOnShowListener {
            moe.shizuku.manager.app.AppFontHelper.applyToView(this, dlg.window?.decorView)
        }
        dlg.show()
        return CloneProgressDialog(dlg, progressBar, percentTv, stageTv, detailTv)
    }

    /**
     * Runs pre-clone feasibility checks before touching the APK:
     * - Banking / wallet / payment / authenticator apps -> blocked entirely.
     * - Full customization feasible -> seamlessly proceeds to Color Scheme -> Icon Studio -> User 0 (no profile badge).
     * - Integrity / strict signature / system caveats -> presents the user's most viable options or Abort.
     */
    private fun startCloneWorkflow(packageName: String, appLabel: String) {
        val checkDlg = showProgressDialog("Checking $appLabel", "Running compatibility & integrity checks…")
        lifecycleScope.launch {
            val report = AppSpaceEngine.assessCloneFeasibility(applicationContext, packageName)
            checkDlg.dismissSafe()
            if (isFinishing || isDestroyed) return@launch

            when (report.tier) {
                AppSpaceEngine.CloneFeasibilityTier.BLOCKED_BANKING -> {
                    val dlg = MaterialAlertDialogBuilder(this@AppSpaceActivity)
                        .setTitle("Cannot Clone ${report.label}")
                        .setMessage(
                            report.reasons.joinToString("\n• ", prefix = "• ") +
                                "\n\nBanking, payment, and authenticator apps are never cloned in XtraSpace."
                        )
                        .setPositiveButton(android.R.string.ok, null)
                        .create()
                    dlg.setOnShowListener {
                        moe.shizuku.manager.app.AppFontHelper.applyToView(this@AppSpaceActivity, dlg.window?.decorView)
                    }
                    dlg.show()
                }

                AppSpaceEngine.CloneFeasibilityTier.FULL_CUSTOM_FEASIBLE -> {
                    val opts = listOf(
                        CloneChoiceOption(
                            title = "Instant Container (Recommended)",
                            subtitle = "Zero Android user space · <1s setup · auto-reaps to 0 MB idle RAM · hidden from app drawer",
                            recommended = true
                        ) { runInstantContainerClone(packageName, report.label) },
                        CloneChoiceOption(
                            title = "Rebuild APK (Isolated Standalone)",
                            subtitle = "Standalone copy ($packageName.xtra) on User 0 with custom icon & name · zero user space"
                        ) { runResignedCloneWizard(packageName, report.label, targetUserId = 0) }
                    )
                    showCloneChoiceDialog(
                        title = "Add ${report.label} to XtraSpace",
                        subtitle = "Run inside the self-contained zero-user-space container, or build an isolated standalone copy.",
                        options = opts
                    )
                }

                AppSpaceEngine.CloneFeasibilityTier.COMPLICATED_INTEGRITY -> {
                    val reasonText = report.reasons.joinToString("\n") { "• $it" }
                    val opts = listOf(
                        CloneChoiceOption(
                            title = "Instant Container (Zero User Space)",
                            subtitle = "Fast isolated sandbox slot · auto-reaps to 0 MB idle RAM when closed",
                            recommended = true
                        ) { runInstantContainerClone(packageName, report.label) },
                        CloneChoiceOption(
                            title = "Try Isolated Standalone (.xtra)",
                            subtitle = "Standalone $packageName.xtra on User 0 · some strict integrity checks may fail"
                        ) { runResignedCloneWizard(packageName, report.label, targetUserId = 0) }
                    )
                    showCloneChoiceDialog(
                        title = "Compatibility Note: ${report.label}",
                        subtitle = "$reasonText\n\nChoose how to run ${report.label} inside XtraSpace.",
                        options = opts
                    )
                }
            }
        }
    }

    private fun runInstantContainerClone(packageName: String, appLabel: String) {
        val overlay = moe.shizuku.manager.plugins.PluginInstallOverlay.show(
            context = this,
            pluginTitle = appLabel,
            iconRes = R.drawable.ic_app_space_24,
            actionLabel = "Installing…",
            initialDetail = "Creating isolated container sandbox…"
        )
        lifecycleScope.launch {
            val (ok, msg) = moe.shizuku.manager.cloner.container.XtraContainerManager.installAppIntoContainer(
                context = applicationContext,
                packageName = packageName
            ) { prog ->
                withContext(Dispatchers.Main) { overlay.update(prog.percent, prog.stage) }
            }
            overlay.dismissSafe()
            if (isFinishing || isDestroyed) return@launch
            Toast.makeText(this@AppSpaceActivity, msg, Toast.LENGTH_LONG).show()
            if (ok) {
                renderStatusCard()
                renderClonedGrid()
            }
        }
    }

    private data class CloneChoiceOption(
        val title: String,
        val subtitle: String,
        val recommended: Boolean = false,
        val onSelect: () -> Unit
    )

    /**
     * Clean, scrollable Material 3 choice dialog that avoids Android AlertController's broken
     * setMessage() + setSingleChoiceItems() combination. Tapping an option immediately proceeds.
     */
    private fun showCloneChoiceDialog(
        title: String,
        subtitle: String,
        options: List<CloneChoiceOption>
    ) {
        if (isFinishing || isDestroyed) return
        val primary = MaterialColors.getColor(this, androidx.appcompat.R.attr.colorPrimary, Color.parseColor("#6B7AE8"))
        val cardBg = MaterialColors.getColor(this, com.google.android.material.R.attr.colorSurfaceContainerHigh, Color.DKGRAY)
        val recBg = ColorUtils.setAlphaComponent(primary, 28)
        val onSurface = MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurface, Color.WHITE)
        val onSurfaceVar = MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurfaceVariant, Color.LTGRAY)

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(8))
        }
        if (subtitle.isNotBlank()) {
            content.addView(TextView(this).apply {
                text = subtitle
                textSize = 13f
                setTextColor(onSurfaceVar)
                setLineSpacing(dp(2).toFloat(), 1.05f)
                setPadding(dp(2), 0, dp(2), dp(12))
            })
        }

        val dlg = MaterialAlertDialogBuilder(this)
            .setTitle(title)
            .setView(android.widget.ScrollView(this).apply { addView(content) })
            .setNegativeButton(android.R.string.cancel, null)
            .create()

        options.forEach { opt ->
            val card = MaterialCardView(this).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(8) }
                radius = dp(16).toFloat()
                isClickable = true
                isFocusable = true
                setCardBackgroundColor(if (opt.recommended) recBg else cardBg)
                strokeWidth = if (opt.recommended) dp(1) else 0
                strokeColor = ColorUtils.setAlphaComponent(primary, 130)
                setOnClickListener {
                    dlg.dismiss()
                    opt.onSelect()
                }
            }
            val inner = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(14), dp(12), dp(14), dp(12))
            }
            inner.addView(TextView(this).apply {
                text = opt.title
                textSize = 14.5f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(if (opt.recommended) primary else onSurface)
            })
            if (opt.subtitle.isNotBlank()) {
                inner.addView(TextView(this).apply {
                    text = opt.subtitle
                    textSize = 12f
                    setTextColor(onSurfaceVar)
                    setPadding(0, dp(2), 0, 0)
                })
            }
            card.addView(inner)
            content.addView(card)
        }

        dlg.setOnShowListener {
            moe.shizuku.manager.app.AppFontHelper.applyToView(this, dlg.window?.decorView)
        }
        dlg.show()
    }

    /**
     * Re-signed APK Clone / Rebuild flow:
     * 1. App Name & Package Name dialog (custom label + custom package name, default <pkg>.xtra)
     * 2. Icon Studio (shape, colors, rim, badge)
     * 3. Live Build, Sign & Install Progress Dialog
     * 4. Clone Ready dialog (Launch Now / Pin to Home)
     */
    private fun runResignedCloneWizard(
        packageName: String,
        appLabel: String,
        targetUserId: Int = AppSpaceEngine.getStandaloneCloneUserId(packageName)
    ) {
        val existingPkg = AppSpaceEngine.getClonePackageForStandalone(packageName)
            ?: AppSpaceEngine.buildClonePackageName(packageName)
        val suggestedLabel = AppSpaceEngine.getCustomLabel(packageName) ?: "$appLabel +"

        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(10), dp(22), dp(4))
        }
        val nameLabelTv = TextView(this).apply {
            text = "App Name"
            textSize = 12f
            setTypeface(typeface, Typeface.BOLD)
        }
        val nameInput = EditText(this).apply {
            setText(suggestedLabel)
            hint = "Custom launcher name"
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_WORDS
        }
        val pkgLabelTv = TextView(this).apply {
            text = "Package Name"
            textSize = 12f
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, dp(12), 0, 0)
        }
        val pkgInput = EditText(this).apply {
            setText(existingPkg)
            hint = "$packageName.xtra"
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI
            isSingleLine = true
        }
        val hintTv = TextView(this).apply {
            text = "Must be a valid Android package name (e.g. $packageName.xtra) and different from the original app."
            textSize = 11.5f
            alpha = 0.72f
            setPadding(0, dp(4), 0, 0)
        }
        wrap.addView(nameLabelTv)
        wrap.addView(nameInput)
        wrap.addView(pkgLabelTv)
        wrap.addView(pkgInput)
        wrap.addView(hintTv)

        val dlg = MaterialAlertDialogBuilder(this)
            .setTitle(if (AppSpaceEngine.isStandaloneClone(packageName)) "Rebuild APK" else "Clone Identity")
            .setView(android.widget.ScrollView(this).apply { addView(wrap) })
            .setPositiveButton("Next: Icon Studio", null)
            .setNegativeButton(android.R.string.cancel, null)
            .create()

        dlg.setOnShowListener {
            moe.shizuku.manager.app.AppFontHelper.applyToView(this, dlg.window?.decorView)
            dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val chosenLabel = nameInput.text?.toString()?.trim().orEmpty().ifEmpty { suggestedLabel }
                val chosenPkg = pkgInput.text?.toString()?.trim().orEmpty()
                val pkgRegex = Regex("^[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)+$")
                when {
                    !pkgRegex.matches(chosenPkg) -> {
                        pkgInput.error = "Enter a valid package name (letters, digits, dots, underscores)"
                    }
                    chosenPkg == packageName || chosenPkg == this@AppSpaceActivity.packageName -> {
                        pkgInput.error = "Must differ from original app and Shizuku"
                    }
                    else -> {
                        dlg.dismiss()
                        ShortcutIconStudio.showCloneIconStudioDialog(
                            activity = this@AppSpaceActivity,
                            packageName = packageName,
                            defaultLabel = chosenLabel,
                            positiveLabel = "Clone & Install"
                        ) { cfg, finalLabel, iconBmp ->
                            val rawBase = ShortcutIconStudio.loadOriginalOrUnmodifiedAppIcon(this@AppSpaceActivity, packageName)
                            val fgBmp = ShortcutIconStudio.renderAdaptiveForegroundIcon(this@AppSpaceActivity, rawBase, cfg, 512)
                            ShortcutIconStudio.saveConfigForPackage(chosenPkg, cfg)
                            ShortcutIconStudio.markCustomIconOverride(chosenPkg, false)
                            executeResignedBuildAndInstall(
                                packageName = packageName,
                                customLabel = finalLabel.ifBlank { chosenLabel },
                                customIcon = iconBmp,
                                adaptiveFgBitmap = fgBmp,
                                targetUserId = targetUserId,
                                customPackageName = chosenPkg
                            )
                        }
                    }
                }
            }
        }
        dlg.show()
    }

    private fun executeResignedBuildAndInstall(
        packageName: String,
        customLabel: String,
        customIcon: Bitmap?,
        adaptiveFgBitmap: Bitmap? = null,
        targetUserId: Int = 0,
        customPackageName: String? = null
    ) {
        val buildDlg = showProgressDialog("Cloning $customLabel", "Starting repackage…")
        lifecycleScope.launch {
            val (ok, msg) = AppSpaceEngine.cloneAppAsStandaloneApk(
                context = applicationContext,
                packageName = packageName,
                customLabel = customLabel,
                colorScheme = null,
                customIconBitmap = customIcon,
                adaptiveFgBitmap = adaptiveFgBitmap,
                targetUserId = targetUserId,
                customPackageName = customPackageName
            ) { prog ->
                withContext(Dispatchers.Main) { buildDlg.update(prog) }
            }
            buildDlg.dismissSafe()
            if (isFinishing || isDestroyed) return@launch

            if (!ok) {
                MaterialAlertDialogBuilder(this@AppSpaceActivity)
                    .setTitle("Clone Failed")
                    .setMessage(msg)
                    .setPositiveButton(android.R.string.ok, null)
                    .show()
                return@launch
            }

            renderStatusCard()
            renderClonedGrid()
            val q = searchInput.text?.toString().orEmpty()
            if (q.trim().length >= 2) runDebouncedSearch(q)

            showCloneChoiceDialog(
                title = "$customLabel Ready",
                subtitle = "$msg\n\nChoose how to access this rebuilt APK:",
                options = listOf(
                    CloneChoiceOption(
                        title = "XtraSpace Only",
                        subtitle = "Keep hidden from app drawer — launch inside XtraSpace, bubble, or Quick Tiles",
                        recommended = true
                    ) {
                        lifecycleScope.launch {
                            AppSpaceEngine.setClonedAppHidden(packageName, targetUserId, hide = true, isStandalone = true)
                            renderClonedGrid()
                            Toast.makeText(this@AppSpaceActivity, "$customLabel kept inside XtraSpace only", Toast.LENGTH_SHORT).show()
                        }
                    },
                    CloneChoiceOption(
                        title = "Pin Shortcut to Home Screen",
                        subtitle = "Keep hidden from app drawer and pin your custom Icon Studio shortcut to Home"
                    ) {
                        lifecycleScope.launch {
                            AppSpaceEngine.setClonedAppHidden(packageName, targetUserId, hide = true, isStandalone = true)
                            val pinned = AppSpaceEngine.pinClonedShortcutToHome(
                                context = this@AppSpaceActivity,
                                packageName = packageName,
                                label = customLabel,
                                userId = targetUserId,
                                customBitmap = customIcon,
                                shortcutIdSuffix = "${System.currentTimeMillis() % 10000}"
                            )
                            renderClonedGrid()
                            Toast.makeText(
                                this@AppSpaceActivity,
                                if (pinned) "Pinned '$customLabel' to Home" else "Hidden from drawer (launcher did not support pinning)",
                                Toast.LENGTH_LONG
                            ).show()
                        }
                    },
                    CloneChoiceOption(
                        title = "Launch Now",
                        subtitle = "Keep inside XtraSpace and open $customLabel immediately"
                    ) {
                        lifecycleScope.launch {
                            AppSpaceEngine.setClonedAppHidden(packageName, targetUserId, hide = true, isStandalone = true)
                            launchClonedAndToast(packageName, userId = targetUserId, isStandalone = true)
                        }
                    }
                )
            )
        }
    }

    private fun showMoveToPrivateSpaceDialog(packageName: String, appLabel: String) {
        val runMove = { uninstallFromMain: Boolean ->
            val space = activeSpaceUser
            if (space == null) {
                showCreateSandboxPicker { created ->
                    if (created != null) executeMoveToPrivateSpace(packageName, appLabel, created.id, uninstallFromMain)
                }
            } else {
                executeMoveToPrivateSpace(packageName, appLabel, space.id, uninstallFromMain)
            }
        }
        showCloneChoiceDialog(
            title = "Move $appLabel to Private Space",
            subtitle = "Android cannot transfer app data across profiles without root, so disabling on your main profile keeps your existing data safe and reversible.",
            options = listOf(
                CloneChoiceOption(
                    title = "Disable on Main Profile (Recommended)",
                    subtitle = "Keeps logins and app data safe & reversible on User 0",
                    recommended = true
                ) { runMove(false) },
                CloneChoiceOption(
                    title = "Uninstall from Main Profile",
                    subtitle = "Fresh login in Private Space · deletes main profile data"
                ) { runMove(true) }
            )
        )
    }

    private fun executeMoveToPrivateSpace(
        packageName: String,
        appLabel: String,
        userId: Int,
        uninstallFromMain: Boolean
    ) {
        val dlg = showProgressDialog("Moving $appLabel", "Preparing Private Space…")
        lifecycleScope.launch {
            val (ok, msg) = AppSpaceEngine.moveAppToPrivateSpace(
                context = applicationContext,
                packageName = packageName,
                userId = userId,
                uninstallFromMain = uninstallFromMain
            ) { prog ->
                withContext(Dispatchers.Main) { dlg.update(prog) }
            }
            dlg.dismissSafe()
            if (isFinishing || isDestroyed) return@launch
            Toast.makeText(this@AppSpaceActivity, msg, Toast.LENGTH_LONG).show()
            if (ok) {
                renderStatusCard()
                renderOpenTabs()
                renderClonedGrid()
                val q = searchInput.text?.toString().orEmpty()
                if (q.trim().length >= 2) runDebouncedSearch(q)
                ShortcutIconStudio.showCustomizerDialog(this@AppSpaceActivity, packageName, appLabel, userId) {
                    renderClonedGrid()
                }
            }
        }
    }

    /**
     * Keep Original Signature (Xtra Sandbox) flow with live progress bar + Icon Studio shortcut option.
     */
    private fun runIntactSandboxClone(
        packageName: String,
        appLabel: String,
        hideFromDrawer: Boolean = true
    ) {
        val space = activeSpaceUser
        if (space == null) {
            showCreateSandboxPicker { createdSpace ->
                if (createdSpace != null) {
                    runIntactSandboxCloneWithUser(packageName, appLabel, createdSpace.id, hideFromDrawer)
                }
            }
            return
        }
        runIntactSandboxCloneWithUser(packageName, appLabel, space.id, hideFromDrawer)
    }

    private fun runIntactSandboxCloneWithUser(
        packageName: String,
        appLabel: String,
        userId: Int,
        hideFromDrawer: Boolean
    ) {
        val dlg = showProgressDialog("Cloning $appLabel", "Preparing XtraSpace…")
        lifecycleScope.launch {
            val (ok, msg) = AppSpaceEngine.cloneApp(packageName, userId, hideFromDrawer = hideFromDrawer) { prog ->
                withContext(Dispatchers.Main) { dlg.update(prog) }
            }
            dlg.dismissSafe()
            if (isFinishing || isDestroyed) return@launch

            if (!ok) {
                Toast.makeText(this@AppSpaceActivity, msg, Toast.LENGTH_LONG).show()
                return@launch
            }

            renderStatusCard()
            renderClonedGrid()
            val q = searchInput.text?.toString().orEmpty()
            if (q.trim().length >= 2) runDebouncedSearch(q)

            // Automatically launch Icon Studio on clone completion so users can save a custom Home shortcut
            ShortcutIconStudio.showCustomizerDialog(this@AppSpaceActivity, packageName, appLabel, userId) {
                renderClonedGrid()
                val note = if (hideFromDrawer) {
                    "$appLabel lives inside XtraSpace only (hidden from app drawer). Use your pinned Home shortcut to launch it anytime."
                } else {
                    "Cloned with original signature. Android locks app-drawer icon/name/colors on profile apps — use the pinned Home shortcut for your custom badge."
                }
                Toast.makeText(this@AppSpaceActivity, note, Toast.LENGTH_LONG).show()
            }
        }
    }

    /**
     * Adapts XtraSpace padding, centered max-width reading area, and cloned grid density
     * seamlessly for compact phones (Pixel/Galaxy), foldables (Pixel 11 Pro Fold folded & unfolded),
     * tablets, and split-screen multi-window resizing.
     */
    private fun applyAdaptiveLayoutForWindow() {
        val widthDp = resources.configuration.screenWidthDp
        val basePad = dp(16)
        val extraSidePx = if (widthDp >= 720) {
            val maxContentPx = dp(680)
            val screenPx = resources.displayMetrics.widthPixels
            ((screenPx - maxContentPx) / 2).coerceAtLeast(basePad)
        } else {
            basePad
        }
        scrollContent.setPadding(
            extraSidePx,
            scrollContent.paddingTop,
            extraSidePx,
            scrollContent.paddingBottom
        )
        bottomSearchDock.setPadding(
            extraSidePx,
            bottomSearchDock.paddingTop,
            extraSidePx,
            bottomSearchDock.paddingBottom
        )
        val desiredRows = when {
            widthDp >= 840 -> 3
            widthDp >= 560 -> 2
            else -> 2
        }
        val lm = clonedGrid.layoutManager as? GridLayoutManager
        if (lm != null && lm.spanCount != desiredRows) {
            lm.spanCount = desiredRows
        }
    }

    private fun syncDecoySubtitle() {
        decoySubtitle.text = when {
            isDecoyMode -> "Open an empty space when entering your decoy code"
            AppSpaceEngine.isDecoyPinEnabled() && AppSpaceEngine.hasRealPin() && AppSpaceEngine.hasDecoyPin() ->
                "Active — tap here to change Real or Decoy PIN"
            else -> "Open an empty space when entering your decoy code"
        }
    }

    private fun showPinEntryDialog(title: String, onUnlocked: () -> Unit) {
        val input = EditText(this).apply {
            hint = "Enter 4–6 digit PIN"
            inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD
        }
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(12), dp(24), dp(4))
            addView(input)
        }
        val dlg = MaterialAlertDialogBuilder(this)
            .setTitle(title)
            .setView(wrap)
            .setCancelable(false)
            .setPositiveButton("Unlock", null)
            .setNegativeButton(android.R.string.cancel) { _, _ -> finish() }
            .create()
        dlg.setOnShowListener {
            moe.shizuku.manager.app.AppFontHelper.applyToView(this, dlg.window?.decorView)
            dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                when (AppSpaceEngine.verifyPin(input.text?.toString().orEmpty())) {
                    AppSpaceEngine.PinVerifyResult.REAL -> {
                        isDecoyMode = false
                        dlg.dismiss()
                        onUnlocked()
                    }
                    AppSpaceEngine.PinVerifyResult.DECOY -> {
                        isDecoyMode = true
                        dlg.dismiss()
                        onUnlocked()
                    }
                    AppSpaceEngine.PinVerifyResult.INVALID -> {
                        input.error = "Incorrect PIN"
                        input.setText("")
                    }
                }
            }
        }
        dlg.show()
    }

    private fun showPinSetupDialog() {
        val realInput = EditText(this).apply {
            hint = "Real PIN (4–6 digits)"
            inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD
        }
        val decoyInput = EditText(this).apply {
            hint = "Decoy PIN (different 4–6 digits)"
            inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD
        }
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(12), dp(24), dp(4))
            addView(realInput)
            addView(decoyInput)
        }
        val dlg = MaterialAlertDialogBuilder(this)
            .setTitle("Configure Decoy PIN")
            .setMessage("Your real PIN opens XtraSpace normally. Entering your decoy PIN opens a clean, empty space.")
            .setView(wrap)
            .setPositiveButton("Save", null)
            .setNeutralButton("Clear PINs") { _, _ ->
                AppSpaceEngine.clearPins()
                decoySwitch.isChecked = false
                syncDecoySubtitle()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        dlg.setOnShowListener {
            moe.shizuku.manager.app.AppFontHelper.applyToView(this, dlg.window?.decorView)
            dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val r = realInput.text?.toString()?.trim().orEmpty()
                val d = decoyInput.text?.toString()?.trim().orEmpty()
                when {
                    r.length !in 4..6 -> realInput.error = "Use 4–6 digits"
                    d.length !in 4..6 -> decoyInput.error = "Use 4–6 digits"
                    r == d -> decoyInput.error = "Must differ from real PIN"
                    else -> {
                        AppSpaceEngine.setRealPin(r)
                        AppSpaceEngine.setDecoyPin(d)
                        AppSpaceEngine.setDecoyPinEnabled(true)
                        AppSpaceEngine.setSpaceLockEnabled(true)
                        decoySwitch.isChecked = true
                        syncHeaderLockIcon(animated = true)
                        syncDecoySubtitle()
                        dlg.dismiss()
                        Toast.makeText(this, "Real & Decoy PIN saved", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
        dlg.show()
    }

    private fun setOpenTabsExpanded(expanded: Boolean) {
        val sessions = AppSpaceEngine.getOpenSessions()
        val show = expanded && sessions.isNotEmpty() && !isDecoyMode
        openTabsExpanded = show
        android.transition.TransitionManager.beginDelayedTransition(openTabsCard)
        openTabsCard.visibility = if (show) View.VISIBLE else View.GONE
    }

    private fun renderOpenTabs() {
        if (isDecoyMode) {
            openTabsCard.visibility = View.GONE
            openTabsExpanded = false
            return
        }
        val rawSessions = AppSpaceEngine.getOpenSessions()
        val sessions = rawSessions.filter { s ->
            if (s.isStandalone && s.userId == 0) {
                val clonePkg = AppSpaceEngine.getClonePackageForStandalone(s.packageName)
                    ?: return@filter false
                runCatching { packageManager.getPackageInfo(clonePkg, 0); true }.getOrDefault(false)
            } else {
                true
            }
        }
        if (sessions.size != rawSessions.size) {
            lifecycleScope.launch {
                AppSpaceEngine.reconcileClonedPackages(applicationContext, activeSpaceUser?.id)
            }
        }
        openTabsContainer.removeAllViews()
        if (sessions.isEmpty()) {
            openTabsCard.visibility = View.GONE
            openTabsExpanded = false
            XtraSpaceBubbleService.stop(applicationContext)
            return
        }
        openTabsCard.visibility = if (openTabsExpanded) View.VISIBLE else View.GONE

        val primary = MaterialColors.getColor(this, androidx.appcompat.R.attr.colorPrimary, Color.parseColor("#6B7AE8"))
        val onSurface = MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurface, Color.WHITE)
        val onSurfaceVar = MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurfaceVariant, Color.LTGRAY)
        val pillBg = MaterialColors.getColor(this, com.google.android.material.R.attr.colorSurfaceContainerHigh, Color.DKGRAY)

        sessions.forEach { session ->
            val pill = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(10), dp(7), dp(8), dp(7))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = dp(8) }
                background = android.graphics.drawable.GradientDrawable().apply {
                    setColor(pillBg)
                    cornerRadius = dp(18).toFloat()
                    setStroke(dp(1), ColorUtils.setAlphaComponent(primary, 65))
                }
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    launchClonedAndToast(
                        pkg = session.packageName,
                        userId = session.userId,
                        isStandalone = session.isStandalone,
                        freeformWindow = session.inFreeform
                    )
                }
            }

            val iconWrap = FrameLayout(this).apply {
                layoutParams = LinearLayout.LayoutParams(dp(30), dp(30)).apply { marginEnd = dp(8) }
                clipChildren = false
                clipToPadding = false
            }
            val tabBmp = ShortcutIconStudio.loadCrispCloneDisplayBitmap(
                context = this@AppSpaceActivity,
                packageName = session.packageName,
                sizePx = 256,
                fallbackEyeColor = primary
            )
            val iconView = ImageView(this).apply {
                layoutParams = FrameLayout.LayoutParams(dp(26), dp(26), Gravity.CENTER)
                scaleType = ImageView.ScaleType.FIT_CENTER
                adjustViewBounds = true
                if (tabBmp != null) {
                    setImageBitmap(tabBmp)
                } else {
                    setImageResource(R.drawable.ic_app_space_24)
                }
            }
            iconWrap.addView(iconView)
            if (AppSpaceEngine.hasPendingNotification(session.packageName)) {
                iconWrap.addView(XtraSpaceNotificationListener.createRedBellBadgeView(this, sizeDp = 13))
            }

            val textCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
            }
            textCol.addView(TextView(this).apply {
                text = session.label
                textSize = 12f
                typeface = Typeface.DEFAULT_BOLD
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                maxWidth = dp(128)
                setTextColor(onSurface)
            })
            val subText = buildString {
                val isCont = !session.isStandalone &&
                    moe.shizuku.manager.cloner.container.XtraContainerManager.isInstalledInContainer(this@AppSpaceActivity, session.packageName)
                append(if (isCont) "Container" else "Standalone")
                if (session.inFreeform) append(" · Win")
            }
            textCol.addView(TextView(this).apply {
                text = subText
                textSize = 9.5f
                setTextColor(primary)
            })

            val closeBtn = TextView(this).apply {
                text = "✕"
                textSize = 12f
                gravity = Gravity.CENTER
                setTextColor(onSurfaceVar)
                layoutParams = LinearLayout.LayoutParams(dp(28), dp(28)).apply { marginStart = dp(4) }
                contentDescription = "Close ${session.label}"
                setOnClickListener {
                    it.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    lifecycleScope.launch {
                        val (_, msg) = AppSpaceEngine.closeOpenSession(session, context = applicationContext)
                        Toast.makeText(this@AppSpaceActivity, msg, Toast.LENGTH_SHORT).show()
                        renderOpenTabs()
                        renderClonedGrid()
                        renderStatusCard()
                    }
                }
            }

            pill.addView(iconWrap)
            pill.addView(textCol)
            pill.addView(closeBtn)
            moe.shizuku.manager.app.AppFontHelper.applyToView(this, pill)
            openTabsContainer.addView(pill)
        }
    }

    private fun launchClonedAndToast(
        pkg: String,
        userId: Int,
        isStandalone: Boolean,
        freeformWindow: Boolean = false,
        bypassFakeCrash: Boolean = false
    ) {
        if (!bypassFakeCrash && AppSpaceEngine.isFakeCrashEnabledForApp(pkg)) {
            val label = AppSpaceEngine.getCustomLabel(pkg) ?: runCatching {
                packageManager.getApplicationInfo(pkg, 0).loadLabel(packageManager).toString()
            }.getOrDefault(pkg)
            showFakeCrashCoverDialog(
                appLabel = label,
                pkg = pkg,
                userId = userId,
                isStandalone = isStandalone,
                isPreview = false,
                onBypass = { launchClonedAndToast(pkg, userId, isStandalone, freeformWindow, bypassFakeCrash = true) }
            )
            return
        }
        lifecycleScope.launch {
            if (AppSpaceEngine.isAutoSleepEnabled()) {
                XtraSpaceAutoSleepWorker.schedule(applicationContext)
            }
            val (ok, msg) = AppSpaceEngine.launchClonedApp(
                context = applicationContext,
                packageName = pkg,
                userId = userId,
                autoUnhide = true,
                isStandalone = isStandalone,
                asDocumentCard = true,
                freeformWindow = freeformWindow
            )
            if (!ok) {
                Toast.makeText(this@AppSpaceActivity, msg, Toast.LENGTH_LONG).show()
            } else {
                // Auto-open the tabs bar when a new tab opens!
                openTabsExpanded = true
                AppSpaceEngine.notifyOpenSessionsChanged(applicationContext)
                if (AppSpaceEngine.isFloatingBubbleEnabled() && android.provider.Settings.canDrawOverlays(this@AppSpaceActivity)) {
                    XtraSpaceBubbleService.start(applicationContext)
                }
            }
            renderOpenTabs()
            renderClonedGrid()
        }
    }

    private fun showCreateSandboxPicker(onCreated: ((AppSpaceEngine.SpaceUser?) -> Unit)? = null) {
        val prefs = AppSpaceEngine.SandboxPreference.entries
        val labels = prefs.map { "${it.label}\n${it.description}" }.toTypedArray()
        MaterialAlertDialogBuilder(this)
            .setTitle("Create Xtra Sandbox")
            .setItems(labels) { _, which ->
                val chosen = prefs[which]
                primaryBtn.isEnabled = false
                primaryBtn.text = "Creating…"
                lifecycleScope.launch {
                    val (_, msg) = AppSpaceEngine.createDuplicateSpace(chosen)
                    primaryBtn.isEnabled = true
                    Toast.makeText(this@AppSpaceActivity, msg, Toast.LENGTH_LONG).show()
                    allUsers = AppSpaceEngine.listUsers()
                    activeSpaceUser = AppSpaceEngine.resolveSpaceUser(allUsers)
                    renderStatusCard()
                    renderClonedGrid()
                    onCreated?.invoke(activeSpaceUser)
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showManageSpaceDialog() {
        val isSleeping = AppSpaceEngine.isCachedSpaceSleeping()
        val reapSec = moe.shizuku.manager.cloner.container.XtraContainerManager.getIdleReapSeconds()
        val reapLabel = if (reapSec <= 0) "Off" else "${reapSec}s idle"
        val actions = mutableListOf<Pair<String, () -> Unit>>()

        actions.add("Import External APK into Container…" to {
            externalApkPicker.launch(arrayOf("application/vnd.android.package-archive", "*/*"))
        })
        actions.add("Optimize RAM, Battery & Trim Caches" to {
            lifecycleScope.launch {
                val msg = moe.shizuku.manager.cloner.container.XtraContainerManager.optimizeResources(applicationContext)
                Toast.makeText(this@AppSpaceActivity, msg, Toast.LENGTH_LONG).show()
                renderStatusCard()
            }
        })
        actions.add(
            (if (isSleeping) "Wake XtraSpace Container" else "Sleep XtraSpace Container (0 MB RAM)") to {
                lifecycleScope.launch {
                    val msg = if (isSleeping) {
                        moe.shizuku.manager.cloner.container.XtraContainerManager.wakeContainerSpace()
                    } else {
                        moe.shizuku.manager.cloner.container.XtraContainerManager.sleepContainerSpace(applicationContext)
                    }
                    Toast.makeText(this@AppSpaceActivity, msg, Toast.LENGTH_LONG).show()
                    renderStatusCard()
                    renderOpenTabs()
                }
            }
        )
        actions.add("Background Idle Auto-Reap: $reapLabel" to {
            val labels = arrayOf(
                "Ultra-Light (15s after backgrounding)",
                "Balanced (60s after backgrounding · Recommended)",
                "Relaxed (3 min after backgrounding)",
                "Manual Only (Keep slots until closed)"
            )
            val values = intArrayOf(15, 60, 180, 0)
            val pre = values.indexOfFirst { it == reapSec }.coerceAtLeast(1)
            MaterialAlertDialogBuilder(this)
                .setTitle("Idle Slot Auto-Reap")
                .setSingleChoiceItems(labels, pre) { d, which ->
                    moe.shizuku.manager.cloner.container.XtraContainerManager.setIdleReapSeconds(values[which])
                    Toast.makeText(
                        this,
                        if (values[which] == 0) "Manual slot cleanup selected" else "Idle slots auto-reap after ${values[which]}s",
                        Toast.LENGTH_SHORT
                    ).show()
                    d.dismiss()
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        })

        val privNotifOn = AppSpaceEngine.isPrivateNotifEnabled()
        actions.add((if (privNotifOn) "Private Notifications: ON (Default mask)" else "Private Notifications: OFF (Tap to enable)") to {
            val next = !privNotifOn
            AppSpaceEngine.setPrivateNotifEnabled(next)
            if (next && !XtraSpaceNotificationListener.isListenerEnabled(this)) {
                Toast.makeText(this, "Enable Shizuku Xtra under Notification Access to mask notifications", Toast.LENGTH_LONG).show()
                XtraSpaceNotificationListener.openNotificationAccessSettings(this)
            } else {
                Toast.makeText(this, if (next) "Private Notifications ON" else "Private Notifications OFF", Toast.LENGTH_SHORT).show()
            }
        })
        actions.add("Custom Notification Suite (XtraSpace)" to {
            startActivity(
                android.content.Intent(
                    this,
                    moe.shizuku.manager.notifications.NotificationControlActivity::class.java
                ).apply {
                    putExtra(moe.shizuku.manager.notifications.NotificationControlActivity.EXTRA_OPEN_XTRASPACE_TAB, true)
                }
            )
        })

        actions.add("Freeze All & Lock (Panic)" to {
            MaterialAlertDialogBuilder(this)
                .setTitle("Freeze All & Lock XtraSpace?")
                .setMessage("Reaps all active container slots to 0 MB RAM, trims caches, stops standalone clones, clears open tabs, and turns on XtraSpace Lock.")
                .setPositiveButton("Freeze & Lock") { _, _ ->
                    lifecycleScope.launch {
                        val (_, msg) = AppSpaceEngine.panicFreezeAndLock(null, applicationContext)
                        XtraSpaceBubbleService.stop(applicationContext)
                        Toast.makeText(this@AppSpaceActivity, msg, Toast.LENGTH_LONG).show()
                        syncHeaderLockIcon(animated = true)
                        refreshState(showIndicator = true)
                    }
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        })

        // Optional one-tap cleanup ONLY if an old Android secondary profile was left behind from an older version
        val legacyProfiles = allUsers.filter { it.id > 0 }
        if (legacyProfiles.isNotEmpty() && ShizukuShell.isAvailable()) {
            val firstLegacy = legacyProfiles.first()
            actions.add("Clean Up Old Android Profile (User ${firstLegacy.id})…" to {
                MaterialAlertDialogBuilder(this)
                    .setTitle("Remove Old Android Profile (User ${firstLegacy.id})?")
                    .setMessage("XtraSpace now runs natively inside its own zero-user-space container and no longer needs User ${firstLegacy.id}. Remove that legacy profile now?")
                    .setPositiveButton("Remove Legacy Profile") { _, _ ->
                        lifecycleScope.launch {
                            val (_, msg) = AppSpaceEngine.removeSpaceUser(firstLegacy.id)
                            Toast.makeText(this@AppSpaceActivity, msg, Toast.LENGTH_LONG).show()
                            refreshState(showIndicator = true)
                        }
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            })
        }

        actions.add("Show Container Rules & Resource Tips" to {
            AppSpaceEngine.setIntroDismissed(false)
            introCard.alpha = 0f
            introCard.visibility = View.VISIBLE
            introCard.animate().alpha(1f).setDuration(180L).start()
            scrollView.post { scrollView.smoothScrollTo(0, 0) }
        })

        MaterialAlertDialogBuilder(this)
            .setTitle("XtraSpace Container Tools")
            .setItems(actions.map { it.first }.toTypedArray()) { _, which ->
                actions[which].second()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showLegacyWorkProfileDialog(legacy: AppSpaceEngine.SpaceUser) {
        MaterialAlertDialogBuilder(this)
            .setTitle("Legacy Work Profile (User ${legacy.id})")
            .setMessage("This profile uses Android's Managed/Work type, which enables Work tabs and system badges across the device.")
            .setPositiveButton("Rename to Xtra Space") { _, _ ->
                lifecycleScope.launch {
                    val (_, msg) = AppSpaceEngine.renameSpaceToXtra(legacy.id)
                    Toast.makeText(this@AppSpaceActivity, msg, Toast.LENGTH_SHORT).show()
                    refreshState(showIndicator = true)
                }
            }
            .setNeutralButton("Remove Profile") { _, _ ->
                MaterialAlertDialogBuilder(this)
                    .setTitle("Delete Legacy Work Profile?")
                    .setMessage("This permanently removes User ${legacy.id} (${legacy.name}) and all apps/data inside it.")
                    .setPositiveButton("Delete") { _, _ ->
                        lifecycleScope.launch {
                            val (_, msg) = AppSpaceEngine.removeSpaceUser(legacy.id)
                            Toast.makeText(this@AppSpaceActivity, msg, Toast.LENGTH_LONG).show()
                            refreshState(showIndicator = true)
                        }
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == android.R.id.home) {
            finish()
            return true
        }
        return super.onOptionsItemSelected(item)
    }

    private fun refreshState(showIndicator: Boolean) {
        if (isRefreshing) return
        isRefreshing = true
        if (showIndicator) showPullBadgeRefreshing()

        refreshJob?.cancel()
        refreshJob = lifecycleScope.launch {
            try {
                allUsers = AppSpaceEngine.listUsers()
                activeSpaceUser = AppSpaceEngine.resolveSpaceUser(allUsers)
                AppSpaceEngine.reconcileClonedPackages(applicationContext, activeSpaceUser?.id)
                lastUpdatedLabel = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())

                renderStatusCard()
                renderOpenTabs()
                renderClonedGrid()

                val currentQ = searchInput.text?.toString().orEmpty()
                if (currentQ.trim().length >= 2) {
                    runDebouncedSearch(currentQ)
                }
                if (showIndicator) {
                    delay(260L)
                }
            } finally {
                isRefreshing = false
                if (showIndicator) hidePullBadge()
            }
        }
    }

    /**
     * Renders `"XtraSpace"` as ONE joined word with ONLY `"Xtra"` underlined in the active theme color.
     * `"Space"` stays default text color with no underline.
     * When asleep, places a tiny crescent moon icon in the upper right of the `"e"` in `"Space"`.
     */
    private fun buildStyledSpaceTitle(isSleeping: Boolean, suffix: String = ""): CharSequence {
        val primary = MaterialColors.getColor(this, androidx.appcompat.R.attr.colorPrimary, Color.parseColor("#6B7AE8"))
        val sb = SpannableStringBuilder()
        sb.append("Xtra")
        sb.setSpan(ForegroundColorSpan(primary), 0, 4, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        sb.setSpan(UnderlineSpan(), 0, 4, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        sb.setSpan(android.text.style.StyleSpan(Typeface.BOLD), 0, 4, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        sb.append("Space")

        if (isSleeping) {
            val moon = ContextCompat.getDrawable(this, R.drawable.ic_space_moon_16)?.mutate()
            if (moon != null) {
                val sizePx = dp(11)
                moon.setBounds(0, 0, sizePx, sizePx)
                moon.setTint(primary)
                val start = sb.length
                sb.append("\u200A")
                val moonSpan = object : ImageSpan(moon, ALIGN_BASELINE) {
                    override fun draw(
                        canvas: Canvas,
                        text: CharSequence,
                        start: Int,
                        end: Int,
                        x: Float,
                        top: Int,
                        y: Int,
                        bottom: Int,
                        paint: Paint
                    ) {
                        val b = drawable
                        canvas.save()
                        val fm = paint.fontMetricsInt
                        val capTop = y + fm.ascent
                        val transY = (capTop - b.bounds.height() * 0.08f)
                        canvas.translate(x, transY)
                        b.draw(canvas)
                        canvas.restore()
                    }
                }
                sb.setSpan(moonSpan, start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }

        if (suffix.isNotEmpty()) {
            sb.append(suffix)
        }
        return sb
    }

    private fun renderStatusCard() {
        workWarningCard.visibility = View.GONE

        val isSleeping = AppSpaceEngine.isCachedSpaceSleeping()
        supportActionBar?.title = buildStyledSpaceTitle(isSleeping)

        val updatedSuffix = if (lastUpdatedLabel.isNotEmpty()) " · Updated $lastUpdatedLabel" else ""
        val containerApps = moe.shizuku.manager.cloner.container.XtraContainerManager.listContainerApps(this)
        val stats = moe.shizuku.manager.cloner.container.XtraContainerManager.collectResourceStats(this)
        val totalClones = if (isDecoyMode) 0 else (
            containerApps.map { it.packageName }.toSet() +
                AppSpaceEngine.getStandaloneClones().keys
            ).size
        val storageMb = String.format(Locale.US, "%.1f MB", stats.totalStorageBytes / (1024.0 * 1024.0))
        val ramStr = if (stats.activeSlotCount > 0) {
            "${stats.activeSlotCount} active slot(s) · ${stats.activeSlotRamKb / 1024} MB RAM"
        } else {
            "0 MB idle RAM"
        }

        val runState = if (isSleeping) "Asleep" else "Active"
        statusTitle.text = buildStyledSpaceTitle(isSleeping, " · Container")
        statusSubtitle.text = if (totalClones > 0) {
            "$runState · $totalClones app${if (totalClones == 1) "" else "s"} · $storageMb · $ramStr$updatedSuffix"
        } else {
            "$runState · Zero-user-space container · $ramStr$updatedSuffix"
        }
        primaryBtn.visibility = View.VISIBLE
        primaryBtn.text = if (isSleeping) "Wake Space" else "Optimize RAM"
        manageBtn.visibility = View.VISIBLE
        manageBtn.text = "Manage Space"
        statusActions.visibility = View.VISIBLE
    }

    private fun runDebouncedSearch(query: String) {
        searchJob?.cancel()
        val trimmed = query.trim()
        if (trimmed.length < 2) {
            searchProgress.visibility = View.GONE
            searchResultsContainer.removeAllViews()
            searchResultsCard.visibility = View.GONE
            return
        }

        searchProgress.visibility = View.VISIBLE
        searchJob = lifecycleScope.launch {
            delay(180L)
            val matches = AppSpaceEngine.searchAppsToClone(
                applicationContext,
                trimmed,
                activeSpaceUser?.id,
                limit = 10
            )
            searchProgress.visibility = View.GONE
            searchResultsContainer.removeAllViews()
            searchResultsCard.visibility = View.VISIBLE
            if (matches.isEmpty()) {
                searchHint.visibility = View.VISIBLE
                searchHint.text = "No installed apps matched \"$trimmed\"."
            } else {
                searchHint.visibility = View.GONE
                matches.forEach { m ->
                    searchResultsContainer.addView(buildSearchRow(m))
                }
            }
            scrollView.post { scrollView.fullScroll(View.FOCUS_DOWN) }
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun buildSearchRow(item: AppSpaceEngine.AppSearchMatch): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(8), dp(4), dp(8))
        }
        val icon = ImageView(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(38), dp(38)).apply { marginEnd = dp(12) }
            scaleType = ImageView.ScaleType.FIT_CENTER
            val raw = ShortcutIconStudio.loadOriginalOrUnmodifiedAppIcon(this@AppSpaceActivity, item.packageName)
            setImageDrawable(raw)
        }
        val textCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        textCol.addView(TextView(this).apply {
            text = item.label
            textSize = 14f
            setTextColor(MaterialColors.getColor(this, android.R.attr.textColorPrimary))
        })
        textCol.addView(TextView(this).apply {
            text = when {
                item.isCloned -> "${item.packageName} · In Xtra Space"
                item.isSplit -> "${item.packageName} · Split APK"
                else -> item.packageName
            }
            textSize = 11.5f
            setTextColor(MaterialColors.getColor(this, android.R.attr.textColorSecondary))
            maxLines = 1
        })

        val actionBtn = MaterialButton(
            this,
            null,
            com.google.android.material.R.attr.materialButtonTonalStyle
        ).apply {
            text = if (item.isCloned) "Open" else "Clone"
            setOnClickListener {
                if (item.isCloned) {
                    val isStandalone = AppSpaceEngine.isStandaloneClone(item.packageName)
                    val uid = if (isStandalone) {
                        AppSpaceEngine.getStandaloneCloneUserId(item.packageName)
                    } else {
                        activeSpaceUser?.id ?: 0
                    }
                    launchClonedAndToast(item.packageName, uid, isStandalone)
                } else {
                    startCloneWorkflow(item.packageName, item.label)
                }
            }
        }

        row.addView(icon)
        row.addView(textCol)
        row.addView(actionBtn)
        return row
    }

    private fun renderClonedGrid() {
        if (isDecoyMode) {
            gridItems.clear()
            clonedCard.visibility = View.GONE
            gridAdapter.notifyDataSetChanged()
            return
        }
        val containerPkgs = moe.shizuku.manager.cloner.container.XtraContainerManager.listContainerApps(this)
            .map { it.packageName }
            .toSet()
        val standaloneCloned = AppSpaceEngine.getStandaloneClones().keys
        val allPkgs = (containerPkgs + standaloneCloned).sorted()

        gridItems.clear()
        if (allPkgs.isEmpty()) {
            clonedCard.visibility = View.GONE
            gridAdapter.notifyDataSetChanged()
            return
        }
        clonedCard.visibility = View.VISIBLE
        clonedHeader.text = "XtraSpace (${allPkgs.size}) · Tap to launch · Hold for options"

        allPkgs.forEach { pkg ->
            val defaultLabel = moe.shizuku.manager.cloner.container.XtraContainerManager.getContainerApp(this, pkg)?.label
                ?: runCatching {
                    packageManager.getApplicationInfo(pkg, 0).loadLabel(packageManager).toString()
                }.getOrDefault(pkg)
            val customLabel = AppSpaceEngine.getCustomLabel(pkg) ?: defaultLabel
            val isStandalone = pkg in standaloneCloned && pkg !in containerPkgs
            val isContainer = pkg in containerPkgs
            gridItems.add(
                ClonedGridItem(
                    packageName = pkg,
                    displayLabel = customLabel,
                    hasDisguise = SpaceDisguiseNotificationManager.getDisguiseFor(pkg)?.active == true,
                    isStandalone = isStandalone,
                    isContainer = isContainer
                )
            )
        }
        gridAdapter.notifyDataSetChanged()
    }

    private fun showAppOptionsDialog(item: ClonedGridItem) {
        if (item.isContainer) {
            val pkg = item.packageName
            val label = item.displayLabel
            val containerApp = moe.shizuku.manager.cloner.container.XtraContainerManager.getContainerApp(this, pkg)
            val slotNum = (containerApp?.slotIndex ?: 0) + 1
            val appCrashOn = AppSpaceEngine.isFakeCrashEnabledForApp(pkg)
            val actions = mutableListOf<Pair<String, () -> Unit>>(
                "Open $label (Container Slot $slotNum)" to {
                    launchClonedAndToast(pkg, 0, isStandalone = false)
                },
                "Kill Slot Process (Free 100% RAM)" to {
                    moe.shizuku.manager.cloner.container.XtraContainerManager.reapSlot(this, containerApp?.slotIndex ?: 0)
                    AppSpaceEngine.removeOpenSession(pkg, 0, false)
                    renderOpenTabs()
                    renderStatusCard()
                    Toast.makeText(this, "Stopped slot $slotNum & freed RAM", Toast.LENGTH_SHORT).show()
                },
                "Clear Container Cache" to {
                    val freed = moe.shizuku.manager.cloner.container.XtraContainerManager.clearContainerAppCache(this, pkg)
                    val mb = String.format(Locale.US, "%.1f MB", freed / (1024.0 * 1024.0))
                    Toast.makeText(this, "Cleared $mb cache for $label", Toast.LENGTH_SHORT).show()
                    renderStatusCard()
                },
                "Reset Container Data (Fresh Start)…" to {
                    MaterialAlertDialogBuilder(this)
                        .setTitle("Reset $label Data?")
                        .setMessage("Deletes $label's isolated logins, databases, and sandbox files inside XtraSpace Container.")
                        .setPositiveButton("Reset") { _, _ ->
                            moe.shizuku.manager.cloner.container.XtraContainerManager.clearContainerAppData(this, pkg)
                            renderOpenTabs()
                            renderStatusCard()
                            Toast.makeText(this, "Reset container data for $label", Toast.LENGTH_SHORT).show()
                        }
                        .setNegativeButton(android.R.string.cancel, null)
                        .show()
                },
                (if (appCrashOn) "Fake Crash Cover: ON (Tap to turn OFF)" else "Fake Crash Cover: OFF (Per-app)") to {
                    val next = !appCrashOn
                    AppSpaceEngine.setFakeCrashEnabledForApp(pkg, next)
                    Toast.makeText(
                        this,
                        if (next) "Fake Crash Cover ON for $label — long-press 'Close app' or triple-tap title to open"
                        else "Fake Crash Cover OFF for $label",
                        Toast.LENGTH_LONG
                    ).show()
                },
                "Assign to Quick Settings Tile…" to {
                    val tileChoices = arrayOf("Customize Xtra Slot 1", "Customize Xtra Slot 2", "Clear Tile Assignment")
                    MaterialAlertDialogBuilder(this)
                        .setTitle("Quick Tile for $label")
                        .setItems(tileChoices) { _, which ->
                            when (which) {
                                0 -> showQuickTileCustomizerDialog(1, pkg, label)
                                1 -> showQuickTileCustomizerDialog(2, pkg, label)
                                2 -> {
                                    AppSpaceEngine.clearTileAssignmentsForPackage(pkg)
                                    requestXtraTileRefresh(1)
                                    requestXtraTileRefresh(2)
                                    Toast.makeText(this, "Cleared Quick Tile assignment", Toast.LENGTH_SHORT).show()
                                }
                            }
                        }
                        .setNegativeButton(android.R.string.cancel, null)
                        .show()
                },
                "Pin Custom Shortcut to Home" to {
                    val baseDrawable = ShortcutIconStudio.loadOriginalOrUnmodifiedAppIcon(this, pkg)
                    val cfg = ShortcutIconStudio.loadConfigForPackage(pkg)
                    val bmp = ShortcutIconStudio.renderCustomIcon(this, baseDrawable, cfg, 192)
                    val pinned = AppSpaceEngine.pinClonedShortcutToHome(
                        context = this,
                        packageName = pkg,
                        label = label,
                        userId = 0,
                        customBitmap = bmp,
                        shortcutIdSuffix = "${System.currentTimeMillis() % 10000}"
                    )
                    Toast.makeText(
                        this,
                        if (pinned) "Pinned '$label' to Home" else "Launcher did not support pinning",
                        Toast.LENGTH_SHORT
                    ).show()
                },
                "Customize Icon & Badge (Icon Studio)" to {
                    ShortcutIconStudio.showCustomizerDialog(this, pkg, label, 0) {
                        renderClonedGrid()
                        renderOpenTabs()
                    }
                },
                "Rename / Differentiate Label" to {
                    val input = EditText(this).apply {
                        setText(label)
                        hint = "Custom name inside XtraSpace"
                    }
                    MaterialAlertDialogBuilder(this)
                        .setTitle("Rename Container App")
                        .setView(input)
                        .setPositiveButton("Save") { _, _ ->
                            val next = input.text?.toString()?.trim().orEmpty()
                            AppSpaceEngine.setCustomLabel(pkg, next.ifEmpty { null })
                            renderClonedGrid()
                        }
                        .setNeutralButton("Reset") { _, _ ->
                            AppSpaceEngine.setCustomLabel(pkg, null)
                            renderClonedGrid()
                        }
                        .setNegativeButton(android.R.string.cancel, null)
                        .show()
                },
                (if (item.hasDisguise) "Edit Disguise Notification" else "Disguise as Persistent Notification") to {
                    SpaceDisguiseNotificationManager.showDisguiseDialog(this, pkg, label, 0) {
                        renderClonedGrid()
                    }
                },
                "Switch to Isolated Standalone (.xtra)" to {
                    runResignedCloneWizard(pkg, label, targetUserId = 0)
                },
                "Remove $label from Container" to {
                    MaterialAlertDialogBuilder(this)
                        .setTitle("Remove $label?")
                        .setMessage("Deletes $label's isolated container data and frees all storage immediately.")
                        .setPositiveButton("Remove") { _, _ ->
                            SpaceDisguiseNotificationManager.removeDisguise(applicationContext, pkg)
                            moe.shizuku.manager.cloner.container.XtraContainerManager.removeContainerApp(this, pkg)
                            renderStatusCard()
                            renderClonedGrid()
                            renderOpenTabs()
                            Toast.makeText(this, "Removed $label from XtraSpace Container", Toast.LENGTH_SHORT).show()
                        }
                        .setNegativeButton(android.R.string.cancel, null)
                        .show()
                }
            )
            MaterialAlertDialogBuilder(this)
                .setTitle("$label · Container Slot $slotNum")
                .setItems(actions.map { it.first }.toTypedArray()) { _, which -> actions[which].second() }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
            return
        }

        val targetUserId = if (item.isStandalone) {
            AppSpaceEngine.getStandaloneCloneUserId(item.packageName)
        } else {
            activeSpaceUser?.id ?: return
        }
        val pkg = item.packageName
        val label = item.displayLabel
        val launches = AppSpaceEngine.getLaunchCount(pkg)
        val lastLaunchMs = AppSpaceEngine.getLastLaunchMillis(pkg)
        val statsSuffix = if (launches > 0 && lastLaunchMs > 0L) {
            val t = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(lastLaunchMs))
            " · ${launches}x (last $t)"
        } else ""

        val statusFlags = buildList {
            add(if (item.isStandalone) "Re-signed · User $targetUserId" else "Intact · User $targetUserId")
            if (item.hasDisguise) add("Disguised")
        }.joinToString(" · ") + statsSuffix

        val actions = mutableListOf<Pair<String, () -> Unit>>()
        actions.add("Open $label (New Recents Card)" to {
            launchClonedAndToast(pkg, targetUserId, item.isStandalone, freeformWindow = false)
        })
        actions.add("Open in Floating Window" to {
            launchClonedAndToast(pkg, targetUserId, item.isStandalone, freeformWindow = true)
        })
        actions.add("App Info, Permissions & State…" to {
            showCloneAppInfoDialog(item, targetUserId)
        })
        val appCrashOn = AppSpaceEngine.isFakeCrashEnabledForApp(pkg)
        actions.add((if (appCrashOn) "Fake Crash Cover: ON (Tap to turn OFF)" else "Fake Crash Cover: OFF (Per-app)") to {
            val next = !appCrashOn
            AppSpaceEngine.setFakeCrashEnabledForApp(pkg, next)
            val msg = if (next) {
                "Fake Crash Cover ON for $label — long-press 'Close app' or triple-tap title to open"
            } else {
                "Fake Crash Cover OFF for $label"
            }
            Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
        })
        actions.add("Preview Fake Crash for $label" to {
            showFakeCrashCoverDialog(label, pkg, targetUserId, item.isStandalone, isPreview = true) {}
        })
        val notifPolicy = AppSpaceEngine.getCloneNotifPolicy(pkg)
        actions.add("Notifications: ${notifPolicy.label}" to {
            val choices = arrayOf(
                "Private Mask (\"$label has a notification.\" + Open / Silence)",
                "Silence All Notifications",
                "Custom Notification (Open Composer)",
                "Normal (Unmasked)"
            )
            val pre = when (notifPolicy) {
                AppSpaceEngine.CloneNotifPolicy.PRIVATE_MASK -> 0
                AppSpaceEngine.CloneNotifPolicy.SILENT -> 1
                AppSpaceEngine.CloneNotifPolicy.CUSTOM -> 2
                AppSpaceEngine.CloneNotifPolicy.NORMAL -> 3
            }
            var picked = pre
            MaterialAlertDialogBuilder(this)
                .setTitle("Notifications: $label")
                .setSingleChoiceItems(choices, pre) { _, which -> picked = which }
                .setPositiveButton("Apply") { _, _ ->
                    when (picked) {
                        0 -> {
                            lifecycleScope.launch {
                                AppSpaceEngine.applyNotificationSilenceViaShell(pkg, targetUserId, item.isStandalone, silence = false)
                                AppSpaceEngine.setCloneNotifPolicy(pkg, AppSpaceEngine.CloneNotifPolicy.PRIVATE_MASK)
                                if (!XtraSpaceNotificationListener.isListenerEnabled(this@AppSpaceActivity)) {
                                    XtraSpaceNotificationListener.openNotificationAccessSettings(this@AppSpaceActivity)
                                }
                                Toast.makeText(this@AppSpaceActivity, "Private Mask ON for $label", Toast.LENGTH_SHORT).show()
                            }
                        }
                        1 -> {
                            lifecycleScope.launch {
                                val (_, msg) = AppSpaceEngine.applyNotificationSilenceViaShell(pkg, targetUserId, item.isStandalone, silence = true)
                                Toast.makeText(this@AppSpaceActivity, "$label: $msg", Toast.LENGTH_SHORT).show()
                            }
                        }
                        2 -> {
                            startActivity(
                                android.content.Intent(
                                    this@AppSpaceActivity,
                                    moe.shizuku.manager.notifications.NotificationControlActivity::class.java
                                ).apply {
                                    putExtra(moe.shizuku.manager.notifications.NotificationControlActivity.EXTRA_OPEN_XTRASPACE_TAB, true)
                                }
                            )
                        }
                        3 -> {
                            lifecycleScope.launch {
                                AppSpaceEngine.applyNotificationSilenceViaShell(pkg, targetUserId, item.isStandalone, silence = false)
                                Toast.makeText(this@AppSpaceActivity, "Normal notifications restored for $label", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        })

        val curPat = AppSpaceEngine.getCloneAlertPattern(pkg)
        actions.add("Sound & Vibration: ${curPat.label}" to {
            val pats = AppSpaceEngine.CloneAlertPattern.entries
            val labels = pats.map { it.label }.toTypedArray()
            val pre = pats.indexOf(curPat).coerceAtLeast(0)
            var picked = pre
            MaterialAlertDialogBuilder(this)
                .setTitle("Alert Pattern: $label")
                .setSingleChoiceItems(labels, pre) { _, which ->
                    picked = which
                    XtraSpaceNotificationListener.playCustomVibrationPattern(this, pats[which])
                }
                .setPositiveButton("Save") { _, _ ->
                    AppSpaceEngine.setCloneAlertPattern(pkg, pats[picked])
                    Toast.makeText(this, "$label alerts: ${pats[picked].label}", Toast.LENGTH_SHORT).show()
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        })

        actions.add("Assign to Quick Settings Tile" to {
            val s1 = AppSpaceEngine.getTileAssignedPackage(1)
            val s2 = AppSpaceEngine.getTileAssignedPackage(2)
            val s1Label = AppSpaceEngine.getTileCustomLabel(1) ?: s1
            val s2Label = AppSpaceEngine.getTileCustomLabel(2) ?: s2
            val choices = arrayOf(
                "Xtra Slot 1" + (if (!s1Label.isNullOrBlank()) " (currently $s1Label)" else ""),
                "Xtra Slot 2" + (if (!s2Label.isNullOrBlank()) " (currently $s2Label)" else ""),
                "Clear from Quick Tiles"
            )
            MaterialAlertDialogBuilder(this)
                .setTitle("Quick Tile for $label")
                .setItems(choices) { _, which ->
                    when (which) {
                        0 -> showQuickTileCustomizerDialog(1, pkg, label)
                        1 -> showQuickTileCustomizerDialog(2, pkg, label)
                        2 -> {
                            AppSpaceEngine.clearTileAssignmentsForPackage(pkg)
                            requestXtraTileRefresh(1)
                            requestXtraTileRefresh(2)
                            Toast.makeText(this, "Cleared Quick Tile assignment", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        })
        // Removed legacy Move Solely to Private Space (User 10) option; standalone clones live cleanly on User 0.
        actions.add("Pin Custom Shortcut to Home" to {
            val baseDrawable = ShortcutIconStudio.loadOriginalOrUnmodifiedAppIcon(this, pkg)
            val cfg = ShortcutIconStudio.loadConfigForPackage(pkg)
            val bmp = ShortcutIconStudio.renderCustomIcon(this, baseDrawable, cfg, 192)
            val pinned = AppSpaceEngine.pinClonedShortcutToHome(
                context = this,
                packageName = pkg,
                label = label,
                userId = targetUserId,
                customBitmap = bmp,
                shortcutIdSuffix = "${System.currentTimeMillis() % 10000}"
            )
            Toast.makeText(
                this,
                if (pinned) "Pinned '$label' to Home" else "Launcher did not support pinning",
                Toast.LENGTH_SHORT
            ).show()
        })
        if (item.isStandalone) {
            actions.add("Rebuild APK" to {
                runResignedCloneWizard(pkg, label, targetUserId = targetUserId)
            })
        }
        actions.add("Edit Icon and Badges (Icon Studio)" to {
            val applyCallback: ((ShortcutIconStudio.Config, String, Bitmap, Bitmap) -> Unit)? = if (item.isStandalone) {
                { _, customLabel, finalBmp, adaptiveFg ->
                    val existingClonePkg = AppSpaceEngine.getClonePackageForStandalone(pkg) ?: pkg
                    executeResignedBuildAndInstall(
                        packageName = pkg,
                        customLabel = customLabel.ifBlank { label },
                        customIcon = finalBmp,
                        adaptiveFgBitmap = adaptiveFg,
                        targetUserId = targetUserId,
                        customPackageName = existingClonePkg
                    )
                }
            } else null
            ShortcutIconStudio.showCustomizerDialog(
                activity = this,
                packageName = pkg,
                defaultLabel = label,
                userId = targetUserId,
                onApplyToApk = applyCallback
            ) {
                renderClonedGrid()
                renderOpenTabs()
            }
        })
        actions.add("Rename / Differentiate Label" to {
            val input = EditText(this).apply {
                setText(label)
                hint = "Custom name for this clone"
            }
            MaterialAlertDialogBuilder(this)
                .setTitle("Rename Cloned App")
                .setView(input)
                .setPositiveButton("Save") { _, _ ->
                    val next = input.text?.toString()?.trim().orEmpty()
                    AppSpaceEngine.setCustomLabel(pkg, next.ifEmpty { null })
                    renderClonedGrid()
                }
                .setNeutralButton("Reset") { _, _ ->
                    AppSpaceEngine.setCustomLabel(pkg, null)
                    renderClonedGrid()
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        })
        actions.add((if (item.hasDisguise) "Edit Disguise Notification" else "Disguise as Persistent Notification") to {
            SpaceDisguiseNotificationManager.showDisguiseDialog(this, pkg, label, targetUserId) {
                renderClonedGrid()
            }
        })
        actions.add("Remove from Xtra Space" to {
            lifecycleScope.launch {
                SpaceDisguiseNotificationManager.removeDisguise(applicationContext, pkg)
                val (_, msg) = AppSpaceEngine.removeClonedApp(pkg, targetUserId, isStandalone = item.isStandalone)
                Toast.makeText(this@AppSpaceActivity, msg, Toast.LENGTH_SHORT).show()
                renderClonedGrid()
            }
        })

        MaterialAlertDialogBuilder(this)
            .setTitle("$label ($statusFlags)")
            .setItems(actions.map { it.first }.toTypedArray()) { _, which ->
                actions[which].second()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun requestXtraTileRefresh(slot: Int) {
        runCatching {
            val cls = if (slot == 1) {
                moe.shizuku.manager.tiles.XtraSpaceSlot1TileService::class.java
            } else {
                moe.shizuku.manager.tiles.XtraSpaceSlot2TileService::class.java
            }
            android.service.quicksettings.TileService.requestListeningState(
                this,
                android.content.ComponentName(this, cls)
            )
        }
    }

    /**
     * Scrollable Material 3 Quick Settings Tile customizer: lets users pick a custom Tile Name
     * and any icon from [ShortcutIconStudio.BadgeType] with live monochrome tile preview.
     */
    private fun showQuickTileCustomizerDialog(slot: Int, pkg: String, defaultLabel: String) {
        val primary = MaterialColors.getColor(this, androidx.appcompat.R.attr.colorPrimary, Color.parseColor("#6B7AE8"))
        val onPrimary = MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnPrimary, Color.WHITE)
        val onSurface = MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurface, Color.WHITE)
        val onSurfaceVar = MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurfaceVariant, Color.LTGRAY)
        val surfaceHigh = MaterialColors.getColor(this, com.google.android.material.R.attr.colorSurfaceContainerHigh, Color.DKGRAY)

        val samePkg = AppSpaceEngine.getTileAssignedPackage(slot) == pkg
        val initialLabel = (if (samePkg) AppSpaceEngine.getTileCustomLabel(slot) else null) ?: defaultLabel
        val initialBadge = (if (samePkg) AppSpaceEngine.getTileCustomBadgeId(slot) else null)
            ?.let { id -> ShortcutIconStudio.BadgeType.entries.firstOrNull { it.name == id } }
            ?: runCatching { ShortcutIconStudio.loadConfigForPackage(pkg).badgeType }.getOrNull()
            ?: ShortcutIconStudio.BadgeType.SPARKLE

        var selectedBadge = initialBadge

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(10))
        }

        // Live Quick Settings tile pill preview
        val previewCard = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(12))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(14) }
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(primary)
                cornerRadius = dp(24).toFloat()
            }
        }
        val previewIcon = ImageView(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(28), dp(28)).apply { marginEnd = dp(12) }
            scaleType = ImageView.ScaleType.FIT_CENTER
            setImageBitmap(ShortcutIconStudio.renderTileIconBitmap(this@AppSpaceActivity, selectedBadge, 96, onPrimary))
        }
        val previewTextCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val previewTitle = TextView(this).apply {
            text = initialLabel
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setTextColor(onPrimary)
        }
        val previewSub = TextView(this).apply {
            text = "Xtra Slot $slot · Tap to launch"
            textSize = 11f
            setTextColor(ColorUtils.setAlphaComponent(onPrimary, 200))
        }
        previewTextCol.addView(previewTitle)
        previewTextCol.addView(previewSub)
        previewCard.addView(previewIcon)
        previewCard.addView(previewTextCol)
        root.addView(previewCard)

        // Editable tile name
        root.addView(TextView(this).apply {
            text = "Tile Name"
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(onSurfaceVar)
            setPadding(0, 0, 0, dp(4))
        })
        val nameInput = EditText(this).apply {
            setText(initialLabel)
            hint = "Custom Quick Tile name"
            setSingleLine(true)
            setSelection(text.length)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    previewTitle.text = s?.toString()?.trim().takeUnless { it.isNullOrBlank() } ?: defaultLabel
                }
                override fun afterTextChanged(s: Editable?) = Unit
            })
        }
        root.addView(nameInput)

        // Icon picker (exact same set as BadgeType)
        root.addView(TextView(this).apply {
            text = "Tile Icon"
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(onSurfaceVar)
            setPadding(0, dp(14), 0, dp(8))
        })

        val grid = android.widget.GridLayout(this).apply {
            columnCount = 4
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        val cellMap = mutableMapOf<ShortcutIconStudio.BadgeType, LinearLayout>()
        val iconMap = mutableMapOf<ShortcutIconStudio.BadgeType, ImageView>()
        val labelMap = mutableMapOf<ShortcutIconStudio.BadgeType, TextView>()

        fun refreshTileCells() {
            cellMap.forEach { (badge, cell) ->
                val active = badge == selectedBadge
                cell.background = android.graphics.drawable.GradientDrawable().apply {
                    cornerRadius = dp(14).toFloat()
                    setColor(if (active) ColorUtils.setAlphaComponent(primary, 38) else surfaceHigh)
                    setStroke(dp(if (active) 2 else 1), if (active) primary else ColorUtils.setAlphaComponent(onSurfaceVar, 40))
                }
                val tint = if (active) primary else onSurface
                iconMap[badge]?.setImageBitmap(
                    ShortcutIconStudio.renderTileIconBitmap(this@AppSpaceActivity, badge, 96, tint)
                )
                labelMap[badge]?.setTextColor(if (active) primary else onSurfaceVar)
            }
            previewIcon.setImageBitmap(
                ShortcutIconStudio.renderTileIconBitmap(this@AppSpaceActivity, selectedBadge, 96, onPrimary)
            )
        }

        ShortcutIconStudio.BadgeType.entries.forEach { badge ->
            val cell = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(dp(4), dp(8), dp(4), dp(6))
                layoutParams = android.widget.GridLayout.LayoutParams().apply {
                    width = 0
                    columnSpec = android.widget.GridLayout.spec(android.widget.GridLayout.UNDEFINED, 1f)
                    setMargins(dp(3), dp(3), dp(3), dp(3))
                }
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    it.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    selectedBadge = badge
                    refreshTileCells()
                }
            }
            val iv = ImageView(this).apply {
                layoutParams = LinearLayout.LayoutParams(dp(26), dp(26))
                scaleType = ImageView.ScaleType.FIT_CENTER
            }
            val tv = TextView(this).apply {
                text = badge.label
                textSize = 9.5f
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                gravity = Gravity.CENTER
                setPadding(0, dp(3), 0, 0)
            }
            cell.addView(iv)
            cell.addView(tv)
            cellMap[badge] = cell
            iconMap[badge] = iv
            labelMap[badge] = tv
            grid.addView(cell)
        }
        refreshTileCells()
        root.addView(grid)

        val dlg = MaterialAlertDialogBuilder(this)
            .setTitle("Customize Xtra Slot $slot")
            .setView(android.widget.ScrollView(this).apply { addView(root) })
            .setPositiveButton("Save Tile") { _, _ ->
                val finalLabel = nameInput.text?.toString()?.trim().takeUnless { it.isNullOrBlank() } ?: defaultLabel
                AppSpaceEngine.setTileAssignedPackage(slot, pkg)
                AppSpaceEngine.setTileCustomLabel(slot, finalLabel)
                AppSpaceEngine.setTileCustomBadgeId(slot, selectedBadge.name)
                requestXtraTileRefresh(slot)
                Toast.makeText(
                    this,
                    "Saved '$finalLabel' (${selectedBadge.label}) to Xtra Slot $slot",
                    Toast.LENGTH_SHORT
                ).show()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        dlg.setOnShowListener {
            moe.shizuku.manager.app.AppFontHelper.applyToView(this, dlg.window?.decorView)
        }
        dlg.show()
    }

    /**
     * Full cross-user App Info, Runtime Permissions & Lifecycle Manager for a cloned app.
     * Supports System App Info (with --user <uid>), Grant/Revoke Permissions, Force Stop,
     * Clear Data, System Notification Settings, and Uninstall.
     */
    private fun showCloneAppInfoDialog(item: ClonedGridItem, targetUserId: Int) {
        val pkg = item.packageName
        val label = item.displayLabel
        val loadingMsg = TextView(this).apply {
            text = "Inspecting $label (User $targetUserId)…"
            setPadding(dp(24), dp(18), dp(24), dp(18))
        }
        val loadingDlg = MaterialAlertDialogBuilder(this)
            .setTitle("App Info: $label")
            .setView(loadingMsg)
            .setNegativeButton(android.R.string.cancel, null)
            .show()

        lifecycleScope.launch {
            val state = AppSpaceEngine.inspectAppLiveState(pkg, targetUserId, item.isStandalone)
            if (isFinishing || isDestroyed) return@launch
            loadingDlg.dismiss()

            if (!state.installed) {
                SpaceDisguiseNotificationManager.removeDisguise(applicationContext, pkg)
                AppSpaceEngine.reconcileClonedPackages(applicationContext, activeSpaceUser?.id)
                Toast.makeText(this@AppSpaceActivity, "$label was uninstalled — removed from XtraSpace", Toast.LENGTH_SHORT).show()
                renderOpenTabs()
                renderClonedGrid()
                return@launch
            }

            val stateBadges = buildList {
                add("Installed")
                if (state.running) add("Running") else if (state.stopped) add("Stopped")
                if (state.disabled) add("Disabled")
                if (state.suspended) add("Suspended")
            }.joinToString(" · ")

            val header = buildString {
                appendLine("Package : ${state.targetPackage}")
                appendLine("Profile : User ${state.userId} (appId ${state.appUid})")
                appendLine("Version : ${state.versionName}")
                append("State   : $stateBadges")
            }

            val items = mutableListOf<Pair<String, () -> Unit>>()
            items.add("Open System App Info (User ${state.userId})" to {
                lifecycleScope.launch {
                    val (_, msg) = AppSpaceEngine.openSystemAppInfo(applicationContext, pkg, targetUserId, item.isStandalone)
                    Toast.makeText(this@AppSpaceActivity, msg, Toast.LENGTH_SHORT).show()
                }
            })
            items.add("Manage Permissions (Grant / Revoke)…" to {
                showClonePermissionsDialog(item, targetUserId)
            })
            items.add("System Notification Settings (User ${state.userId})" to {
                lifecycleScope.launch {
                    val (_, msg) = AppSpaceEngine.openSystemAppNotifications(applicationContext, pkg, targetUserId, item.isStandalone)
                    Toast.makeText(this@AppSpaceActivity, msg, Toast.LENGTH_SHORT).show()
                }
            })
            items.add("Force Stop" to {
                lifecycleScope.launch {
                    val (_, msg) = AppSpaceEngine.forceStopClonedApp(applicationContext, pkg, targetUserId, item.isStandalone)
                    Toast.makeText(this@AppSpaceActivity, msg, Toast.LENGTH_SHORT).show()
                    renderOpenTabs()
                    renderClonedGrid()
                }
            })
            items.add("Clear App Data (Reset $label)…" to {
                MaterialAlertDialogBuilder(this@AppSpaceActivity)
                    .setTitle("Clear Data for $label?")
                    .setMessage("Deletes all logins, cache, and local data for ${state.targetPackage} in User ${state.userId}.")
                    .setPositiveButton("Clear Data") { _, _ ->
                        lifecycleScope.launch {
                            val (_, msg) = AppSpaceEngine.clearClonedAppData(applicationContext, pkg, targetUserId, item.isStandalone)
                            Toast.makeText(this@AppSpaceActivity, msg, Toast.LENGTH_LONG).show()
                            renderOpenTabs()
                            renderClonedGrid()
                        }
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            })
            items.add("Uninstall from User ${state.userId}…" to {
                MaterialAlertDialogBuilder(this@AppSpaceActivity)
                    .setTitle("Uninstall $label?")
                    .setMessage("Removes ${state.targetPackage} from User ${state.userId} and removes it from XtraSpace.")
                    .setPositiveButton("Uninstall") { _, _ ->
                        lifecycleScope.launch {
                            SpaceDisguiseNotificationManager.removeDisguise(applicationContext, pkg)
                            val (_, msg) = AppSpaceEngine.removeClonedApp(pkg, targetUserId, isStandalone = item.isStandalone)
                            AppSpaceEngine.notifyOpenSessionsChanged(applicationContext)
                            Toast.makeText(this@AppSpaceActivity, msg, Toast.LENGTH_LONG).show()
                            renderOpenTabs()
                            renderClonedGrid()
                        }
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            })

            val container = LinearLayout(this@AppSpaceActivity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(20), dp(12), dp(20), dp(8))
            }
            val iconRow = LinearLayout(this@AppSpaceActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, 0, 0, dp(10))
            }
            val primaryColor = MaterialColors.getColor(this@AppSpaceActivity, androidx.appcompat.R.attr.colorPrimary, Color.parseColor("#6B7AE8"))
            val crispBmp = ShortcutIconStudio.loadCrispCloneDisplayBitmap(
                context = this@AppSpaceActivity,
                packageName = pkg,
                sizePx = 256,
                fallbackEyeColor = primaryColor
            )
            iconRow.addView(ImageView(this@AppSpaceActivity).apply {
                layoutParams = LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginEnd = dp(12) }
                if (crispBmp != null) setImageBitmap(crispBmp) else setImageResource(R.drawable.ic_app_space_24)
                scaleType = ImageView.ScaleType.FIT_CENTER
            })
            val titleCol = LinearLayout(this@AppSpaceActivity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            titleCol.addView(TextView(this@AppSpaceActivity).apply {
                text = label
                textSize = 16f
                setTypeface(typeface, Typeface.BOLD)
            })
            titleCol.addView(TextView(this@AppSpaceActivity).apply {
                text = state.targetPackage
                textSize = 11.5f
                typeface = Typeface.MONOSPACE
                alpha = 0.72f
            })
            iconRow.addView(titleCol)
            container.addView(iconRow)

            container.addView(TextView(this@AppSpaceActivity).apply {
                text = header
                textSize = 11.5f
                typeface = Typeface.MONOSPACE
                setTextIsSelectable(true)
                setPadding(dp(12), dp(10), dp(12), dp(10))
                setBackgroundResource(R.drawable.bg_terminal_tab)
            })
            val dlg = MaterialAlertDialogBuilder(this@AppSpaceActivity)
                .setTitle("App Info: $label")
                .setView(container)
                .setNegativeButton("Close", null)
                .create()
            items.forEach { (title, action) ->
                val row = com.google.android.material.button.MaterialButton(
                    this@AppSpaceActivity,
                    null,
                    com.google.android.material.R.attr.materialButtonOutlinedStyle
                ).apply {
                    text = title
                    isAllCaps = false
                    gravity = Gravity.START or Gravity.CENTER_VERTICAL
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = dp(8) }
                    setOnClickListener {
                        dlg.dismiss()
                        action()
                    }
                }
                container.addView(row)
            }
            dlg.setView(android.widget.ScrollView(this@AppSpaceActivity).apply { addView(container) })
            dlg.show()
        }
    }

    private fun showClonePermissionsDialog(item: ClonedGridItem, targetUserId: Int) {
        val pkg = item.packageName
        val label = item.displayLabel
        val loading = MaterialAlertDialogBuilder(this)
            .setTitle("Permissions: $label")
            .setMessage("Reading runtime permissions for User $targetUserId…")
            .setNegativeButton(android.R.string.cancel, null)
            .show()

        lifecycleScope.launch {
            val perms = AppSpaceEngine.listRuntimePermissions(pkg, targetUserId, item.isStandalone)
            if (isFinishing || isDestroyed) return@launch
            loading.dismiss()

            if (perms.isEmpty()) {
                MaterialAlertDialogBuilder(this@AppSpaceActivity)
                    .setTitle("Permissions: $label")
                    .setMessage("No runtime permissions reported yet. You can also open System App Info for User $targetUserId.")
                    .setPositiveButton("Open System App Info") { _, _ ->
                        lifecycleScope.launch {
                            val (_, msg) = AppSpaceEngine.openSystemAppInfo(applicationContext, pkg, targetUserId, item.isStandalone)
                            Toast.makeText(this@AppSpaceActivity, msg, Toast.LENGTH_SHORT).show()
                        }
                    }
                    .setNegativeButton("Close", null)
                    .show()
                return@launch
            }

            val names = perms.map { it.label }.toTypedArray()
            val checked = perms.map { it.granted }.toBooleanArray()
            MaterialAlertDialogBuilder(this@AppSpaceActivity)
                .setTitle("Permissions: $label (User $targetUserId)")
                .setMultiChoiceItems(names, checked) { _, which, isChecked ->
                    val perm = perms[which]
                    lifecycleScope.launch {
                        val (ok, msg) = AppSpaceEngine.setRuntimePermission(pkg, targetUserId, item.isStandalone, perm.name, isChecked)
                        Toast.makeText(this@AppSpaceActivity, msg, Toast.LENGTH_SHORT).show()
                        if (!ok) checked[which] = !isChecked
                    }
                }
                .setPositiveButton("Done", null)
                .setNeutralButton("System App Info") { _, _ ->
                    lifecycleScope.launch {
                        AppSpaceEngine.openSystemAppInfo(applicationContext, pkg, targetUserId, item.isStandalone)
                    }
                }
                .show()
        }
    }

    private inner class ClonedGridAdapter : RecyclerView.Adapter<ClonedGridAdapter.VH>() {

        inner class VH(
            val root: LinearLayout,
            val iconFrame: FrameLayout,
            val iconGlow: View,
            val icon: ImageView,
            val bellBadge: FrameLayout,
            val label: TextView,
            val badge: TextView
        ) : RecyclerView.ViewHolder(root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val primary = MaterialColors.getColor(parent.context, androidx.appcompat.R.attr.colorPrimary, Color.parseColor("#6B7AE8"))
            val container = LinearLayout(parent.context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                clipChildren = false
                clipToPadding = false
                layoutParams = RecyclerView.LayoutParams(dp(84), ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    setMargins(dp(4), dp(4), dp(4), dp(4))
                }
                setPadding(dp(4), dp(8), dp(4), dp(6))
                isClickable = true
                isFocusable = true
                background = null
            }

            // Soft theme-colored radial glow around the icon edges (replaces ugly yellow box selector!)
            val iconFrame = FrameLayout(parent.context).apply {
                layoutParams = LinearLayout.LayoutParams(dp(64), dp(64))
                clipChildren = false
                clipToPadding = false
            }
            val glowView = View(parent.context).apply {
                layoutParams = FrameLayout.LayoutParams(dp(68), dp(68), Gravity.CENTER)
                alpha = 0f
                scaleX = 0.85f
                scaleY = 0.85f
                background = android.graphics.drawable.GradientDrawable().apply {
                    gradientType = android.graphics.drawable.GradientDrawable.RADIAL_GRADIENT
                    gradientRadius = dp(34).toFloat()
                    colors = intArrayOf(
                        ColorUtils.setAlphaComponent(primary, 130),
                        ColorUtils.setAlphaComponent(primary, 52),
                        Color.TRANSPARENT
                    )
                }
            }
            val iconView = ImageView(parent.context).apply {
                layoutParams = FrameLayout.LayoutParams(dp(54), dp(54), Gravity.CENTER)
                scaleType = ImageView.ScaleType.FIT_CENTER
            }
            val bellBadge = XtraSpaceNotificationListener.createRedBellBadgeView(parent.context, sizeDp = 18).apply {
                visibility = View.GONE
            }
            iconFrame.addView(glowView)
            iconFrame.addView(iconView)
            iconFrame.addView(bellBadge)

            val labelView = TextView(parent.context).apply {
                textSize = 11.5f
                gravity = Gravity.CENTER
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setTextColor(MaterialColors.getColor(this, android.R.attr.textColorPrimary))
                setPadding(0, dp(2), 0, 0)
            }
            val badgeView = TextView(parent.context).apply {
                textSize = 9.5f
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                setTextColor(primary)
            }
            container.addView(iconFrame)
            container.addView(labelView)
            container.addView(badgeView)
            return VH(container, iconFrame, glowView, iconView, bellBadge, labelView, badgeView)
        }

        override fun getItemCount(): Int = gridItems.size

        @SuppressLint("ClickableViewAccessibility")
        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = gridItems[position]
            val primaryColor = MaterialColors.getColor(this@AppSpaceActivity, androidx.appcompat.R.attr.colorPrimary, Color.parseColor("#6B7AE8"))
            val gridBmp = ShortcutIconStudio.loadCrispCloneDisplayBitmap(
                context = this@AppSpaceActivity,
                packageName = item.packageName,
                sizePx = 256,
                fallbackEyeColor = primaryColor
            )
            holder.icon.scaleType = ImageView.ScaleType.FIT_CENTER
            if (gridBmp != null) {
                holder.icon.setImageBitmap(gridBmp)
            } else {
                holder.icon.setImageResource(R.drawable.ic_app_space_24)
            }
            holder.icon.alpha = 1f
            holder.bellBadge.visibility = if (AppSpaceEngine.hasPendingNotification(item.packageName)) View.VISIBLE else View.GONE
            holder.label.text = item.displayLabel
            holder.badge.text = when {
                item.hasDisguise -> "DISGUISED"
                item.isStandalone -> "CUSTOM"
                else -> ""
            }
            holder.badge.visibility = if (holder.badge.text.isEmpty()) View.GONE else View.VISIBLE

            holder.iconGlow.alpha = 0f
            holder.iconGlow.scaleX = 0.85f
            holder.iconGlow.scaleY = 0.85f

            holder.root.setOnTouchListener { _, ev ->
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        holder.iconGlow.animate()
                            .alpha(1f)
                            .scaleX(1.04f)
                            .scaleY(1.04f)
                            .setDuration(140L)
                            .start()
                        holder.icon.animate()
                            .scaleX(0.95f)
                            .scaleY(0.95f)
                            .setDuration(140L)
                            .start()
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        holder.iconGlow.animate()
                            .alpha(0f)
                            .scaleX(0.85f)
                            .scaleY(0.85f)
                            .setDuration(220L)
                            .start()
                        holder.icon.animate()
                            .scaleX(1f)
                            .scaleY(1f)
                            .setDuration(180L)
                            .start()
                    }
                }
                false
            }

            holder.root.setOnClickListener {
                if (item.isContainer) {
                    launchClonedAndToast(item.packageName, 0, isStandalone = false)
                    return@setOnClickListener
                }
                val uid = AppSpaceEngine.getStandaloneCloneUserId(item.packageName)
                launchClonedAndToast(item.packageName, uid, item.isStandalone)
            }
            holder.root.setOnLongClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                showAppOptionsDialog(item)
                true
            }
        }
    }
}
