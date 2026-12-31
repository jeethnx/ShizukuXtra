package moe.shizuku.manager.plugins.linkinterceptor

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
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
import com.google.android.material.progressindicator.LinearProgressIndicator
import kotlinx.coroutines.launch
import moe.shizuku.manager.app.AppBarActivity
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Shizuku Link Interceptor Plugin UI:
 * - Toggle OS-level link interception (silent toast + browser handoff OR always-inspect)
 * - Choose target browser, shortlink unwrapping, Threat Intel blocking, HTTPS upgrade
 * - Manual Paste & Inspect sandbox to scrub trackers & trace redirects before opening
 * - Local recent cleaned-links history
 */
class LinkInterceptorActivity : AppBarActivity() {

    companion object {
        private const val EXTRA_INITIAL_URL = "extra_initial_url"

        fun openWithUrl(context: Context, url: String) {
            context.startActivity(
                Intent(context, LinkInterceptorActivity::class.java).apply {
                    putExtra(EXTRA_INITIAL_URL, url)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            )
        }
    }

    private lateinit var rootCol: LinearLayout
    private lateinit var statusPillTv: TextView
    private lateinit var statsTv: TextView
    private lateinit var enableSwitch: MaterialSwitch
    private lateinit var browserValueTv: TextView
    private lateinit var urlInput: EditText
    private lateinit var inspectProgress: LinearProgressIndicator
    private lateinit var inspectResultContainer: LinearLayout
    private lateinit var historyContainer: LinearLayout

    private var primaryColor = 0
    private var onPrimaryColor = 0
    private var primaryLight = 0
    private var containerColor = 0
    private var onContainerColor = 0
    private var surfaceLow = 0
    private var surfaceHigh = 0
    private var onSurface = 0
    private var onSurfaceVar = 0

    override val enableCollapsibleSubHeader: Boolean get() = false

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Strictly Xtra-only plugin
        if (moe.shizuku.manager.app.AppExperienceController.isEffectiveStandardMode()) {
            finish()
            return
        }

        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        supportActionBar?.title = "Link Interceptor"
        supportActionBar?.subtitle = "Strip trackers & screen links automatically"

        primaryColor = MaterialColors.getColor(this, androidx.appcompat.R.attr.colorPrimary, 0xFF6B7AE8.toInt())
        onPrimaryColor = MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnPrimary, Color.WHITE)
        primaryLight = ColorUtils.blendARGB(primaryColor, Color.WHITE, 0.28f)
        containerColor = MaterialColors.getColor(this, com.google.android.material.R.attr.colorPrimaryContainer, 0xFF283052.toInt())
        onContainerColor = MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnPrimaryContainer, Color.WHITE)
        surfaceLow = MaterialColors.getColor(this, com.google.android.material.R.attr.colorSurfaceContainerLow, 0xFF151822.toInt())
        surfaceHigh = MaterialColors.getColor(this, com.google.android.material.R.attr.colorSurfaceContainerHigh, 0xFF1F2433.toInt())
        onSurface = MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurface, Color.WHITE)
        onSurfaceVar = MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurfaceVariant, 0xFFB0B7C8.toInt())

        val scroll = NestedScrollView(this).apply {
            isFillViewport = true
            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        rootCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(10), dp(16), dp(28))
        }
        ViewCompat.setOnApplyWindowInsetsListener(rootCol) { v, insets ->
            val nav = insets.getInsets(WindowInsetsCompat.Type.navigationBars())
            v.setPadding(dp(16), dp(10), dp(16), dp(28) + nav.bottom)
            insets
        }
        scroll.addView(rootCol)
        setContentView(scroll)

        buildHeroCard()
        buildManualInspectCard()
        buildSettingsCard()
        buildHistoryCard()

        refreshAllUi()

        val initialUrl = intent?.getStringExtra(EXTRA_INITIAL_URL)
        if (!initialUrl.isNullOrBlank()) {
            urlInput.setText(initialUrl)
            runManualInspection(initialUrl)
        }
    }

    override fun onResume() {
        super.onResume()
        if (moe.shizuku.manager.app.AppExperienceController.isEffectiveStandardMode()) {
            finish()
            return
        }
        refreshAllUi()
    }

    private fun makeCard(radiusDp: Int = 26, bgColor: Int = surfaceHigh): MaterialCardView =
        MaterialCardView(this).apply {
            radius = dp(radiusDp).toFloat()
            cardElevation = 0f
            strokeWidth = 0
            setCardBackgroundColor(bgColor)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(12) }
        }

    private fun applyThemedPill(view: TextView, text: String, style: String) {
        view.text = text
        view.textSize = 10.5f
        view.typeface = Typeface.DEFAULT_BOLD
        view.setPadding(dp(10), dp(4), dp(10), dp(4))
        when (style) {
            "active" -> {
                view.setTextColor(onPrimaryColor)
                view.background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = 999f
                    setColor(primaryColor)
                }
            }
            "inverted" -> {
                view.setTextColor(primaryColor)
                view.background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = 999f
                    setColor(onPrimaryColor)
                    setStroke(dp(1), ColorUtils.setAlphaComponent(primaryColor, 180))
                }
            }
            else -> {
                view.setTextColor(onContainerColor)
                view.background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = 999f
                    setColor(containerColor)
                }
            }
        }
    }

    private fun makePill(text: String, style: String = "tonal"): TextView = TextView(this).apply {
        applyThemedPill(this, text, style)
    }

    private fun buildHeroCard() {
        val card = makeCard(28, surfaceLow)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(18), dp(18), dp(16))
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
            text = "Shizuku Link Interceptor"
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(onSurface)
        })
        statsTv = TextView(this).apply {
            textSize = 12.5f
            setTextColor(onSurfaceVar)
            setPadding(0, dp(4), 0, 0)
        }
        titleCol.addView(statsTv)
        topRow.addView(titleCol)

        statusPillTv = makePill("OFF", "inverted")
        topRow.addView(statusPillTv)
        col.addView(topRow)

        val toggleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(14), 0, dp(8))
        }
        toggleRow.addView(TextView(this).apply {
            text = "Enable OS Link & Share Interception"
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(onSurface)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        enableSwitch = MaterialSwitch(this).apply {
            setOnCheckedChangeListener { _, checked ->
                if (LinkInterceptorEngine.isInterceptorEnabled(this@LinkInterceptorActivity) != checked) {
                    LinkInterceptorEngine.setInterceptorEnabled(this@LinkInterceptorActivity, checked)
                    refreshStatusHeader()
                    Toast.makeText(
                        this@LinkInterceptorActivity,
                        if (checked) "Link Interceptor active (available in Share & Default Browser)"
                        else "Link Interceptor disabled",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }
        toggleRow.addView(enableSwitch)
        col.addView(toggleRow)

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(4) }
        }
        btnRow.addView(MaterialButton(this).apply {
            text = "Set Default Browser"
            isAllCaps = false
            cornerRadius = dp(999)
            textSize = 12.5f
            insetTop = 0; insetBottom = 0
            backgroundTintList = ColorStateList.valueOf(primaryColor)
            setTextColor(onPrimaryColor)
            layoutParams = LinearLayout.LayoutParams(0, dp(42), 1f).apply { marginEnd = dp(8) }
            setOnClickListener {
                if (!LinkInterceptorEngine.isInterceptorEnabled(this@LinkInterceptorActivity)) {
                    LinkInterceptorEngine.setInterceptorEnabled(this@LinkInterceptorActivity, true)
                    refreshStatusHeader()
                }
                if (!LinkInterceptorEngine.openDefaultBrowserSettings(this@LinkInterceptorActivity)) {
                    Toast.makeText(this@LinkInterceptorActivity, "Open Android Settings -> Default apps -> Browser app", Toast.LENGTH_LONG).show()
                }
            }
        })
        btnRow.addView(MaterialButton(this).apply {
            text = "Target Browser"
            isAllCaps = false
            cornerRadius = dp(999)
            textSize = 12.5f
            insetTop = 0; insetBottom = 0
            backgroundTintList = ColorStateList.valueOf(containerColor)
            setTextColor(onContainerColor)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(42))
            setOnClickListener { showTargetBrowserPicker() }
        })
        col.addView(btnRow)
        card.addView(col)
        rootCol.addView(card)
    }

    private fun buildManualInspectCard() {
        val card = makeCard(26)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(16), dp(18), dp(16))
        }
        col.addView(TextView(this).apply {
            text = "Paste & Inspect Link"
            textSize = 15.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(onSurface)
        })
        col.addView(TextView(this).apply {
            text = "Test any link manually: unwrap redirects, view stripped trackers, and check Threat Intel."
            textSize = 12f
            setTextColor(onSurfaceVar)
            setPadding(0, dp(3), 0, dp(10))
        })

        urlInput = EditText(this).apply {
            hint = "https://example.com/?utm_source=..."
            textSize = 13.5f
            setTextColor(onSurface)
            setHintTextColor(onSurfaceVar)
            setSingleLine(true)
            imeOptions = EditorInfo.IME_ACTION_GO
            setPadding(dp(16), dp(12), dp(16), dp(12))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(18).toFloat()
                setColor(surfaceLow)
            }
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_GO) {
                    runManualInspection(text?.toString().orEmpty())
                    true
                } else false
            }
        }
        col.addView(urlInput)

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(10) }
        }
        btnRow.addView(MaterialButton(this).apply {
            text = "Inspect & Clean"
            isAllCaps = false
            cornerRadius = dp(999)
            textSize = 12.5f
            insetTop = 0; insetBottom = 0
            backgroundTintList = ColorStateList.valueOf(primaryColor)
            setTextColor(onPrimaryColor)
            layoutParams = LinearLayout.LayoutParams(0, dp(40), 1f).apply { marginEnd = dp(8) }
            setOnClickListener { runManualInspection(urlInput.text?.toString().orEmpty()) }
        })
        btnRow.addView(MaterialButton(this).apply {
            text = "Paste"
            isAllCaps = false
            cornerRadius = dp(999)
            textSize = 12.5f
            insetTop = 0; insetBottom = 0
            backgroundTintList = ColorStateList.valueOf(containerColor)
            setTextColor(onContainerColor)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40))
            setOnClickListener {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                val clip = cm?.primaryClip?.getItemAt(0)?.coerceToText(this@LinkInterceptorActivity)?.toString().orEmpty()
                val extracted = LinkInterceptorEngine.extractUrlFromText(clip)
                if (extracted != null) {
                    urlInput.setText(extracted)
                    runManualInspection(extracted)
                } else {
                    Toast.makeText(this@LinkInterceptorActivity, "No URL found in clipboard", Toast.LENGTH_SHORT).show()
                }
            }
        })
        col.addView(btnRow)

        inspectProgress = LinearProgressIndicator(this).apply {
            isIndeterminate = true
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(10) }
        }
        col.addView(inspectProgress)

        inspectResultContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(0, dp(12), 0, 0)
        }
        col.addView(inspectResultContainer)
        card.addView(col)
        rootCol.addView(card)
    }

    private fun runManualInspection(raw: String) {
        val extracted = LinkInterceptorEngine.extractUrlFromText(raw)
        if (extracted == null) {
            Toast.makeText(this, "Enter or paste a valid URL", Toast.LENGTH_SHORT).show()
            return
        }
        inspectProgress.visibility = View.VISIBLE
        inspectResultContainer.visibility = View.GONE
        lifecycleScope.launch {
            val res = LinkInterceptorEngine.processUrl(extracted, recordHistory = true)
            inspectProgress.visibility = View.GONE
            renderInspectResult(res)
            refreshStatusHeader()
            renderHistoryList()
        }
    }

    private fun renderInspectResult(res: LinkInterceptorEngine.ProcessedLink) {
        inspectResultContainer.removeAllViews()
        inspectResultContainer.visibility = View.VISIBLE

        val verdictStyle = when (res.verdict) {
            LinkInterceptorEngine.LinkVerdict.SAFE -> "active"
            LinkInterceptorEngine.LinkVerdict.CAUTION -> "tonal"
            LinkInterceptorEngine.LinkVerdict.DANGER -> "inverted"
        }

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(18).toFloat()
                setColor(surfaceLow)
            }
        }
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        head.addView(makePill(res.verdict.label.uppercase(Locale.ROOT), verdictStyle))
        head.addView(TextView(this).apply {
            text = "  ${res.finalHost.ifBlank { "URL" }}"
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(onSurface)
            maxLines = 1
        })
        box.addView(head)

        box.addView(TextView(this).apply {
            text = res.verdictReason
            textSize = 12f
            setTextColor(onSurfaceVar)
            setPadding(0, dp(6), 0, dp(6))
        })

        if (res.strippedParams.isNotEmpty()) {
            box.addView(TextView(this).apply {
                text = "Stripped (${res.strippedParams.size}): ${res.strippedParams.joinToString(", ")}"
                textSize = 11.5f
                setTextColor(primaryLight)
                setPadding(0, 0, 0, dp(6))
            })
        }

        if (res.redirectHops.size > 1) {
            box.addView(TextView(this).apply {
                text = "Redirect Chain (${res.redirectHops.size} hops):\n" +
                    res.redirectHops.mapIndexed { idx, h -> "${idx + 1}. $h" }.joinToString("\n")
                textSize = 11f
                setTextColor(onSurfaceVar)
                setPadding(0, 0, 0, dp(6))
            })
        }

        box.addView(TextView(this).apply {
            text = res.cleanedUrl
            textSize = 12.5f
            setTextColor(onSurface)
            setTextIsSelectable(true)
            setPadding(0, dp(2), 0, dp(10))
        })

        val actionRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        actionRow.addView(MaterialButton(this).apply {
            text = "Copy Clean"
            isAllCaps = false
            cornerRadius = dp(999)
            textSize = 12f
            insetTop = 0; insetBottom = 0
            backgroundTintList = ColorStateList.valueOf(containerColor)
            setTextColor(onContainerColor)
            layoutParams = LinearLayout.LayoutParams(0, dp(38), 1f).apply { marginEnd = dp(8) }
            setOnClickListener {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                cm?.setPrimaryClip(ClipData.newPlainText("Clean URL", res.cleanedUrl))
                Toast.makeText(this@LinkInterceptorActivity, "Copied clean link", Toast.LENGTH_SHORT).show()
            }
        })
        actionRow.addView(MaterialButton(this).apply {
            text = if (res.verdict == LinkInterceptorEngine.LinkVerdict.DANGER) "Open Anyway" else "Open Browser"
            isAllCaps = false
            cornerRadius = dp(999)
            textSize = 12f
            insetTop = 0; insetBottom = 0
            val isDanger = res.verdict == LinkInterceptorEngine.LinkVerdict.DANGER
            backgroundTintList = ColorStateList.valueOf(if (isDanger) onPrimaryColor else primaryColor)
            setTextColor(if (isDanger) primaryColor else onPrimaryColor)
            layoutParams = LinearLayout.LayoutParams(0, dp(38), 1f)
            setOnClickListener {
                val opened = LinkInterceptorEngine.forwardToBrowser(this@LinkInterceptorActivity, res.cleanedUrl)
                if (opened == null) {
                    Toast.makeText(this@LinkInterceptorActivity, "No external browser found", Toast.LENGTH_SHORT).show()
                }
            }
        })
        box.addView(actionRow)
        inspectResultContainer.addView(box)
    }

    private fun buildSettingsCard() {
        val card = makeCard(26)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(16), dp(18), dp(12))
        }
        col.addView(TextView(this).apply {
            text = "Interception Rules"
            textSize = 15.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(onSurface)
            setPadding(0, 0, 0, dp(6))
        })

        // Target browser row
        val browserRow = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(8), 0, dp(8))
            setOnClickListener { showTargetBrowserPicker() }
        }
        browserRow.addView(TextView(this).apply {
            text = "Forward Clean Links To"
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(onSurface)
        })
        browserValueTv = TextView(this).apply {
            textSize = 12f
            setTextColor(primaryLight)
        }
        browserRow.addView(browserValueTv)
        col.addView(browserRow)

        col.addView(makeSwitchRow(
            "Silent Toast Handoff",
            "Auto-clean links in the background with a brief toast and open your browser immediately (off = inspect dialog every time)",
            LinkInterceptorEngine.isSilentToastMode()
        ) { LinkInterceptorEngine.setSilentToastMode(it) })

        col.addView(makeSwitchRow(
            "Unwrap Shortlinks & Redirects",
            "Expand t.co, bit.ly, amzn.to, l.facebook.com, and SafeLinks to inspect real destinations",
            LinkInterceptorEngine.isUnwrapShortlinks()
        ) { LinkInterceptorEngine.setUnwrapShortlinks(it) })

        col.addView(makeSwitchRow(
            "Block Threat Intel Links",
            "Pause and warn whenever a link points to a known phishing, malware, or danger-repo host",
            LinkInterceptorEngine.isBlockThreats()
        ) { LinkInterceptorEngine.setBlockThreats(it) })

        col.addView(makeSwitchRow(
            "Upgrade HTTP to HTTPS",
            "Automatically rewrite plain http:// links to encrypted https://",
            LinkInterceptorEngine.isUpgradeHttps()
        ) { LinkInterceptorEngine.setUpgradeHttps(it) })

        card.addView(col)
        rootCol.addView(card)
    }

    private fun buildHistoryCard() {
        val card = makeCard(26)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(16), dp(18), dp(16))
        }
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        top.addView(TextView(this).apply {
            text = "Recent Links"
            textSize = 15.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(onSurface)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        top.addView(MaterialButton(this, null, androidx.appcompat.R.attr.borderlessButtonStyle).apply {
            text = "Export"
            isAllCaps = false
            textSize = 12f
            setOnClickListener {
                val entries = LinkInterceptorEngine.getHistory()
                if (entries.isEmpty()) {
                    Toast.makeText(this@LinkInterceptorActivity, "No cleaned links to export yet", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
                val text = entries.joinToString("\n\n") { e ->
                    "[${fmt.format(Date(e.timestampMs))}] (${e.verdict.label} · ${e.strippedCount} stripped)\n${e.cleanedUrl}"
                }
                val cm = getSystemService(CLIPBOARD_SERVICE) as? ClipboardManager
                cm?.setPrimaryClip(ClipData.newPlainText("Cleaned Links History", text))
                Toast.makeText(this@LinkInterceptorActivity, "Exported ${entries.size} link(s) to clipboard", Toast.LENGTH_SHORT).show()
            }
        })
        top.addView(MaterialButton(this, null, androidx.appcompat.R.attr.borderlessButtonStyle).apply {
            text = "Clear"
            isAllCaps = false
            textSize = 12f
            setOnClickListener {
                LinkInterceptorEngine.clearHistory()
                renderHistoryList()
            }
        })
        col.addView(top)

        historyContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        col.addView(historyContainer)
        card.addView(col)
        rootCol.addView(card)
    }

    private fun showTargetBrowserPicker() {
        val browsers = LinkInterceptorEngine.getInstalledBrowsers(this)
        val labels = (listOf("Always Ask (Android Chooser)") + browsers.map { "${it.label} (${it.packageName})" }).toTypedArray()
        val values = listOf(LinkInterceptorEngine.TARGET_BROWSER_ASK) + browsers.map { it.packageName }
        val curPkg = LinkInterceptorEngine.getTargetBrowser()
        val curIdx = values.indexOf(curPkg).coerceAtLeast(if (browsers.isNotEmpty() && curPkg.isBlank()) 1 else 0)

        MaterialAlertDialogBuilder(this)
            .setTitle("Forward Clean Links To")
            .setSingleChoiceItems(labels, curIdx) { dlg, which ->
                LinkInterceptorEngine.setTargetBrowser(values[which])
                refreshBrowserLabel()
                dlg.dismiss()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun refreshAllUi() {
        refreshStatusHeader()
        refreshBrowserLabel()
        renderHistoryList()
    }

    private fun refreshStatusHeader() {
        val enabled = LinkInterceptorEngine.isInterceptorEnabled(this)
        enableSwitch.isChecked = enabled
        applyThemedPill(
            statusPillTv,
            if (enabled) "ACTIVE" else "OFF",
            if (enabled) "active" else "inverted"
        )
        val cleaned = LinkInterceptorEngine.getTotalCleanedCount()
        val trackers = LinkInterceptorEngine.getTotalTrackersStripped()
        val blocked = LinkInterceptorEngine.getTotalThreatsBlocked()
        statsTv.text = "$cleaned cleaned · $trackers trackers stripped · $blocked threats blocked"
    }

    private fun refreshBrowserLabel() {
        val pkg = LinkInterceptorEngine.getTargetBrowser()
        val browsers = LinkInterceptorEngine.getInstalledBrowsers(this)
        browserValueTv.text = when {
            pkg == LinkInterceptorEngine.TARGET_BROWSER_ASK -> "Always Ask (Android Chooser)"
            pkg.isNotBlank() -> browsers.firstOrNull { it.packageName == pkg }?.label ?: pkg
            browsers.isNotEmpty() -> "${browsers.first().label} (auto-selected)"
            else -> "System default browser"
        }
    }

    private fun renderHistoryList() {
        historyContainer.removeAllViews()
        val items = LinkInterceptorEngine.getHistory()
        if (items.isEmpty()) {
            historyContainer.addView(TextView(this).apply {
                text = "No links intercepted or inspected yet."
                textSize = 12.5f
                setTextColor(onSurfaceVar)
                setPadding(0, dp(8), 0, dp(4))
            })
            return
        }
        val fmt = SimpleDateFormat("MMM d HH:mm", Locale.US)
        items.take(20).forEach { entry ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), dp(10), dp(12), dp(10))
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dp(16).toFloat()
                    setColor(surfaceLow)
                }
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(8) }
                setOnClickListener {
                    urlInput.setText(entry.originalUrl)
                    runManualInspection(entry.originalUrl)
                }
            }
            val top = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            top.addView(TextView(this).apply {
                text = fmt.format(Date(entry.timestampMs))
                textSize = 11f
                setTextColor(onSurfaceVar)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            val badgeText = if (entry.verdict == LinkInterceptorEngine.LinkVerdict.DANGER) {
                "BLOCKED"
            } else if (entry.strippedCount > 0) {
                "-${entry.strippedCount} TRACKERS"
            } else {
                "CLEAN"
            }
            val badgeStyle = when {
                entry.verdict == LinkInterceptorEngine.LinkVerdict.DANGER -> "inverted"
                entry.strippedCount > 0 -> "tonal"
                else -> "active"
            }
            top.addView(makePill(badgeText, badgeStyle))
            row.addView(top)

            row.addView(TextView(this).apply {
                text = entry.cleanedUrl
                textSize = 12.5f
                maxLines = 2
                setTextColor(onSurface)
                setPadding(0, dp(4), 0, 0)
            })
            historyContainer.addView(row)
        }
    }

    private fun makeSwitchRow(
        title: String,
        subtitle: String,
        checked: Boolean,
        onToggle: (Boolean) -> Unit
    ): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(8), 0, dp(8))
        }
        val textCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                .apply { marginEnd = dp(10) }
        }
        textCol.addView(TextView(this).apply {
            text = title
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(onSurface)
        })
        textCol.addView(TextView(this).apply {
            text = subtitle
            textSize = 12f
            setTextColor(onSurfaceVar)
        })
        val sw = MaterialSwitch(this).apply {
            isChecked = checked
            setOnCheckedChangeListener { _, isChecked -> onToggle(isChecked) }
        }
        row.addView(textCol)
        row.addView(sw)
        return row
    }
}
