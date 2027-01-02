package moe.shizuku.manager.plugins.aiagent

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MenuItem
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.NestedScrollView
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import kotlinx.coroutines.launch
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.app.AppBarActivity
import moe.shizuku.manager.utils.ShizukuShell
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Native AI Agent Bridge Plugin Dashboard:
 * - Controls Android 16+ Gemini / System Agent AppFunctions & universal local AI bridge
 * - Granular capability permissions (Diagnostics, Automations, Module Control, Live Screens)
 * - Built-in live AI Command Console with 1-tap quick actions
 * - Execution Audit Log with 1-tap export & clear
 */
class AiAgentBridgeActivity : AppBarActivity() {

    private lateinit var heroStatusPill: TextView
    private lateinit var heroDetailText: TextView
    private lateinit var swBridgeEnabled: MaterialSwitch
    private lateinit var unshackledDock: TextView
    private var isUnshackledDockVisible = false
    private val capabilitySwitches = mutableListOf<Pair<MaterialSwitch, () -> Boolean>>()
    private lateinit var commandInput: EditText
    private lateinit var outputCard: MaterialCardView
    private lateinit var outputTitle: TextView
    private lateinit var outputBody: TextView
    private lateinit var auditContainer: LinearLayout

    private var bindingMasterSwitch = false
    private var bindingCapSwitches = false

    private var primaryColor = 0
    private var onPrimaryColor = 0
    private var surfaceLow = 0
    private var surfaceHigh = 0
    private var onSurface = 0
    private var onSurfaceVar = 0
    private var outlineVar = 0

    override val enableCollapsibleSubHeader: Boolean get() = false

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        supportActionBar?.title = getString(R.string.home_ai_agent_title)
        supportActionBar?.subtitle = if (AiAgentBridgeEngine.isAppFunctionsPlatformSupported()) {
            "Android 16+ AppFunctions · On-Device AI"
        } else {
            "On-Device AI Command & Automation Bridge"
        }

        primaryColor = MaterialColors.getColor(this, androidx.appcompat.R.attr.colorPrimary, 0xFF4354C4.toInt())
        onPrimaryColor = MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnPrimary, Color.WHITE)
        surfaceLow = MaterialColors.getColor(this, com.google.android.material.R.attr.colorSurfaceContainerLow, 0xFFEAE7E0.toInt())
        surfaceHigh = MaterialColors.getColor(this, com.google.android.material.R.attr.colorSurfaceContainerHigh, 0xFFD6D1C7.toInt())
        onSurface = MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurface, Color.BLACK)
        onSurfaceVar = MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurfaceVariant, Color.DKGRAY)
        outlineVar = MaterialColors.getColor(this, com.google.android.material.R.attr.colorOutlineVariant, Color.GRAY)

        val container = FrameLayout(this).apply {
            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }

        val triggerPullPx = 36f * resources.displayMetrics.density
        var bottomDragTracking = false
        var bottomDragStartY = 0f

        val scroll = object : NestedScrollView(this) {
            override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        bottomDragTracking = !canScrollVertically(1)
                        bottomDragStartY = ev.rawY
                    }
                    MotionEvent.ACTION_MOVE -> {
                        if (!bottomDragTracking && !canScrollVertically(1)) {
                            bottomDragTracking = true
                            bottomDragStartY = ev.rawY
                        }
                        if (bottomDragTracking && !isUnshackledDockVisible) {
                            val pullUp = bottomDragStartY - ev.rawY
                            if (pullUp >= triggerPullPx) {
                                revealUnshackledDock()
                            }
                        }
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        bottomDragTracking = false
                    }
                }
                return super.dispatchTouchEvent(ev)
            }
        }.apply {
            isFillViewport = true
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setOnScrollChangeListener(NestedScrollView.OnScrollChangeListener { v, _, scrollY, _, oldScrollY ->
                if (scrollY < oldScrollY - 18 && isUnshackledDockVisible && v.canScrollVertically(1)) {
                    hideUnshackledDock()
                }
            })
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(10), dp(16), dp(96))
        }
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val nav = insets.getInsets(WindowInsetsCompat.Type.navigationBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(dp(16), dp(10), dp(16), dp(96) + nav.bottom)
            insets
        }

        root.addView(buildHeroCard())
        root.addView(buildCommandConsoleCard())
        root.addView(buildPermissionsCard())
        root.addView(buildAuditLogCard())

        scroll.addView(root)
        container.addView(scroll)

        // Frameless bottom extra-overscroll dock — text only, no key icon (mirrors HomeActivity unlock swipe)
        unshackledDock = buildUnshackledOverscrollDock()
        val baseBottomMargin = dp(28)
        ViewCompat.setOnApplyWindowInsetsListener(unshackledDock) { v, insets ->
            val sys = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            val lp = v.layoutParams as? FrameLayout.LayoutParams
            if (lp != null && lp.bottomMargin != baseBottomMargin + sys.bottom) {
                lp.bottomMargin = baseBottomMargin + sys.bottom
                v.layoutParams = lp
            }
            insets
        }
        container.addView(unshackledDock)

        setContentView(container)
        ViewCompat.requestApplyInsets(unshackledDock)
        refreshUi()
    }

    override fun onResume() {
        super.onResume()
        refreshUi()
    }

    private fun makeCard(bgColor: Int = surfaceLow): MaterialCardView = MaterialCardView(this).apply {
        radius = dp(24).toFloat()
        cardElevation = 0f
        strokeWidth = dp(1)
        strokeColor = outlineVar
        setCardBackgroundColor(bgColor)
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(12) }
    }

    private fun buildHeroCard(): View {
        val card = makeCard(surfaceLow)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(16), dp(18), dp(16))
        }

        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleCol.addView(TextView(this).apply {
            text = "PLUGIN · ON-DEVICE AI BRIDGE"
            textSize = 11f
            setTypeface(typeface, Typeface.BOLD)
            letterSpacing = 0.08f
            setTextColor(primaryColor)
        })
        titleCol.addView(TextView(this).apply {
            text = "AI Agent Bridge"
            textSize = 19f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(onSurface)
        })
        topRow.addView(titleCol)

        heroStatusPill = TextView(this).apply {
            textSize = 11f
            setTypeface(typeface, Typeface.BOLD)
            setPadding(dp(12), dp(5), dp(12), dp(5))
        }
        topRow.addView(heroStatusPill)
        col.addView(topRow)

        heroDetailText = TextView(this).apply {
            textSize = 12.5f
            setTextColor(onSurfaceVar)
            setPadding(0, dp(10), 0, dp(12))
        }
        col.addView(heroDetailText)

        val switchRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(16).toFloat()
                setColor(surfaceHigh)
            }
        }
        switchRow.addView(TextView(this).apply {
            text = "Allow Gemini & on-device AI access"
            textSize = 13.5f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(onSurface)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        swBridgeEnabled = MaterialSwitch(this).apply {
            setOnCheckedChangeListener { _, checked ->
                if (bindingMasterSwitch) return@setOnCheckedChangeListener
                if (!AiAgentBridgeEngine.isPluginInstalled()) {
                    AiAgentBridgeEngine.installPlugin()
                }
                AiAgentBridgeEngine.setBridgeEnabled(checked)
                refreshUi()
                Toast.makeText(
                    this@AiAgentBridgeActivity,
                    if (checked) "AI Agent Bridge enabled" else "AI Agent Bridge paused",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
        switchRow.addView(swBridgeEnabled)
        col.addView(switchRow)

        card.addView(col)
        return card
    }

    private fun buildCommandConsoleCard(): View {
        val card = makeCard(surfaceHigh)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }

        col.addView(TextView(this).apply {
            text = "LIVE AGENT CONSOLE"
            textSize = 11f
            setTypeface(typeface, Typeface.BOLD)
            letterSpacing = 0.08f
            setTextColor(primaryColor)
        })
        col.addView(TextView(this).apply {
            text = "Test or run any AI action directly — same toolset Gemini & system agents call."
            textSize = 12.5f
            setTextColor(onSurfaceVar)
            setPadding(0, dp(3), 0, dp(10))
        })

        val inputRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        commandInput = EditText(this).apply {
            hint = "e.g. autofix health, device info, pair adb…"
            textSize = 13.5f
            setTextColor(onSurface)
            setHintTextColor(onSurfaceVar)
            setSingleLine(true)
            imeOptions = EditorInfo.IME_ACTION_GO
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(16).toFloat()
                setColor(surfaceLow)
            }
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(8)
            }
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_GO) {
                    runConsoleCommand(text?.toString().orEmpty())
                    true
                } else false
            }
        }
        inputRow.addView(commandInput)

        val runBtn = MaterialButton(this).apply {
            text = "Run"
            cornerRadius = dp(999)
            setOnClickListener { runConsoleCommand(commandInput.text?.toString().orEmpty()) }
        }
        inputRow.addView(runBtn)
        col.addView(inputRow)

        // Quick action chips
        val quickScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            setPadding(0, dp(10), 0, dp(2))
        }
        val chipRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val presets = listOf(
            "Status" to "status",
            "Start" to "start shizuku",
            "Stop" to "stop shizuku",
            "Pair ADB" to "pair wireless adb",
            "Explore" to "explore",
            "Health + Fix" to "autofix health",
            "Device Info" to "device info",
            "Clean Cache" to "clean cache",
            "Automations" to "list automations",
            "Logs" to "diagnostic logs"
        )
        presets.forEach { (label, cmd) ->
            chipRow.addView(MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = label
                textSize = 12f
                cornerRadius = dp(999)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = dp(6) }
                setOnClickListener {
                    commandInput.setText(cmd)
                    runConsoleCommand(cmd)
                }
            })
        }
        quickScroll.addView(chipRow)
        col.addView(quickScroll)

        outputCard = MaterialCardView(this).apply {
            radius = dp(18).toFloat()
            cardElevation = 0f
            strokeWidth = 0
            setCardBackgroundColor(surfaceLow)
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
        }
        val outCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }
        outputTitle = TextView(this).apply {
            textSize = 13.5f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(primaryColor)
        }
        outputBody = TextView(this).apply {
            textSize = 12f
            setTextColor(onSurface)
            setTextIsSelectable(true)
            setPadding(0, dp(4), 0, 0)
        }
        outCol.addView(outputTitle)
        outCol.addView(outputBody)
        outputCard.addView(outCol)
        col.addView(outputCard)

        card.addView(col)
        return card
    }

    private fun buildPermissionsCard(): View {
        val card = makeCard(surfaceLow)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(12))
        }
        col.addView(TextView(this).apply {
            text = "CAPABILITY PERMISSIONS"
            textSize = 11f
            setTypeface(typeface, Typeface.BOLD)
            letterSpacing = 0.08f
            setTextColor(primaryColor)
            setPadding(0, 0, 0, dp(8))
        })

        capabilitySwitches.clear()
        fun addToggle(
            title: String,
            subtitle: String,
            rawGetter: () -> Boolean,
            onChange: (Boolean) -> Unit
        ) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(6), 0, dp(6))
            }
            val textCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = dp(10)
                }
            }
            textCol.addView(TextView(this).apply {
                text = title
                textSize = 14f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(onSurface)
            })
            textCol.addView(TextView(this).apply {
                text = subtitle
                textSize = 12f
                setTextColor(onSurfaceVar)
            })
            val sw = MaterialSwitch(this).apply {
                isChecked = rawGetter() || AiAgentBridgeEngine.isUnshackledMode()
                setOnCheckedChangeListener { _, checked ->
                    if (bindingCapSwitches) return@setOnCheckedChangeListener
                    onChange(checked)
                }
            }
            capabilitySwitches.add(sw to rawGetter)
            row.addView(textCol)
            row.addView(sw)
            col.addView(row)
        }

        addToggle(
            "Diagnostics & Telemetry",
            "Read health score, device info, battery metrics, logs & run Auto-Fix",
            { AiAgentBridgeEngine.isDiagnosticsAllowedRaw() }
        ) { AiAgentBridgeEngine.setDiagnosticsAllowed(it) }

        addToggle(
            "Run Automations",
            "List and execute your saved Shizuku Xtra automation scripts",
            { AiAgentBridgeEngine.isAutomationsAllowedRaw() }
        ) { AiAgentBridgeEngine.setAutomationsAllowed(it) }

        addToggle(
            "Module Control",
            "Toggle Ghost Mode, Firewall, Private DNS, Clipboard, Links & System Profiles",
            { AiAgentBridgeEngine.isModuleControlAllowedRaw() }
        ) { AiAgentBridgeEngine.setModuleControlAllowed(it) }

        addToggle(
            "Live Screen Navigation",
            "Open pairing, terminal, diagnostics, or module screens directly for you",
            { AiAgentBridgeEngine.isScreenOpenAllowedRaw() }
        ) { AiAgentBridgeEngine.setScreenOpenAllowed(it) }

        addToggle(
            "Privileged Terminal (Opt-In)",
            "Allow AI to run guarded Shizuku shell commands (destructive commands remain blocked)",
            { AiAgentBridgeEngine.isTerminalAllowedRaw() }
        ) { AiAgentBridgeEngine.setTerminalAllowed(it) }

        card.addView(col)
        return card
    }

    private fun buildUnshackledOverscrollDock(): TextView {
        val outValue = android.util.TypedValue()
        theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, outValue, true)
        return TextView(this).apply {
            text = "Unshackled AI Mode"
            textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(dp(20), dp(12), dp(20), dp(12))
            if (outValue.resourceId != 0) {
                setBackgroundResource(outValue.resourceId)
            }
            isClickable = true
            isFocusable = true
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            ).apply {
                bottomMargin = dp(28)
            }
            setOnClickListener { v ->
                if (ShizukuSettings.getAppHapticFeedback()) {
                    v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                }
                if (AiAgentBridgeEngine.isUnshackledMode()) {
                    showDisableUnshackledDialog()
                } else {
                    showUnshackledWarningDialog()
                }
            }
        }
    }

    private fun revealUnshackledDock() {
        if (isUnshackledDockVisible) return
        val dp = resources.displayMetrics.density
        isUnshackledDockVisible = true
        unshackledDock.animate().cancel()
        unshackledDock.visibility = View.VISIBLE
        unshackledDock.translationY = 42f * dp
        unshackledDock.alpha = 0f
        if (ShizukuSettings.getAppHapticFeedback()) {
            unshackledDock.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        }
        unshackledDock.animate()
            .translationY(0f)
            .alpha(1f)
            .setDuration(240L)
            .setInterpolator(DecelerateInterpolator())
            .start()
    }

    private fun hideUnshackledDock() {
        if (!isUnshackledDockVisible) return
        val dp = resources.displayMetrics.density
        isUnshackledDockVisible = false
        unshackledDock.animate().cancel()
        unshackledDock.animate()
            .translationY(38f * dp)
            .alpha(0f)
            .setDuration(180L)
            .setInterpolator(DecelerateInterpolator())
            .withEndAction {
                if (!isUnshackledDockVisible) {
                    unshackledDock.visibility = View.GONE
                }
            }
            .start()
    }

    private fun showUnshackledWarningDialog() {
        val message = buildString {
            append("Enabling Unshackled AI Mode will disable the app's guidance mode, capability locks, and command safety blocklists.\n\n")
            append("The on-device AI will have full range and can execute destructive actions within the app and shell (including disabling or uninstalling apps, wiping app data, and running unrestricted terminal commands) that could break core functions or system stability if not careful.\n\n")
            append("The developer is not responsible for anything that goes wrong, so ensure all prompts to the AI take into account that Shizuku isn't indestructible.\n\n")
            append("(in short, be fucking careful. nerds.)")
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("Unshackled AI Mode")
            .setMessage(message)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Enable") { _, _ ->
                if (!AiAgentBridgeEngine.isPluginInstalled()) {
                    AiAgentBridgeEngine.installPlugin()
                }
                if (!AiAgentBridgeEngine.isBridgeEnabled()) {
                    AiAgentBridgeEngine.setBridgeEnabled(true)
                }
                AiAgentBridgeEngine.setUnshackledMode(true)
                hideUnshackledDock()
                refreshUi()
                Toast.makeText(
                    this@AiAgentBridgeActivity,
                    "Unshackled AI Mode active",
                    Toast.LENGTH_SHORT
                ).show()
            }
            .show()
    }

    private fun showDisableUnshackledDialog() {
        MaterialAlertDialogBuilder(this)
            .setTitle("Disable Unshackled AI Mode?")
            .setMessage("This will restore the app's guidance mode, command safety blocklists, and your individual capability toggles.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Disable") { _, _ ->
                AiAgentBridgeEngine.setUnshackledMode(false)
                hideUnshackledDock()
                refreshUi()
                Toast.makeText(
                    this@AiAgentBridgeActivity,
                    "Unshackled AI Mode disabled — guidance restored",
                    Toast.LENGTH_SHORT
                ).show()
            }
            .show()
    }

    private fun buildAuditLogCard(): View {
        val card = makeCard(surfaceLow)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(14))
        }
        val hdr = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        hdr.addView(TextView(this).apply {
            text = "AGENT AUDIT LOG"
            textSize = 11f
            setTypeface(typeface, Typeface.BOLD)
            letterSpacing = 0.08f
            setTextColor(primaryColor)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        hdr.addView(MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = "Export"
            textSize = 11.5f
            cornerRadius = dp(999)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = dp(6)
            }
            setOnClickListener {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                cm?.setPrimaryClip(ClipData.newPlainText("AI Agent Bridge Audit", AiAgentBridgeEngine.exportAuditReport()))
                Toast.makeText(this@AiAgentBridgeActivity, "Copied audit log to clipboard", Toast.LENGTH_SHORT).show()
            }
        })
        hdr.addView(MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = "Clear"
            textSize = 11.5f
            cornerRadius = dp(999)
            setOnClickListener {
                AiAgentBridgeEngine.clearAuditLog()
                refreshAuditLog()
                Toast.makeText(this@AiAgentBridgeActivity, "Audit log cleared", Toast.LENGTH_SHORT).show()
            }
        })
        col.addView(hdr)

        auditContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(8), 0, 0)
        }
        col.addView(auditContainer)

        card.addView(col)
        return card
    }

    private fun runConsoleCommand(cmd: String) {
        outputCard.visibility = View.VISIBLE
        outputTitle.text = "Running…"
        outputBody.text = cmd
        lifecycleScope.launch {
            val res = AiAgentBridgeEngine.executeNaturalCommand(applicationContext, cmd, source = "Local Console")
            if (isFinishing || isDestroyed) return@launch
            outputTitle.text = res.title
            outputBody.text = res.output
            refreshUi()
        }
    }

    private fun refreshUi() {
        val active = AiAgentBridgeEngine.isBridgeActive()
        val unshackled = AiAgentBridgeEngine.isUnshackledMode()
        val dangerColor = 0xFFB3261E.toInt()

        bindingMasterSwitch = true
        swBridgeEnabled.isChecked = AiAgentBridgeEngine.isBridgeEnabled()
        bindingMasterSwitch = false

        bindingCapSwitches = true
        capabilitySwitches.forEach { (sw, rawGetter) ->
            sw.isChecked = unshackled || rawGetter()
            sw.isEnabled = !unshackled
            sw.alpha = if (unshackled) 0.55f else 1f
        }
        bindingCapSwitches = false

        unshackledDock.text = if (unshackled) "Unshackled AI Mode · Active" else "Unshackled AI Mode"
        unshackledDock.setTextColor(if (unshackled) dangerColor else onSurface)

        heroStatusPill.text = when {
            unshackled -> "UNSHACKLED"
            active -> "BRIDGE LIVE"
            else -> "PAUSED"
        }
        if (unshackled) {
            heroStatusPill.setTextColor(Color.WHITE)
            heroStatusPill.background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 999f
                setColor(dangerColor)
            }
        } else if (active) {
            heroStatusPill.setTextColor(onPrimaryColor)
            heroStatusPill.background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 999f
                setColor(primaryColor)
            }
        } else {
            heroStatusPill.setTextColor(primaryColor)
            heroStatusPill.background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 999f
                setColor(surfaceHigh)
                setStroke(dp(1), ColorUtils.setAlphaComponent(primaryColor, 150))
            }
        }

        val afStatus = if (AiAgentBridgeEngine.isAppFunctionsPlatformSupported()) {
            "Android ${Build.VERSION.RELEASE} AppFunctions + Google App Actions: 16 Gemini tools ready"
        } else {
            "Google App Actions + Local AI Console & Auth Intent Bridge active (16 tools)"
        }
        val shz = if (ShizukuShell.isAvailable()) "Shizuku: Running" else "Shizuku: Stopped (can open Pairing)"
        heroDetailText.text = "$afStatus\n$shz · ${AiAgentBridgeEngine.getTotalCalls()} total AI call(s)"

        refreshAuditLog()
    }

    private fun refreshAuditLog() {
        auditContainer.removeAllViews()
        val entries = AiAgentBridgeEngine.getAuditLog()
        if (entries.isEmpty()) {
            auditContainer.addView(TextView(this).apply {
                text = "No AI agent calls yet. Tap a quick action above or ask Gemini to inspect Shizuku Xtra."
                textSize = 12.5f
                setTextColor(onSurfaceVar)
                setPadding(0, dp(4), 0, dp(4))
            })
            return
        }
        val fmt = SimpleDateFormat("HH:mm:ss", Locale.US)
        entries.take(15).forEach { e ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), dp(8), dp(12), dp(8))
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dp(14).toFloat()
                    setColor(surfaceHigh)
                }
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(6) }
            }
            row.addView(TextView(this).apply {
                text = "${fmt.format(Date(e.timestampMs))} · ${e.source} · ${e.tool}"
                textSize = 11.5f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(if (e.success) primaryColor else 0xFFB3261E.toInt())
            })
            row.addView(TextView(this).apply {
                text = e.summary
                textSize = 12f
                setTextColor(onSurface)
                setPadding(0, dp(2), 0, 0)
            })
            auditContainer.addView(row)
        }
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == android.R.id.home) {
            finish()
            return true
        }
        return super.onOptionsItemSelected(item)
    }
}
