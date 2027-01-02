package moe.shizuku.manager.plugins.clipboard

import android.content.BroadcastReceiver
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.NestedScrollView
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import moe.shizuku.manager.app.AppBarActivity
import moe.shizuku.manager.utils.ShizukuShell
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Shizuku Clipboard Guardian Plugin UI:
 * - Masked live clipboard preview + 1-tap instant Wipe Now + live countdown badge
 * - Auto-wipe timer chips, Sensitive-Only mode, URL tracker auto-scrub, Encrypted Quick-Vault toggle
 * - Privileged Shizuku `READ_CLIPBOARD` AppOps per-app lockdown (auto-preserving keyboards)
 * - Encrypted Quick-Vault viewer with instant copy & delete
 */
class ClipboardGuardianActivity : AppBarActivity() {

    private lateinit var rootCol: LinearLayout
    private lateinit var statusPillTv: TextView
    private lateinit var statsTv: TextView
    private lateinit var clipCategoryPill: TextView
    private lateinit var clipPreviewTv: TextView
    private lateinit var revealBtn: MaterialButton
    private lateinit var guardianSwitch: MaterialSwitch
    private lateinit var appListContainer: LinearLayout
    private lateinit var appAccessSubtitleTv: TextView
    private lateinit var vaultContainer: LinearLayout
    private lateinit var alertsContainer: LinearLayout
    private lateinit var historyStripRow: LinearLayout
    private lateinit var historyCountPill: TextView
    private lateinit var alertsCountPill: TextView

    private val historyUpdateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            renderHistoryStrip()
            renderAlertsList()
            renderVaultList()
            refreshHeroAndPreview()
        }
    }

    private var revealSensitive = false
    private var appSearchQuery = ""
    private var appListExpanded = false
    private var loadedApps: List<ClipboardGuardianEngine.AppClipAccess> = emptyList()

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
        supportActionBar?.title = "Clipboard Guardian"
        supportActionBar?.subtitle = "Auto-wipe secrets & block clipboard snooping"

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
        buildClipboardHistoryStripCard()
        buildPeepAlertsCard()
        buildRulesCard()
        buildAppOpsLockCard()
        buildVaultCard()

        refreshHeroAndPreview()
        renderHistoryStrip()
        renderAlertsList()
        renderVaultList()
        loadAppsClipboardAccess()

        // Live countdown ticker + auto-fetch clipboard while screen is open
        lifecycleScope.launch {
            while (isActive) {
                if (ClipboardGuardianEngine.autoFetchCurrentClipboard(this@ClipboardGuardianActivity)) {
                    renderHistoryStrip()
                }
                refreshHeroAndPreview()
                delay(1000L)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        val filter = IntentFilter(ClipboardGuardianEngine.ACTION_HISTORY_UPDATED)
        ContextCompat.registerReceiver(
            this,
            historyUpdateReceiver,
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
    }

    override fun onStop() {
        super.onStop()
        runCatching { unregisterReceiver(historyUpdateReceiver) }
    }

    override fun onResume() {
        super.onResume()
        if (moe.shizuku.manager.app.AppExperienceController.isEffectiveStandardMode()) {
            finish()
            return
        }
        ClipboardGuardianEngine.autoFetchCurrentClipboard(this)
        refreshHeroAndPreview()
        renderHistoryStrip()
        loadAppsClipboardAccess()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // Android 10+ grants clipboard read access once activity window has focus
        if (hasFocus) {
            ClipboardGuardianEngine.autoFetchCurrentClipboard(this)
            refreshHeroAndPreview()
            renderHistoryStrip()
            renderVaultList()
        }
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

    /**
     * Theme-matched status pill with inverted polarity:
     * - active / allowed: solid primaryColor fill with onPrimaryColor text
     * - inverted (not active / blocked): onPrimaryColor fill with primaryColor text & border
     * - tonal (neutral/countdown/info): containerColor fill with onContainerColor text
     */
    private fun applyThemedPill(view: TextView, text: String, style: String) {
        view.text = text
        view.textSize = 10.5f
        view.typeface = Typeface.DEFAULT_BOLD
        view.maxLines = 1
        view.isSingleLine = true
        view.setPadding(dp(10), dp(4), dp(10), dp(4))
        view.layoutParams = (view.layoutParams as? LinearLayout.LayoutParams ?: LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )).apply {
            width = ViewGroup.LayoutParams.WRAP_CONTENT
            height = ViewGroup.LayoutParams.WRAP_CONTENT
        }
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
            text = "Shizuku Clipboard Guardian"
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(onSurface)
        })
        statsTv = TextView(this).apply {
            textSize = 12f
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
            setPadding(0, dp(12), 0, dp(10))
        }
        toggleRow.addView(TextView(this).apply {
            text = "Live Clipboard & Snoop Guard"
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(onSurface)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        guardianSwitch = MaterialSwitch(this).apply {
            isChecked = ClipboardGuardianService.isRunning || ClipboardGuardianEngine.isGuardianEnabled()
            setOnCheckedChangeListener { _, checked ->
                if (checked) {
                    ClipboardGuardianService.start(this@ClipboardGuardianActivity)
                    Toast.makeText(this@ClipboardGuardianActivity, "Clipboard Guardian active", Toast.LENGTH_SHORT).show()
                } else {
                    ClipboardGuardianService.stop(this@ClipboardGuardianActivity)
                    Toast.makeText(this@ClipboardGuardianActivity, "Clipboard Guardian stopped", Toast.LENGTH_SHORT).show()
                }
                refreshHeroAndPreview()
            }
        }
        toggleRow.addView(guardianSwitch)
        col.addView(toggleRow)

        // Live current clipboard preview box
        val previewBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(18).toFloat()
                setColor(surfaceHigh)
            }
        }
        val previewHead = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        previewHead.addView(TextView(this).apply {
            text = "Current Clipboard"
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(onSurfaceVar)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        clipCategoryPill = makePill("EMPTY", "tonal")
        previewHead.addView(clipCategoryPill)
        previewBox.addView(previewHead)

        clipPreviewTv = TextView(this).apply {
            textSize = 13.5f
            setTextColor(onSurface)
            maxLines = 3
            setPadding(0, dp(6), 0, dp(10))
        }
        previewBox.addView(clipPreviewTv)

        val btnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        btnRow.addView(MaterialButton(this).apply {
            text = "Wipe Now"
            isAllCaps = false
            cornerRadius = dp(999)
            textSize = 12.5f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            insetTop = 0; insetBottom = 0
            backgroundTintList = ColorStateList.valueOf(primaryColor)
            setTextColor(onPrimaryColor)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(8)
            }
            minHeight = dp(40)
            setOnClickListener {
                ClipboardGuardianEngine.wipeClipboardNow(this@ClipboardGuardianActivity)
                ClipboardGuardianEngine.recordWipe(wasSensitive = false)
                revealSensitive = false
                refreshHeroAndPreview()
                Toast.makeText(this@ClipboardGuardianActivity, "Clipboard wiped cleanly", Toast.LENGTH_SHORT).show()
            }
        })
        revealBtn = MaterialButton(this).apply {
            text = "Reveal"
            isAllCaps = false
            cornerRadius = dp(999)
            textSize = 12.5f
            maxLines = 1
            insetTop = 0; insetBottom = 0
            backgroundTintList = ColorStateList.valueOf(containerColor)
            setTextColor(onContainerColor)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            minHeight = dp(40)
            setOnClickListener {
                revealSensitive = !revealSensitive
                text = if (revealSensitive) "Mask" else "Reveal"
                refreshHeroAndPreview()
                renderHistoryStrip()
            }
        }
        btnRow.addView(revealBtn)
        previewBox.addView(btnRow)
        col.addView(previewBox)

        card.addView(col)
        rootCol.addView(card)
    }

    private fun buildClipboardHistoryStripCard() {
        val card = makeCard(26)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(16), 0, dp(16))
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), 0, dp(12), 0)
        }
        val titleLine = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        titleLine.addView(TextView(this).apply {
            text = "Clipboard History"
            textSize = 15.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(onSurface)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(
                0,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                1f
            ).apply { marginEnd = dp(8) }
        })
        historyCountPill = makePill("0 SAVED", "tonal")
        titleLine.addView(historyCountPill)
        header.addView(titleLine)

        val subAndActions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(4), 0, 0)
        }
        subAndActions.addView(TextView(this).apply {
            val encLabel = if (ClipboardGuardianEngine.isVaultEncryptedHardwareBacked()) "AES-256 GCM" else "Local Enc"
            text = "Auto-saved & encrypted ($encLabel) until wiped · Tap to copy · Hold for time"
            textSize = 11.5f
            setTextColor(onSurfaceVar)
            layoutParams = LinearLayout.LayoutParams(
                0,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                1f
            ).apply { marginEnd = dp(6) }
        })

        subAndActions.addView(MaterialButton(this, null, androidx.appcompat.R.attr.borderlessButtonStyle).apply {
            text = "Export"
            isAllCaps = false
            textSize = 12f
            minWidth = 0
            minimumWidth = 0
            setPadding(dp(8), 0, dp(8), 0)
            setOnClickListener {
                val entries = ClipboardGuardianEngine.getHistoryEntries()
                if (entries.isEmpty()) {
                    Toast.makeText(this@ClipboardGuardianActivity, "Nothing to export yet", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())
                val dump = entries.joinToString("\n\n") { e ->
                    "[${fmt.format(Date(e.timestampMs))}] (${e.category.label})\n${e.text}"
                }
                ClipboardGuardianEngine.copyToClipboard(this@ClipboardGuardianActivity, dump, markSensitive = false)
                Toast.makeText(this@ClipboardGuardianActivity, "Exported ${entries.size} entry(s) to clipboard", Toast.LENGTH_SHORT).show()
            }
        })
        subAndActions.addView(MaterialButton(this, null, androidx.appcompat.R.attr.borderlessButtonStyle).apply {
            text = "Clear"
            isAllCaps = false
            textSize = 12f
            minWidth = 0
            minimumWidth = 0
            setPadding(dp(8), 0, dp(8), 0)
            setOnClickListener {
                ClipboardGuardianEngine.clearHistoryLog()
                renderHistoryStrip()
                Toast.makeText(this@ClipboardGuardianActivity, "Clipboard history cleared", Toast.LENGTH_SHORT).show()
            }
        })
        header.addView(subAndActions)
        col.addView(header)

        val hScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            clipToPadding = false
            setPadding(dp(16), dp(12), dp(16), dp(2))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        historyStripRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        hScroll.addView(historyStripRow)
        col.addView(hScroll)

        card.addView(col)
        rootCol.addView(card)
    }

    private fun renderHistoryStrip() {
        if (!::historyStripRow.isInitialized) return
        historyStripRow.removeAllViews()
        val entries = ClipboardGuardianEngine.getHistoryEntries()
        applyThemedPill(
            historyCountPill,
            "${entries.size} SAVED",
            if (entries.isNotEmpty()) "active" else "tonal"
        )

        if (entries.isEmpty()) {
            val emptyCard = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16), dp(14), dp(16), dp(14))
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dp(18).toFloat()
                    setColor(surfaceLow)
                }
                layoutParams = LinearLayout.LayoutParams(dp(260), ViewGroup.LayoutParams.WRAP_CONTENT)
            }
            emptyCard.addView(TextView(this).apply {
                text = "No clipboard copies logged yet"
                textSize = 13f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(onSurface)
            })
            emptyCard.addView(TextView(this).apply {
                text = "Copy anything anywhere — it auto-saves here for 1-tap copy & hold-to-inspect timestamps."
                textSize = 11.5f
                setTextColor(onSurfaceVar)
                setPadding(0, dp(4), 0, 0)
            })
            historyStripRow.addView(emptyCard)
            return
        }

        val timeFmt = SimpleDateFormat("HH:mm", Locale.getDefault())
        val dateFmt = SimpleDateFormat("dd MMM", Locale.getDefault())
        val fullDateTimeFmt = SimpleDateFormat("EEEE, dd MMM yyyy · HH:mm:ss", Locale.getDefault())

        entries.forEachIndexed { index, entry ->
            val tile = MaterialCardView(this).apply {
                radius = dp(20).toFloat()
                cardElevation = 0f
                strokeWidth = dp(1)
                strokeColor = ColorUtils.setAlphaComponent(primaryColor, if (index == 0) 140 else 45)
                setCardBackgroundColor(surfaceLow)
                isClickable = true
                isFocusable = true
                layoutParams = LinearLayout.LayoutParams(dp(184), dp(122)).apply {
                    marginEnd = dp(10)
                }
                setOnClickListener { view ->
                    view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    ClipboardGuardianEngine.copyToClipboard(
                        this@ClipboardGuardianActivity,
                        entry.text,
                        markSensitive = entry.category.isSensitive
                    )
                    refreshHeroAndPreview()
                    Toast.makeText(
                        this@ClipboardGuardianActivity,
                        "Copied to clipboard",
                        Toast.LENGTH_SHORT
                    ).show()
                }
                setOnLongClickListener { view ->
                    view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                    val stamp = fullDateTimeFmt.format(Date(entry.timestampMs))
                    val dialogBody = LinearLayout(this@ClipboardGuardianActivity).apply {
                        orientation = LinearLayout.VERTICAL
                        setPadding(dp(22), dp(12), dp(22), dp(4))
                    }
                    dialogBody.addView(TextView(this@ClipboardGuardianActivity).apply {
                        text = "Logged: $stamp\nLength: ${entry.text.length} chars · Type: ${entry.category.label}"
                        textSize = 12f
                        typeface = Typeface.DEFAULT_BOLD
                        setTextColor(primaryLight)
                        setPadding(0, 0, 0, dp(10))
                    })
                    val textScroll = ScrollView(this@ClipboardGuardianActivity).apply {
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        )
                    }
                    textScroll.addView(TextView(this@ClipboardGuardianActivity).apply {
                        text = entry.text
                        textSize = 13.5f
                        setTextColor(onSurface)
                        setTextIsSelectable(true)
                        setPadding(dp(12), dp(10), dp(12), dp(10))
                        background = GradientDrawable().apply {
                            shape = GradientDrawable.RECTANGLE
                            cornerRadius = dp(14).toFloat()
                            setColor(surfaceHigh)
                        }
                    })
                    dialogBody.addView(textScroll)

                    MaterialAlertDialogBuilder(this@ClipboardGuardianActivity)
                        .setTitle("Clipboard Log Entry")
                        .setView(dialogBody)
                        .setPositiveButton("Copy") { _, _ ->
                            ClipboardGuardianEngine.copyToClipboard(
                                this@ClipboardGuardianActivity,
                                entry.text,
                                markSensitive = entry.category.isSensitive
                            )
                            refreshHeroAndPreview()
                            Toast.makeText(
                                this@ClipboardGuardianActivity,
                                "Copied to clipboard",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                        .setNeutralButton("Delete") { _, _ ->
                            ClipboardGuardianEngine.deleteHistoryEntry(entry.id)
                            renderHistoryStrip()
                            Toast.makeText(
                                this@ClipboardGuardianActivity,
                                "Removed from history",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                        .setNegativeButton("Close", null)
                        .show()
                    true
                }
            }

            val tileCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), dp(10), dp(12), dp(10))
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            }

            val topMeta = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val catBadge = TextView(this).apply {
                text = entry.category.label.uppercase(Locale.ROOT)
                textSize = 9.5f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(if (entry.category.isSensitive) primaryColor else onPrimaryColor)
                setPadding(dp(7), dp(2), dp(7), dp(2))
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = 999f
                    if (entry.category.isSensitive) {
                        setColor(onPrimaryColor)
                        setStroke(dp(1), ColorUtils.setAlphaComponent(primaryColor, 170))
                    } else {
                        setColor(primaryColor)
                    }
                }
            }
            topMeta.addView(catBadge)
            topMeta.addView(View(this).apply {
                layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
            })
            topMeta.addView(TextView(this).apply {
                text = timeFmt.format(Date(entry.timestampMs))
                textSize = 10.5f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(onSurfaceVar)
            })
            tileCol.addView(topMeta)

            val previewStr = if (entry.category.isSensitive && !revealSensitive) {
                ClipboardGuardianEngine.maskPreview(entry.text, entry.category)
            } else {
                entry.text.replace('\n', ' ').trim()
            }
            tileCol.addView(TextView(this).apply {
                text = previewStr
                textSize = 12.5f
                setTextColor(onSurface)
                maxLines = 3
                ellipsize = TextUtils.TruncateAt.END
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    0,
                    1f
                ).apply { topMargin = dp(6) }
            })

            tileCol.addView(TextView(this).apply {
                text = "${dateFmt.format(Date(entry.timestampMs))} · Tap copy · Hold log"
                textSize = 10f
                setTextColor(onSurfaceVar)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0, dp(4), 0, 0)
            })

            tile.addView(tileCol)
            historyStripRow.addView(tile)
        }
    }

    private fun buildPeepAlertsCard() {
        val card = makeCard(26)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(16), dp(18), dp(14))
        }
        val hdr = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val titleLine = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        titleLine.addView(TextView(this).apply {
            text = "Paste & Snoop Alerts"
            textSize = 15.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(onSurface)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = dp(8) }
        })
        alertsCountPill = makePill("0 BLOCKED", "tonal")
        titleLine.addView(alertsCountPill)
        titleCol.addView(titleLine)
        titleCol.addView(TextView(this).apply {
            text = "Blocks background peeping-toms automatically · Direct pastes & Link to Windows preserved"
            textSize = 11.5f
            setTextColor(onSurfaceVar)
            setPadding(0, dp(3), 0, 0)
        })
        hdr.addView(titleCol)
        hdr.addView(MaterialButton(this, null, androidx.appcompat.R.attr.borderlessButtonStyle).apply {
            text = "Clear"
            isAllCaps = false
            textSize = 12f
            setOnClickListener {
                ClipboardGuardianEngine.clearPasteAlerts()
                renderAlertsList()
                Toast.makeText(this@ClipboardGuardianActivity, "Alert log cleared", Toast.LENGTH_SHORT).show()
            }
        })
        col.addView(hdr)

        alertsContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(8), 0, 0)
        }
        col.addView(alertsContainer)
        card.addView(col)
        rootCol.addView(card)
    }

    private fun renderAlertsList() {
        if (!::alertsContainer.isInitialized) return
        alertsContainer.removeAllViews()
        val alerts = ClipboardGuardianEngine.getPasteAlerts()
        val blockedCount = ClipboardGuardianEngine.getSnoopsBlockedCount()
        applyThemedPill(
            alertsCountPill,
            "$blockedCount BLOCKED",
            if (blockedCount > 0) "inverted" else "active"
        )
        if (alerts.isEmpty()) {
            alertsContainer.addView(TextView(this).apply {
                text = if (ShizukuShell.isAvailable()) {
                    "No clipboard snoops or paste alerts yet."
                } else {
                    "Start Shizuku to enable real-time peeping-tom blocking & paste alerts."
                }
                textSize = 12f
                setTextColor(onSurfaceVar)
                setPadding(0, dp(4), 0, dp(2))
            })
            return
        }
        val fmt = SimpleDateFormat("MMM d HH:mm:ss", Locale.getDefault())
        alerts.take(12).forEach { ev ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), dp(9), dp(12), dp(9))
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dp(16).toFloat()
                    setColor(surfaceLow)
                }
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(6) }
            }
            val textCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    .apply { marginEnd = dp(8) }
            }
            textCol.addView(TextView(this).apply {
                text = ev.appLabel
                textSize = 13f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(onSurface)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            })
            textCol.addView(TextView(this).apply {
                val kind = if (ev.blocked) "Blocked background read (${ev.procState})" else "Direct foreground paste"
                text = "$kind · ${fmt.format(Date(ev.timestampMs))}"
                textSize = 11f
                setTextColor(onSurfaceVar)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            })
            row.addView(textCol)
            row.addView(makePill(if (ev.blocked) "BLOCKED" else "PASTED", if (ev.blocked) "inverted" else "active").apply {
                setOnClickListener {
                    lifecycleScope.launch {
                        val (ok, msg) = ClipboardGuardianEngine.setAppClipboardMode(ev.packageName, !ev.blocked)
                        Toast.makeText(this@ClipboardGuardianActivity, msg, Toast.LENGTH_SHORT).show()
                        if (ok) loadAppsClipboardAccess()
                    }
                }
            })
            alertsContainer.addView(row)
        }
    }

    private fun buildRulesCard() {
        val card = makeCard(26)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(16), dp(18), dp(12))
        }
        col.addView(TextView(this).apply {
            text = "Protection & Snoop Rules"
            textSize = 15.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(onSurface)
        })

        col.addView(makeSwitchRow(
            "Protect Without Wiping Clipboard",
            "Keep your clipboard intact while auto-saving an encrypted log until you wipe it manually",
            ClipboardGuardianEngine.isProtectWithoutWiping()
        ) { noWipe ->
            ClipboardGuardianEngine.setAutoWipeSeconds(if (noWipe) 0 else 30)
            refreshHeroAndPreview()
        })

        col.addView(makeSwitchRow(
            "Block & Alert Peeping Toms",
            "Instantly block background apps that attempt to read your clipboard and notify you",
            ClipboardGuardianEngine.isPeepGuardEnabled()
        ) { ClipboardGuardianEngine.setPeepGuardEnabled(it) })

        col.addView(makeSwitchRow(
            "Alert on Direct Pastes",
            "Log and notify when foreground apps read your clipboard (direct & suggested pastes stay allowed)",
            ClipboardGuardianEngine.isAlertOnDirectPaste()
        ) { ClipboardGuardianEngine.setAlertOnDirectPaste(it) })

        col.addView(makeSwitchRow(
            "Preserve Link to Windows & Linked Clipboards",
            "Never block Microsoft Phone Link, Samsung Flow/Continuity, Gboard, autofill, or KDE Connect sync",
            ClipboardGuardianEngine.isPreserveLinkedClipboards()
        ) { ClipboardGuardianEngine.setPreserveLinkedClipboards(it) })

        col.addView(TextView(this).apply {
            text = "Optional auto-wipe timer:"
            textSize = 12f
            setTextColor(onSurfaceVar)
            setPadding(0, dp(8), 0, dp(6))
        })

        val chipGroup = ChipGroup(this).apply {
            isSingleSelection = true
            isSelectionRequired = true
            chipSpacingHorizontal = dp(6)
            setPadding(0, 0, 0, dp(8))
        }
        val currentSec = ClipboardGuardianEngine.getAutoWipeSeconds()
        ClipboardGuardianEngine.WIPE_DELAY_OPTIONS.forEach { (sec, label) ->
            val chip = Chip(this).apply {
                text = label
                isCheckable = true
                isChecked = sec == currentSec
                chipCornerRadius = dp(999).toFloat()
                chipStrokeWidth = 0f
                setEnsureMinTouchTargetSize(false)
                chipMinHeight = dp(34).toFloat()
                textSize = 12f
                chipBackgroundColor = ColorStateList(
                    arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                    intArrayOf(containerColor, surfaceLow)
                )
                setTextColor(
                    ColorStateList(
                        arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                        intArrayOf(onContainerColor, onSurfaceVar)
                    )
                )
                setOnClickListener {
                    ClipboardGuardianEngine.setAutoWipeSeconds(sec)
                    Toast.makeText(
                        this@ClipboardGuardianActivity,
                        if (sec == 0) "Auto-wipe timer turned off" else "Clipboard will auto-wipe after $label",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
            chipGroup.addView(chip)
        }
        col.addView(chipGroup)

        col.addView(makeSwitchRow(
            "Only Auto-Wipe Sensitive Clips",
            "Auto-clear OTPs, passwords, API tokens, cards, and crypto keys while leaving normal notes untouched",
            ClipboardGuardianEngine.isSensitiveOnlyWipe()
        ) { ClipboardGuardianEngine.setSensitiveOnlyWipe(it) })

        col.addView(makeSwitchRow(
            "Auto-Scrub Tracking URLs on Copy",
            "Automatically strip utm_, fbclid, igshid, and affiliate trackers whenever you copy a link",
            ClipboardGuardianEngine.isAutoScrubUrls()
        ) { ClipboardGuardianEngine.setAutoScrubUrls(it) })

        col.addView(makeSwitchRow(
            "Encrypted Local Quick-Vault",
            "Keep non-sensitive recent clips encrypted with Android Keystore AES-GCM (secrets are never saved)",
            ClipboardGuardianEngine.isVaultEnabled()
        ) { enabled ->
            ClipboardGuardianEngine.setVaultEnabled(enabled)
            if (!enabled) ClipboardGuardianEngine.clearVault()
            renderVaultList()
        })

        card.addView(col)
        rootCol.addView(card)
    }

    private fun buildAppOpsLockCard() {
        val card = makeCard(26)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(16), dp(18), dp(16))
        }
        col.addView(TextView(this).apply {
            text = "Background App Clipboard Lock"
            textSize = 15.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(onSurface)
        })
        appAccessSubtitleTv = TextView(this).apply {
            text = if (ShizukuShell.isAvailable()) {
                "Enforce READ_CLIPBOARD ignore via Shizuku so background apps cannot silently read your clipboard."
            } else {
                "Start Shizuku to enforce per-app READ_CLIPBOARD AppOps lockdowns."
            }
            textSize = 12f
            setTextColor(onSurfaceVar)
            setPadding(0, dp(4), 0, dp(10))
        }
        col.addView(appAccessSubtitleTv)

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { bottomMargin = dp(10) }
        }
        btnRow.addView(MaterialButton(this).apply {
            text = "Lock Apps"
            isAllCaps = false
            cornerRadius = dp(999)
            textSize = 12.5f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            insetTop = 0; insetBottom = 0
            backgroundTintList = ColorStateList.valueOf(primaryColor)
            setTextColor(onPrimaryColor)
            minHeight = dp(40)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(8)
            }
            setOnClickListener {
                lifecycleScope.launch {
                    val (_, msg) = ClipboardGuardianEngine.lockAllBackgroundUserApps(applicationContext)
                    Toast.makeText(this@ClipboardGuardianActivity, msg, Toast.LENGTH_LONG).show()
                    loadAppsClipboardAccess()
                }
            }
        })
        btnRow.addView(MaterialButton(this).apply {
            text = "Restore"
            isAllCaps = false
            cornerRadius = dp(999)
            textSize = 12.5f
            maxLines = 1
            insetTop = 0; insetBottom = 0
            backgroundTintList = ColorStateList.valueOf(containerColor)
            setTextColor(onContainerColor)
            minHeight = dp(40)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            setOnClickListener {
                lifecycleScope.launch {
                    val (_, msg) = ClipboardGuardianEngine.restoreAllClipboardDefaults(applicationContext)
                    Toast.makeText(this@ClipboardGuardianActivity, msg, Toast.LENGTH_LONG).show()
                    loadAppsClipboardAccess()
                }
            }
        })
        col.addView(btnRow)

        val searchBox = EditText(this).apply {
            hint = "Filter installed apps…"
            textSize = 13f
            setTextColor(onSurface)
            setHintTextColor(onSurfaceVar)
            setSingleLine(true)
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(16).toFloat()
                setColor(surfaceLow)
            }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) {
                    appSearchQuery = s?.toString().orEmpty()
                    renderAppList()
                }
            })
        }
        col.addView(searchBox)

        appListContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(8), 0, 0)
        }
        col.addView(appListContainer)
        card.addView(col)
        rootCol.addView(card)
    }

    private fun buildVaultCard() {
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
            text = "Encrypted Quick-Vault"
            textSize = 15.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(onSurface)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        top.addView(MaterialButton(this, null, androidx.appcompat.R.attr.borderlessButtonStyle).apply {
            text = "Wipe Vault"
            isAllCaps = false
            textSize = 12f
            setOnClickListener {
                ClipboardGuardianEngine.clearVault()
                renderVaultList()
                Toast.makeText(this@ClipboardGuardianActivity, "Quick-Vault wiped", Toast.LENGTH_SHORT).show()
            }
        })
        col.addView(top)

        vaultContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        col.addView(vaultContainer)
        card.addView(col)
        rootCol.addView(card)
    }

    private fun refreshHeroAndPreview() {
        val active = ClipboardGuardianService.isRunning || ClipboardGuardianEngine.isGuardianEnabled()
        if (guardianSwitch.isChecked != active) {
            guardianSwitch.isChecked = active
        }
        val remSec = ((ClipboardGuardianEngine.pendingWipeAtMs - System.currentTimeMillis()) / 1000L).coerceAtLeast(0L)
        when {
            active && remSec > 0L -> applyThemedPill(statusPillTv, "WIPE ${remSec}s", "tonal")
            active -> applyThemedPill(statusPillTv, "ACTIVE", "active")
            else -> applyThemedPill(statusPillTv, "OFF", "inverted")
        }

        val wiped = ClipboardGuardianEngine.getWipedCount()
        val snoopsBlocked = ClipboardGuardianEngine.getSnoopsBlockedCount()
        val scrubbed = ClipboardGuardianEngine.getUrlsScrubbedCount()
        val blockedApps = loadedApps.count { it.mode == "ignore" || it.mode == "deny" }
        val modeLabel = if (ClipboardGuardianEngine.isProtectWithoutWiping()) "No-Wipe" else "${ClipboardGuardianEngine.getAutoWipeSeconds()}s wipe"
        statsTv.text = "$modeLabel · $snoopsBlocked snoops blocked · $wiped wiped · $scrubbed URLs · $blockedApps locked"

        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        val clip = runCatching { cm?.primaryClip }.getOrNull()
        val text = if (clip != null && clip.itemCount > 0) {
            runCatching { clip.getItemAt(0)?.coerceToText(this)?.toString().orEmpty() }.getOrDefault("")
        } else ""

        if (text.isBlank()) {
            applyThemedPill(clipCategoryPill, "EMPTY", "inverted")
            clipPreviewTv.text = "Clipboard is clean and empty."
            revealBtn.visibility = View.GONE
        } else {
            val cat = ClipboardGuardianEngine.classifyClip(text, clip?.description)
            applyThemedPill(
                clipCategoryPill,
                cat.label.uppercase(Locale.ROOT),
                if (cat.isSensitive) "inverted" else "active"
            )
            clipPreviewTv.text = if (cat.isSensitive && !revealSensitive) {
                ClipboardGuardianEngine.maskPreview(text, cat)
            } else {
                text.take(180)
            }
            revealBtn.visibility = if (cat.isSensitive) View.VISIBLE else View.GONE
        }
    }

    private fun loadAppsClipboardAccess() {
        lifecycleScope.launch {
            loadedApps = ClipboardGuardianEngine.loadUserAppsClipboardAccess(applicationContext)
            renderAppList()
            refreshHeroAndPreview()
        }
    }

    private fun renderAppList() {
        appListContainer.removeAllViews()
        val q = appSearchQuery.trim().lowercase(Locale.ROOT)
        val filtered = loadedApps.filter {
            q.isEmpty() || it.appLabel.lowercase(Locale.ROOT).contains(q) || it.packageName.lowercase(Locale.ROOT).contains(q)
        }
        val blockedCount = loadedApps.count { it.mode == "ignore" || it.mode == "deny" }
        appAccessSubtitleTv.text = if (ShizukuShell.isAvailable()) {
            "$blockedCount of ${loadedApps.size} user apps currently blocked from reading clipboard · Tap any app to toggle"
        } else {
            "Start Shizuku to enforce per-app READ_CLIPBOARD AppOps lockdowns."
        }

        if (filtered.isEmpty()) {
            appListContainer.addView(TextView(this).apply {
                text = "No matching installed apps."
                textSize = 12f
                setTextColor(onSurfaceVar)
                setPadding(0, dp(6), 0, dp(4))
            })
            return
        }

        val visibleList = if (q.isNotEmpty() || appListExpanded) filtered.take(25) else filtered.take(3)
        visibleList.forEach { app ->
            val isBlocked = app.mode == "ignore" || app.mode == "deny"
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), dp(10), dp(12), dp(10))
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dp(16).toFloat()
                    setColor(surfaceLow)
                }
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(6) }
                setOnClickListener {
                    lifecycleScope.launch {
                        val (ok, msg) = ClipboardGuardianEngine.setAppClipboardMode(app.packageName, !isBlocked)
                        Toast.makeText(this@ClipboardGuardianActivity, msg, Toast.LENGTH_SHORT).show()
                        if (ok) loadAppsClipboardAccess()
                    }
                }
            }
            val textCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    .apply { marginEnd = dp(8) }
            }
            textCol.addView(TextView(this).apply {
                text = app.appLabel
                textSize = 13.5f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(onSurface)
                maxLines = 1
            })
            textCol.addView(TextView(this).apply {
                text = app.packageName
                textSize = 11f
                setTextColor(onSurfaceVar)
                maxLines = 1
            })
            row.addView(textCol)

            val pillText = when {
                isBlocked -> "BLOCKED"
                app.isLinked -> "LINKED"
                app.isIme -> "KEYBOARD"
                else -> "ALLOWED"
            }
            val pillStyle = when {
                isBlocked -> "inverted"
                app.isLinked || app.isIme -> "tonal"
                else -> "active"
            }
            row.addView(makePill(pillText, pillStyle))
            appListContainer.addView(row)
        }

        if (q.isEmpty() && filtered.size > 3) {
            val remaining = (filtered.size - 3).coerceAtMost(22)
            appListContainer.addView(MaterialButton(this, null, androidx.appcompat.R.attr.borderlessButtonStyle).apply {
                text = if (appListExpanded) "Collapse apps" else "Show $remaining more apps"
                isAllCaps = false
                textSize = 12.5f
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(4) }
                setOnClickListener {
                    appListExpanded = !appListExpanded
                    android.transition.TransitionManager.beginDelayedTransition(appListContainer)
                    renderAppList()
                }
            })
        }

        if (appListExpanded && filtered.size > 25) {
            appListContainer.addView(TextView(this).apply {
                text = "Showing 25 of ${filtered.size} apps — use search above to find others."
                textSize = 11.5f
                setTextColor(onSurfaceVar)
                setPadding(dp(4), dp(8), dp(4), 0)
            })
        }
    }

    private fun renderVaultList() {
        vaultContainer.removeAllViews()
        if (!ClipboardGuardianEngine.isVaultEnabled()) {
            vaultContainer.addView(TextView(this).apply {
                text = "Encrypted Quick-Vault is turned off."
                textSize = 12.5f
                setTextColor(onSurfaceVar)
                setPadding(0, dp(6), 0, dp(4))
            })
            return
        }
        val items = ClipboardGuardianEngine.getVaultEntries()
        if (items.isEmpty()) {
            vaultContainer.addView(TextView(this).apply {
                text = "No recent clips saved yet. Non-sensitive clips appear here when Clipboard Guardian is active."
                textSize = 12.5f
                setTextColor(onSurfaceVar)
                setPadding(0, dp(6), 0, dp(4))
            })
            return
        }
        val fmt = SimpleDateFormat("MMM d HH:mm", Locale.US)
        items.forEach { entry ->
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
            }
            val head = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            head.addView(TextView(this).apply {
                text = fmt.format(Date(entry.timestampMs))
                textSize = 11f
                setTextColor(onSurfaceVar)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            head.addView(makePill(entry.category.label.uppercase(Locale.ROOT), "tonal"))
            row.addView(head)

            row.addView(TextView(this).apply {
                text = entry.text.take(200)
                textSize = 13f
                setTextColor(onSurface)
                maxLines = 3
                setPadding(0, dp(5), 0, dp(8))
            })

            val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            actions.addView(MaterialButton(this).apply {
                text = "Copy"
                isAllCaps = false
                cornerRadius = dp(999)
                textSize = 11.5f
                insetTop = 0; insetBottom = 0
                backgroundTintList = ColorStateList.valueOf(containerColor)
                setTextColor(onContainerColor)
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(34)).apply { marginEnd = dp(8) }
                setOnClickListener {
                    ClipboardGuardianEngine.copyToClipboard(this@ClipboardGuardianActivity, entry.text)
                    Toast.makeText(this@ClipboardGuardianActivity, "Copied from Quick-Vault", Toast.LENGTH_SHORT).show()
                }
            })
            actions.addView(MaterialButton(this, null, androidx.appcompat.R.attr.borderlessButtonStyle).apply {
                text = "Delete"
                isAllCaps = false
                textSize = 11.5f
                setOnClickListener {
                    ClipboardGuardianEngine.deleteVaultEntry(entry.id)
                    renderVaultList()
                }
            })
            row.addView(actions)
            vaultContainer.addView(row)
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
