package moe.shizuku.manager.lab

import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MenuItem
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.NestedScrollView
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import moe.shizuku.manager.app.AppBarActivity
import java.util.Locale

/**
 * Full-Page Screen X-Ray Result Sheet.
 * Launched instantaneously when any hardware/gesture trigger (Back Tap, Triple Tap, Volume/Power)
 * captures the entire active page over any app.
 */
class XrayResultOverlayActivity : AppBarActivity() {

    companion object {
        const val EXTRA_TRIGGER_LABEL = "trigger_label"
    }

    private lateinit var listContainer: LinearLayout
    private var allItems: List<String> = emptyList()
    private var rawTreeSummary: String = ""
    private var query: String = ""

    private var primaryColor = 0
    private var onPrimaryColor = 0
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
        XrayGestureTriggerService.isOverlayOpen = true

        val res = ShizukuSecretLabEngine.lastXrayResult
        if (res == null || res.extractedTexts.isEmpty()) {
            Toast.makeText(this, "No Screen X-Ray capture available", Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        allItems = res.extractedTexts
        rawTreeSummary = res.rawTreeSummary

        val triggerLabel = intent?.getStringExtra(EXTRA_TRIGGER_LABEL).orEmpty()
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        supportActionBar?.title = "Full-Page Screen X-Ray"
        supportActionBar?.subtitle = buildString {
            append("${allItems.size} items · ${res.pagesScanned} page${if (res.pagesScanned == 1) "" else "s"}")
            if (res.captureEngine.isNotBlank()) append(" · ${res.captureEngine}")
            else if (triggerLabel.isNotBlank()) append(" · via $triggerLabel")
        }

        primaryColor = MaterialColors.getColor(this, androidx.appcompat.R.attr.colorPrimary, 0xFF6B7AE8.toInt())
        onPrimaryColor = MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnPrimary, Color.WHITE)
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
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(10), dp(16), dp(28))
        }
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val nav = insets.getInsets(WindowInsetsCompat.Type.navigationBars())
            v.setPadding(dp(16), dp(10), dp(16), dp(28) + nav.bottom)
            insets
        }

        // Top action bar card
        val headerCard = MaterialCardView(this).apply {
            radius = dp(24).toFloat()
            cardElevation = 0f
            strokeWidth = 0
            setCardBackgroundColor(surfaceLow)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(12) }
        }
        val hCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(14), dp(14), dp(14))
        }
        val sourceLine = buildString {
            when {
                res.sourceUrl.isNotBlank() -> append("Fetched ${res.sourceUrl}")
                res.foregroundPackage.isNotBlank() -> append("Captured from ${res.foregroundPackage}")
            }
            if (isNotEmpty()) append(" · ")
            append("Tap item to copy · Hold to copy & return")
        }
        hCol.addView(TextView(this).apply {
            text = sourceLine
            textSize = 11.5f
            setTextColor(onSurfaceVar)
            setPadding(0, 0, 0, dp(10))
        })

        val searchBox = EditText(this).apply {
            hint = "Filter captured page text…"
            textSize = 13.5f
            setTextColor(onSurface)
            setHintTextColor(onSurfaceVar)
            setSingleLine(true)
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(16).toFloat()
                setColor(surfaceHigh)
            }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) {
                    query = s?.toString().orEmpty()
                    renderItems()
                }
            })
        }
        hCol.addView(searchBox)

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
        }
        btnRow.addView(MaterialButton(this).apply {
            text = "Copy Entire Page"
            isAllCaps = false
            cornerRadius = dp(999)
            textSize = 12.5f
            insetTop = 0; insetBottom = 0
            layoutParams = LinearLayout.LayoutParams(0, dp(40), 1f).apply { marginEnd = dp(8) }
            setOnClickListener {
                copyText("Full-Page Screen X-Ray", allItems.joinToString("\n"))
            }
        })
        btnRow.addView(MaterialButton(this, null, com.google.android.material.R.attr.materialButtonTonalStyle).apply {
            text = "UI Tree"
            isAllCaps = false
            cornerRadius = dp(999)
            textSize = 12.5f
            insetTop = 0; insetBottom = 0
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40))
            setOnClickListener { showTreeDialog() }
        })
        hCol.addView(btnRow)
        headerCard.addView(hCol)
        root.addView(headerCard)

        listContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        root.addView(listContainer)
        scroll.addView(root)
        setContentView(scroll)

        renderItems()
    }

    override fun onDestroy() {
        XrayGestureTriggerService.isOverlayOpen = false
        super.onDestroy()
    }

    private fun renderItems() {
        listContainer.removeAllViews()
        val q = query.trim().lowercase(Locale.ROOT)
        val filtered = if (q.isEmpty()) allItems else allItems.filter { it.lowercase(Locale.ROOT).contains(q) }

        if (filtered.isEmpty()) {
            listContainer.addView(TextView(this).apply {
                text = "No matching text blocks."
                textSize = 13f
                setTextColor(onSurfaceVar)
                setPadding(dp(8), dp(12), dp(8), dp(12))
            })
            return
        }

        filtered.forEachIndexed { idx, text ->
            val card = MaterialCardView(this).apply {
                radius = dp(18).toFloat()
                cardElevation = 0f
                strokeWidth = dp(1)
                strokeColor = ColorUtils.setAlphaComponent(primaryColor, 38)
                setCardBackgroundColor(surfaceHigh)
                isClickable = true
                isFocusable = true
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(8) }
                setOnClickListener { v ->
                    v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    copyText("Screen X-Ray", text)
                }
                setOnLongClickListener { v ->
                    v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                    copyText("Screen X-Ray", text)
                    finish()
                    true
                }
            }
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(14), dp(12), dp(14), dp(12))
            }
            row.addView(TextView(this).apply {
                this.text = "${idx + 1}"
                textSize = 10.5f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(onContainerColor)
                gravity = Gravity.CENTER
                setPadding(dp(7), dp(3), dp(7), dp(3))
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = 999f
                    setColor(containerColor)
                }
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = dp(10) }
            })
            row.addView(TextView(this).apply {
                this.text = text
                textSize = 13.5f
                setTextColor(onSurface)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            card.addView(row)
            listContainer.addView(card)
        }
    }

    private fun showTreeDialog() {
        val tv = TextView(this).apply {
            text = rawTreeSummary
            textSize = 11f
            typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
            setPadding(dp(18), dp(12), dp(18), dp(12))
        }
        val sc = ScrollView(this).apply { addView(tv) }
        MaterialAlertDialogBuilder(this)
            .setTitle("Full-Page UI Tree")
            .setView(sc)
            .setPositiveButton(android.R.string.ok, null)
            .setNeutralButton("Copy") { _, _ -> copyText("Full-Page UI Tree", rawTreeSummary) }
            .show()
    }

    private fun copyText(label: String, text: String) {
        val cm = getSystemService(CLIPBOARD_SERVICE) as? ClipboardManager
        cm?.setPrimaryClip(ClipData.newPlainText(label, text))
        Toast.makeText(this, "Copied to clipboard", Toast.LENGTH_SHORT).show()
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == android.R.id.home) {
            finish()
            return true
        }
        return super.onOptionsItemSelected(item)
    }
}
