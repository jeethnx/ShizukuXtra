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
    private lateinit var workWarningCard: MaterialCardView
    private lateinit var workWarningTitle: TextView
    private lateinit var workWarningDesc: TextView
    private lateinit var removeWorkBtn: MaterialButton
    private lateinit var statusTitle: TextView
    private lateinit var statusSubtitle: TextView
    private lateinit var showInDrawerSwitch: MaterialSwitch
    private lateinit var statusActions: LinearLayout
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
        val isHidden: Boolean,
        val isDiscreet: Boolean,
        val hasDisguise: Boolean,
        val isStandalone: Boolean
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

    private var pendingApkInstallTargetUserId: Int = 0

    private val externalApkPicker =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri == null) return@registerForActivityResult
            val targetUid = pendingApkInstallTargetUserId
            val targetLabel = if (targetUid > 0) "Private Space" else "Device"
            val dlg = showProgressDialog("Installing APK to $targetLabel", "Reading APK file…")
            lifecycleScope.launch {
                val (ok, msg) = AppSpaceEngine.installExternalApkUri(
                    context = applicationContext,
                    apkUri = uri,
                    targetUserId = targetUid
                ) { prog ->
                    withContext(Dispatchers.Main) { dlg.update(prog) }
                }
                dlg.dismissSafe()
                if (isFinishing || isDestroyed) return@launch
                Toast.makeText(this@AppSpaceActivity, msg, Toast.LENGTH_LONG).show()
                if (ok) refreshState(showIndicator = true)
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (!ShizukuShell.isAvailable()) {
            Toast.makeText(this, R.string.tool_requires_shizuku, Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        val shortcutPkg = intent.getStringExtra(AppSpaceEngine.EXTRA_LAUNCH_PKG)
        val shortcutUid = intent.getIntExtra(AppSpaceEngine.EXTRA_LAUNCH_USER_ID, -1)
        val launchPkg = shortcutPkg?.takeIf { it.isNotBlank() && shortcutUid >= 0 }

        if (AppSpaceEngine.isSpaceLockEnabled()) {
            authenticateBeforeProceeding(
                title = if (launchPkg != null) "Unlock App" else "Unlock Xtra Space"
            ) {
                if (launchPkg != null) {
                    launchFromShortcut(launchPkg, shortcutUid)
                } else {
                    initSpaceUi()
                }
            }
        } else if (launchPkg != null) {
            launchFromShortcut(launchPkg, shortcutUid)
        } else {
            initSpaceUi()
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
        lifecycleScope.launch {
            val (ok, msg) = AppSpaceEngine.launchClonedApp(
                context = applicationContext,
                packageName = pkg,
                userId = uid,
                autoUnhide = true,
                isStandalone = isStandalone
            )
            if (!ok) {
                Toast.makeText(this@AppSpaceActivity, msg, Toast.LENGTH_LONG).show()
            }
            finish()
        }
    }

    private fun authenticateBeforeProceeding(title: String, onUnlocked: () -> Unit) {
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
        supportActionBar?.subtitle = "APK cloner, color themes & icon studio"

        scrollView = findViewById(R.id.space_scroll_view)
        pullBadge = findViewById(R.id.space_pull_badge)
        refreshIndicator = findViewById(R.id.space_refresh_indicator)
        bottomSearchDock = findViewById(R.id.space_bottom_search_dock)
        searchResultsCard = findViewById(R.id.space_search_results_card)
        workWarningCard = findViewById(R.id.space_work_warning_card)
        workWarningTitle = findViewById(R.id.space_work_warning_title)
        workWarningDesc = findViewById(R.id.space_work_warning_desc)
        removeWorkBtn = findViewById(R.id.btn_space_remove_work)
        statusTitle = findViewById(R.id.space_status_title)
        statusSubtitle = findViewById(R.id.space_status_subtitle)
        showInDrawerSwitch = findViewById(R.id.space_show_in_drawer_switch)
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

        val rootContainer = findViewById<View>(R.id.space_root_container)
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

        showInDrawerSwitch.isChecked = AppSpaceEngine.isShowInDrawerEnabled()
        showInDrawerSwitch.setOnCheckedChangeListener { _, checked ->
            showInDrawerSwitch.isEnabled = false
            lifecycleScope.launch {
                val (_, msg) = AppSpaceEngine.applyDrawerVisibilityToAll(checked, activeSpaceUser?.id)
                showInDrawerSwitch.isEnabled = true
                Toast.makeText(this@AppSpaceActivity, msg, Toast.LENGTH_SHORT).show()
                renderClonedGrid()
            }
        }

        primaryBtn.setOnClickListener {
            val existing = activeSpaceUser
            if (existing == null) {
                showCreateSandboxPicker()
            } else {
                primaryBtn.isEnabled = false
                lifecycleScope.launch {
                    val (ok, msg) = AppSpaceEngine.setSpaceSleep(existing.id, sleep = false)
                    primaryBtn.isEnabled = true
                    Toast.makeText(this@AppSpaceActivity, msg, Toast.LENGTH_SHORT).show()
                    if (ok) refreshState(showIndicator = true)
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
     * Unified cloning flow:
     * Runs the MT-style re-signed clone wizard (UI Color Scheme -> Icon Studio -> bake icon/colors/label
     * into the APK so customizations reflect in the app drawer -> install into Private Space if active,
     * otherwise directly onto the device!).
     * Users can also choose intact signature (Private Space only) if an app blocks re-signing.
     */
    private fun startCloneWorkflow(packageName: String, appLabel: String) {
        val options = arrayOf(
            "Customize & Clone (Colors, Icon & Name in App Drawer)",
            "Keep Original Signature (Private Space Only · Unmodified APK)"
        )
        var selectedIdx = 0

        MaterialAlertDialogBuilder(this)
            .setTitle("Clone $appLabel")
            .setSingleChoiceItems(options, 0) { _, which ->
                selectedIdx = which
            }
            .setPositiveButton("Continue") { _, _ ->
                if (selectedIdx == 0) {
                    runResignedCloneWizard(packageName, appLabel)
                } else {
                    runIntactSandboxClone(packageName, appLabel)
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /**
     * Full MT Manager–style Re-signed APK Clone flow:
     * 1. Live Progress Dialog (extract & scan resources.arsc colors)
     * 2. UI Color Scheme Customizer (presets + color picker + live preview)
     * 3. Icon Studio (shape, colors, rim, badge, custom name)
     * 4. Live Build, Sign & Install Progress Dialog
     * 5. Clone Ready dialog (Launch Now / Pin to Home)
     */
    private fun runResignedCloneWizard(packageName: String, appLabel: String) {
        val inspectDlg = showProgressDialog("Preparing $appLabel", "Inspecting APK package…")
        lifecycleScope.launch {
            val inspect = AppSpaceEngine.inspectApkForCloning(applicationContext, packageName) { prog ->
                withContext(Dispatchers.Main) { inspectDlg.update(prog) }
            }
            inspectDlg.dismissSafe()
            if (isFinishing || isDestroyed) return@launch

            if (!inspect.ok) {
                Toast.makeText(this@AppSpaceActivity, inspect.error ?: "Failed to inspect APK", Toast.LENGTH_LONG).show()
                return@launch
            }

            val existingScheme = AppCloneThemeStudio.loadSchemeForPackage(packageName)
            val suggestedLabel = AppSpaceEngine.getCustomLabel(packageName) ?: "$appLabel +"

            fun openIconStudioStep(chosenScheme: AppCloneThemeStudio.AppColorScheme?) {
                ShortcutIconStudio.showCloneIconStudioDialog(
                    activity = this@AppSpaceActivity,
                    packageName = packageName,
                    defaultLabel = suggestedLabel,
                    positiveLabel = "Clone & Install"
                ) { _, customLabel, iconBmp ->
                    executeResignedBuildAndInstall(
                        packageName = packageName,
                        customLabel = customLabel,
                        colorScheme = chosenScheme,
                        customIcon = iconBmp
                    )
                }
            }

            AppCloneThemeStudio.showColorSchemeDialog(
                activity = this@AppSpaceActivity,
                appLabel = appLabel,
                detectedColorTokens = inspect.colorTokenCount,
                initialScheme = existingScheme,
                positiveLabel = "Next: Icon Studio",
                onProceed = { scheme -> openIconStudioStep(scheme) },
                onSkip = { openIconStudioStep(null) }
            )
        }
    }

    private fun executeResignedBuildAndInstall(
        packageName: String,
        customLabel: String,
        colorScheme: AppCloneThemeStudio.AppColorScheme?,
        customIcon: Bitmap?
    ) {
        val buildDlg = showProgressDialog("Cloning $customLabel", "Starting repackage…")
        val targetUid = activeSpaceUser?.id ?: 0
        lifecycleScope.launch {
            val (ok, msg) = AppSpaceEngine.cloneAppAsStandaloneApk(
                context = applicationContext,
                packageName = packageName,
                customLabel = customLabel,
                colorScheme = colorScheme,
                customIconBitmap = customIcon,
                targetUserId = targetUid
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

            MaterialAlertDialogBuilder(this@AppSpaceActivity)
                .setTitle("$customLabel Ready")
                .setMessage(msg)
                .setPositiveButton("Launch Now") { _, _ ->
                    launchClonedAndToast(packageName, userId = 0, isStandalone = true)
                }
                .setNeutralButton("Pin to Home") { _, _ ->
                    val pinned = AppSpaceEngine.pinClonedShortcutToHome(
                        context = this@AppSpaceActivity,
                        packageName = packageName,
                        label = customLabel,
                        userId = 0,
                        customBitmap = customIcon,
                        shortcutIdSuffix = "${System.currentTimeMillis() % 10000}"
                    )
                    Toast.makeText(
                        this@AppSpaceActivity,
                        if (pinned) "Pinned '$customLabel' to Home" else "Launcher did not support pinning",
                        Toast.LENGTH_SHORT
                    ).show()
                }
                .setNegativeButton("Done", null)
                .show()
        }
    }

    /**
     * Keep Original Signature (Xtra Sandbox) flow with live progress bar + Icon Studio option.
     */
    private fun runIntactSandboxClone(packageName: String, appLabel: String) {
        val space = activeSpaceUser
        if (space == null) {
            showCreateSandboxPicker { createdSpace ->
                if (createdSpace != null) {
                    runIntactSandboxCloneWithUser(packageName, appLabel, createdSpace.id)
                }
            }
            return
        }
        runIntactSandboxCloneWithUser(packageName, appLabel, space.id)
    }

    private fun runIntactSandboxCloneWithUser(packageName: String, appLabel: String, userId: Int) {
        val dlg = showProgressDialog("Cloning $appLabel", "Preparing Xtra Sandbox…")
        lifecycleScope.launch {
            val (ok, msg) = AppSpaceEngine.cloneApp(packageName, userId) { prog ->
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

            // Automatically launch Icon Studio on clone completion
            ShortcutIconStudio.showCustomizerDialog(this@AppSpaceActivity, packageName, appLabel, userId) {
                renderClonedGrid()
                Toast.makeText(
                    this@AppSpaceActivity,
                    "Cloned with original signature. Android locks app-drawer icon/name/colors unless re-signed — use the pinned shortcut instead.",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun launchClonedAndToast(pkg: String, userId: Int, isStandalone: Boolean) {
        lifecycleScope.launch {
            val (ok, msg) = AppSpaceEngine.launchClonedApp(
                context = applicationContext,
                packageName = pkg,
                userId = userId,
                autoUnhide = true,
                isStandalone = isStandalone
            )
            if (!ok) {
                Toast.makeText(this@AppSpaceActivity, msg, Toast.LENGTH_LONG).show()
            }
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
        val space = activeSpaceUser
        val actions = mutableListOf<Pair<String, () -> Unit>>()
        if (space != null) {
            actions.add("Install APK into Private Space…" to {
                pendingApkInstallTargetUserId = space.id
                externalApkPicker.launch(arrayOf("application/vnd.android.package-archive", "*/*"))
            })
        }
        actions.add("Install APK onto Device (User 0)…" to {
            pendingApkInstallTargetUserId = 0
            externalApkPicker.launch(arrayOf("application/vnd.android.package-archive", "*/*"))
        })
        if (space != null) {
            actions.add("Rename to \"Xtra Space\"" to {
                lifecycleScope.launch {
                    val (_, msg) = AppSpaceEngine.renameSpaceToXtra(space.id)
                    Toast.makeText(this@AppSpaceActivity, msg, Toast.LENGTH_SHORT).show()
                    refreshState(showIndicator = true)
                }
            })
            actions.add(
                (if (space.isSleeping) "Unpause / Wake Xtra Space" else "Pause / Sleep Xtra Space") to {
                    lifecycleScope.launch {
                        val (_, msg) = AppSpaceEngine.setSpaceSleep(space.id, sleep = !space.isSleeping)
                        Toast.makeText(this@AppSpaceActivity, msg, Toast.LENGTH_SHORT).show()
                        refreshState(showIndicator = true)
                    }
                }
            )
            actions.add("Suppress duplicate system icons" to {
                lifecycleScope.launch {
                    Toast.makeText(this@AppSpaceActivity, "Hiding duplicate system apps…", Toast.LENGTH_SHORT).show()
                    val (_, msg) = AppSpaceEngine.hideSystemClutter(space.id)
                    Toast.makeText(this@AppSpaceActivity, msg, Toast.LENGTH_LONG).show()
                    refreshState(showIndicator = true)
                }
            })
            val otherSpaces = allUsers.filter { it.id != 0 && !it.isManagedProfile }
            if (otherSpaces.size > 1) {
                actions.add("Switch Xtra Space (${otherSpaces.size} found)" to {
                    val labels = otherSpaces.map { u -> "Xtra Space · ${u.kind.label} (User ${u.id})" }.toTypedArray()
                    MaterialAlertDialogBuilder(this)
                        .setTitle("Switch Xtra Space")
                        .setItems(labels) { _, which ->
                            AppSpaceEngine.setSavedSpaceUserId(otherSpaces[which].id)
                            refreshState(showIndicator = true)
                        }
                        .setNegativeButton(android.R.string.cancel, null)
                        .show()
                })
            }
            actions.add("Remove Xtra Space (User ${space.id})" to {
                MaterialAlertDialogBuilder(this)
                    .setTitle("Remove Xtra Space?")
                    .setMessage("This deletes User ${space.id} and all app data inside the sandbox. On-device APK clones are unaffected.")
                    .setPositiveButton("Remove") { _, _ ->
                        lifecycleScope.launch {
                            val (_, msg) = AppSpaceEngine.removeSpaceUser(space.id)
                            Toast.makeText(this@AppSpaceActivity, msg, Toast.LENGTH_LONG).show()
                            refreshState(showIndicator = true)
                        }
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            })
        }

        MaterialAlertDialogBuilder(this)
            .setTitle(if (space != null) "Xtra Space · ${space.kind.label}" else "Xtra Space Tools")
            .setItems(actions.map { it.first }.toTypedArray()) { _, which ->
                actions[which].second()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showLegacyWorkProfileDialog(legacy: AppSpaceEngine.SpaceUser) {
        MaterialAlertDialogBuilder(this)
            .setTitle("Legacy Work Profile (User ${legacy.id})")
            .setMessage("This profile uses Android's Managed/Work type, which shows the Work tab and briefcase badges across the system.")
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
        val legacyWork = allUsers.firstOrNull { it.isManagedProfile }
        if (legacyWork != null) {
            workWarningCard.visibility = View.VISIBLE
            workWarningTitle.text = "Legacy Work Profile detected (User ${legacyWork.id})"
            workWarningDesc.text = "Android enables Work features for managed profiles. XtraSpace ignores it — rename or remove it cleanly."
        } else {
            workWarningCard.visibility = View.GONE
        }

        val space = activeSpaceUser
        val isSleeping = space?.isSleeping == true
        AppSpaceEngine.setCachedSpaceSleeping(isSleeping)
        supportActionBar?.title = buildStyledSpaceTitle(isSleeping)

        val updatedSuffix = if (lastUpdatedLabel.isNotEmpty()) " · Updated $lastUpdatedLabel" else ""
        val totalClones = (AppSpaceEngine.getClonedPackages() + AppSpaceEngine.getStandaloneClones().keys).size

        if (space == null) {
            statusTitle.text = buildStyledSpaceTitle(false)
            statusSubtitle.text = if (totalClones > 0) {
                "$totalClones clone${if (totalClones == 1) "" else "s"} ready · Optional Private Space not created$updatedSuffix"
            } else {
                "Search below to clone apps · Optional Private Space not created$updatedSuffix"
            }
            primaryBtn.visibility = View.VISIBLE
            primaryBtn.text = "Create Private Space"
            manageBtn.visibility = View.VISIBLE
            manageBtn.text = "Install APK"
            statusActions.visibility = View.VISIBLE
        } else {
            val runState = if (isSleeping) "Paused · Asleep" else "Active"
            statusTitle.text = buildStyledSpaceTitle(isSleeping, " · ${space.kind.label} (User ${space.id})")
            statusSubtitle.text = "$runState · $totalClones clone${if (totalClones == 1) "" else "s"}$updatedSuffix"
            primaryBtn.visibility = if (isSleeping) View.VISIBLE else View.GONE
            primaryBtn.text = "Unpause Space"
            manageBtn.visibility = View.VISIBLE
            manageBtn.text = "Manage Space"
            statusActions.visibility = View.VISIBLE
        }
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
            setImageDrawable(runCatching { packageManager.getApplicationIcon(item.packageName) }.getOrNull())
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
                    val uid = if (isStandalone) 0 else activeSpaceUser?.id ?: 0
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
        val space = activeSpaceUser
        val sandboxCloned = if (space != null) AppSpaceEngine.getClonedPackages() else emptySet()
        val standaloneCloned = AppSpaceEngine.getStandaloneClones().keys
        val allPkgs = (sandboxCloned + standaloneCloned).sorted()
        val hiddenSet = AppSpaceEngine.getHiddenClonedPackages()
        val discreetSet = AppSpaceEngine.getDiscreetPackages()

        gridItems.clear()
        if (allPkgs.isEmpty()) {
            clonedCard.visibility = View.GONE
            gridAdapter.notifyDataSetChanged()
            return
        }
        clonedCard.visibility = View.VISIBLE
        clonedHeader.text = "Xtra Space (${allPkgs.size}) · Tap to launch · Hold for themes & options"

        allPkgs.forEach { pkg ->
            val defaultLabel = runCatching {
                packageManager.getApplicationInfo(pkg, 0).loadLabel(packageManager).toString()
            }.getOrDefault(pkg)
            val customLabel = AppSpaceEngine.getCustomLabel(pkg) ?: defaultLabel
            gridItems.add(
                ClonedGridItem(
                    packageName = pkg,
                    displayLabel = customLabel,
                    isHidden = pkg in hiddenSet,
                    isDiscreet = pkg in discreetSet,
                    hasDisguise = SpaceDisguiseNotificationManager.getDisguiseFor(pkg)?.active == true,
                    isStandalone = pkg in standaloneCloned
                )
            )
        }
        gridAdapter.notifyDataSetChanged()
    }

    private fun showAppOptionsDialog(item: ClonedGridItem) {
        val targetUserId = if (item.isStandalone) 0 else (activeSpaceUser?.id ?: return)
        val pkg = item.packageName
        val label = item.displayLabel
        val statusFlags = buildList {
            add(if (item.isStandalone) "Re-signed" else "Intact")
            if (item.isHidden) add("Hidden")
            if (item.isDiscreet) add("Discreet")
            if (item.hasDisguise) add("Disguised")
        }.joinToString(" · ")

        val actions = mutableListOf<Pair<String, () -> Unit>>()
        actions.add("Open $label" to {
            launchClonedAndToast(pkg, targetUserId, item.isStandalone)
        })
        if (item.isStandalone) {
            actions.add("Edit UI Color Scheme & Rebuild" to {
                runResignedCloneWizard(pkg, label)
            })
        }
        actions.add("Edit Icon and Badges (Icon Studio)" to {
            ShortcutIconStudio.showCustomizerDialog(this, pkg, label, targetUserId) {
                renderClonedGrid()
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
        actions.add((if (item.isHidden) "Show Cloned App" else "Hide Cloned App") to {
            lifecycleScope.launch {
                val (_, msg) = AppSpaceEngine.setClonedAppHidden(pkg, targetUserId, !item.isHidden, isStandalone = item.isStandalone)
                Toast.makeText(this@AppSpaceActivity, "$label: $msg", Toast.LENGTH_SHORT).show()
                renderClonedGrid()
            }
        })
        actions.add((if (item.isDiscreet) "Discreet Mode: ON (Tap to turn OFF)" else "Discreet Mode: OFF") to {
            lifecycleScope.launch {
                val (_, msg) = AppSpaceEngine.setClonedAppDiscreet(pkg, targetUserId, !item.isDiscreet, isStandalone = item.isStandalone)
                Toast.makeText(this@AppSpaceActivity, "$label: $msg", Toast.LENGTH_LONG).show()
                renderClonedGrid()
            }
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

    private inner class ClonedGridAdapter : RecyclerView.Adapter<ClonedGridAdapter.VH>() {

        inner class VH(
            val root: LinearLayout,
            val iconGlow: View,
            val icon: ImageView,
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
            iconFrame.addView(glowView)
            iconFrame.addView(iconView)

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
            return VH(container, glowView, iconView, labelView, badgeView)
        }

        override fun getItemCount(): Int = gridItems.size

        @SuppressLint("ClickableViewAccessibility")
        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = gridItems[position]
            val baseDrawable = runCatching { packageManager.getApplicationIcon(item.packageName) }.getOrNull()
            val cfg = ShortcutIconStudio.loadConfigForPackage(item.packageName)
            holder.icon.setImageBitmap(ShortcutIconStudio.renderCustomIcon(this@AppSpaceActivity, baseDrawable, cfg, 160))
            holder.icon.alpha = if (item.isHidden || item.isDiscreet) 0.52f else 1f
            holder.label.text = item.displayLabel
            holder.badge.text = when {
                item.isDiscreet -> "DISCREET"
                item.isHidden -> "HIDDEN"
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
                val uid = if (item.isStandalone) 0 else (activeSpaceUser?.id ?: return@setOnClickListener)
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
