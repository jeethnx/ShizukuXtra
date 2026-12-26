package moe.shizuku.manager.cloner

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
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
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.toColorInt
import com.google.android.material.card.MaterialCardView
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.slider.Slider
import moe.shizuku.manager.ShizukuSettings
import org.json.JSONObject
import java.util.Locale

/**
 * UI Color Scheme Customizer for re-signed Standalone APK clones.
 * Lets the user pick Material 3 color presets or fine-tune custom primary, accent,
 * surface tint, and status/nav bar colors with a live mini-app UI preview.
 */
object AppCloneThemeStudio {

    private const val PREF_COLOR_SCHEME_PREFIX = "app_space_color_scheme_"

    enum class SurfaceMode(val id: String, val label: String) {
        ORIGINAL("original", "Original"),
        AMOLED("amoled", "AMOLED Dark"),
        TINTED_DARK("tinted_dark", "Tinted Dark"),
        TINTED_LIGHT("tinted_light", "Tinted Light"),
        CUSTOM("custom", "Custom");

        companion object {
            fun fromId(id: String?): SurfaceMode =
                entries.firstOrNull { it.id == id } ?: ORIGINAL
        }
    }

    data class AppColorScheme(
        val enabled: Boolean = false,
        val presetName: String = "Original",
        val primaryColor: Int = "#4253B4".toColorInt(),
        val accentColor: Int = "#6B7AE8".toColorInt(),
        val surfaceMode: SurfaceMode = SurfaceMode.ORIGINAL,
        val customSurfaceColor: Int = "#12151C".toColorInt(),
        val tintSystemBars: Boolean = true
    ) {
        fun resolvedSurfaceColor(): Int? = when (surfaceMode) {
            SurfaceMode.ORIGINAL -> null
            SurfaceMode.AMOLED -> "#08090C".toColorInt()
            SurfaceMode.TINTED_DARK -> ColorUtils.blendARGB("#0E1117".toColorInt(), primaryColor, 0.16f)
            SurfaceMode.TINTED_LIGHT -> ColorUtils.blendARGB("#FAFBFD".toColorInt(), primaryColor, 0.08f)
            SurfaceMode.CUSTOM -> customSurfaceColor
        }

        fun resolvedPrimaryDark(): Int = ColorUtils.blendARGB(primaryColor, Color.BLACK, 0.24f)

        fun resolvedStatusBarColor(): Int? {
            if (!tintSystemBars) return null
            return when (surfaceMode) {
                SurfaceMode.AMOLED -> "#000000".toColorInt()
                SurfaceMode.TINTED_DARK -> ColorUtils.blendARGB("#0B0D12".toColorInt(), primaryColor, 0.22f)
                else -> resolvedPrimaryDark()
            }
        }
    }

    data class ColorSchemePreset(
        val name: String,
        val enabled: Boolean,
        val primary: Int,
        val accent: Int,
        val surfaceMode: SurfaceMode = SurfaceMode.ORIGINAL,
        val customSurface: Int = "#12151C".toColorInt()
    )

    val PRESETS: List<ColorSchemePreset> = listOf(
        ColorSchemePreset("Original", false, "#4253B4".toColorInt(), "#6B7AE8".toColorInt(), SurfaceMode.ORIGINAL),
        ColorSchemePreset("Indigo", true, "#4253B4".toColorInt(), "#7986CB".toColorInt(), SurfaceMode.ORIGINAL),
        ColorSchemePreset("Crimson", true, "#B71C3B".toColorInt(), "#EF5350".toColorInt(), SurfaceMode.ORIGINAL),
        ColorSchemePreset("Emerald", true, "#146C43".toColorInt(), "#26A69A".toColorInt(), SurfaceMode.ORIGINAL),
        ColorSchemePreset("Ocean", true, "#0E7C94".toColorInt(), "#4DD0E1".toColorInt(), SurfaceMode.ORIGINAL),
        ColorSchemePreset("Plum", true, "#6A2C8A".toColorInt(), "#BA68C8".toColorInt(), SurfaceMode.ORIGINAL),
        ColorSchemePreset("Amber", true, "#C67C18".toColorInt(), "#FFB74D".toColorInt(), SurfaceMode.ORIGINAL),
        ColorSchemePreset("Rose", true, "#A63A5B".toColorInt(), "#F06292".toColorInt(), SurfaceMode.ORIGINAL),
        ColorSchemePreset("AMOLED Ice", true, "#3D8BFF".toColorInt(), "#7CC0FF".toColorInt(), SurfaceMode.AMOLED),
        ColorSchemePreset("AMOLED Mint", true, "#1DB985".toColorInt(), "#5CE1B6".toColorInt(), SurfaceMode.AMOLED),
        ColorSchemePreset("Sunset", true, "#D9533F".toColorInt(), "#FF9E64".toColorInt(), SurfaceMode.TINTED_DARK)
    )

    private val SWATCHES = intArrayOf(
        "#4253B4".toColorInt(),
        "#B71C3B".toColorInt(),
        "#146C43".toColorInt(),
        "#0E7C94".toColorInt(),
        "#6A2C8A".toColorInt(),
        "#C67C18".toColorInt(),
        "#A63A5B".toColorInt(),
        "#1B7F71".toColorInt(),
        "#D9533F".toColorInt(),
        "#3D8BFF".toColorInt(),
        "#C9A23F".toColorInt(),
        "#35556E".toColorInt(),
        "#1A1D24".toColorInt(),
        "#08090C".toColorInt(),
        "#F6F7FB".toColorInt()
    )

    fun loadSchemeForPackage(packageName: String): AppColorScheme {
        val raw = ShizukuSettings.getPreferences()?.getString("$PREF_COLOR_SCHEME_PREFIX$packageName", null)
            ?: return AppColorScheme()
        return runCatching {
            val o = JSONObject(raw)
            AppColorScheme(
                enabled = o.optBoolean("enabled", false),
                presetName = o.optString("presetName", "Original"),
                primaryColor = o.optInt("primaryColor", "#4253B4".toColorInt()),
                accentColor = o.optInt("accentColor", "#6B7AE8".toColorInt()),
                surfaceMode = SurfaceMode.fromId(o.optString("surfaceMode")),
                customSurfaceColor = o.optInt("customSurfaceColor", "#12151C".toColorInt()),
                tintSystemBars = o.optBoolean("tintSystemBars", true)
            )
        }.getOrDefault(AppColorScheme())
    }

    fun saveSchemeForPackage(packageName: String, scheme: AppColorScheme) {
        val json = JSONObject().apply {
            put("enabled", scheme.enabled)
            put("presetName", scheme.presetName)
            put("primaryColor", scheme.primaryColor)
            put("accentColor", scheme.accentColor)
            put("surfaceMode", scheme.surfaceMode.id)
            put("customSurfaceColor", scheme.customSurfaceColor)
            put("tintSystemBars", scheme.tintSystemBars)
        }.toString()
        ShizukuSettings.getPreferences()?.edit()?.putString("$PREF_COLOR_SCHEME_PREFIX$packageName", json)?.apply()
    }

    fun clearSchemeForPackage(packageName: String) {
        ShizukuSettings.getPreferences()?.edit()?.remove("$PREF_COLOR_SCHEME_PREFIX$packageName")?.apply()
    }

    fun showColorSchemeDialog(
        activity: Activity,
        appLabel: String,
        detectedColorTokens: Int,
        initialScheme: AppColorScheme = AppColorScheme(),
        positiveLabel: String = "Next: Icon Studio",
        onProceed: (AppColorScheme) -> Unit,
        onSkip: (() -> Unit)? = null
    ) {
        if (activity.isFinishing || activity.isDestroyed) return
        val dp = activity.resources.displayMetrics.density
        fun d(v: Int) = (v * dp).toInt()

        var scheme = initialScheme

        val primaryUi = MaterialColors.getColor(activity, androidx.appcompat.R.attr.colorPrimary, "#4253B4".toColorInt())
        val onSurface = MaterialColors.getColor(activity, com.google.android.material.R.attr.colorOnSurface, Color.WHITE)
        val onSurfaceVar = MaterialColors.getColor(activity, com.google.android.material.R.attr.colorOnSurfaceVariant, Color.LTGRAY)
        val surfaceHigh = MaterialColors.getColor(activity, com.google.android.material.R.attr.colorSurfaceContainerHigh, "#20242D".toColorInt())

        val outerScroll = ScrollView(activity).apply {
            isVerticalScrollBarEnabled = true
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
        }
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(d(16), d(8), d(16), d(14))
        }
        outerScroll.addView(root)

        // Subtitle showing detected theme tokens in the APK
        root.addView(TextView(activity).apply {
            text = if (detectedColorTokens > 0) {
                "Found $detectedColorTokens color resource entries in $appLabel. Pick a preset or custom colors to patch into the clone."
            } else {
                "Customize the UI color tokens patched into $appLabel's resources.arsc."
            }
            textSize = 12f
            setTextColor(onSurfaceVar)
            setPadding(d(2), 0, d(2), d(10))
        })

        // ---- Live Mini App UI Preview Card ----
        val previewCard = MaterialCardView(activity).apply {
            radius = d(22).toFloat()
            cardElevation = 0f
            strokeWidth = d(1)
            strokeColor = ColorUtils.setAlphaComponent(onSurface, 36)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = d(12) }
        }
        val previewBody = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
        }
        val statusBarStrip = View(activity).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, d(12))
        }
        val topAppBar = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(d(14), d(10), d(14), d(10))
        }
        val topBarTitle = TextView(activity).apply {
            text = appLabel
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val topBarPill = TextView(activity).apply {
            text = "PREVIEW"
            textSize = 9.5f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(d(8), d(2), d(8), d(2))
        }
        topAppBar.addView(topBarTitle)
        topAppBar.addView(topBarPill)

        val mockContent = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(d(14), d(12), d(14), d(14))
        }
        val mockTextCol = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val mockHeading = TextView(activity).apply {
            text = "App Theme Preview"
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
        }
        val mockSub = TextView(activity).apply {
            text = "Original colors kept"
            textSize = 11f
            setPadding(0, d(2), 0, 0)
        }
        mockTextCol.addView(mockHeading)
        mockTextCol.addView(mockSub)

        val mockBtn = TextView(activity).apply {
            text = "Action"
            textSize = 11.5f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(d(14), d(7), d(14), d(7))
        }
        mockContent.addView(mockTextCol)
        mockContent.addView(mockBtn)

        previewBody.addView(statusBarStrip)
        previewBody.addView(topAppBar)
        previewBody.addView(mockContent)
        previewCard.addView(previewBody)
        root.addView(previewCard)

        fun isDark(color: Int): Boolean = ColorUtils.calculateLuminance(color) < 0.45

        fun refreshPreview() {
            if (!scheme.enabled) {
                statusBarStrip.setBackgroundColor(ColorUtils.blendARGB(surfaceHigh, Color.BLACK, 0.25f))
                topAppBar.setBackgroundColor(surfaceHigh)
                topBarTitle.setTextColor(onSurface)
                topBarPill.text = "ORIGINAL"
                topBarPill.setTextColor(onSurfaceVar)
                topBarPill.background = GradientDrawable().apply {
                    cornerRadius = 999f
                    setColor(ColorUtils.setAlphaComponent(onSurface, 22))
                }
                previewCard.setCardBackgroundColor(ColorUtils.blendARGB(surfaceHigh, Color.BLACK, 0.14f))
                mockHeading.setTextColor(onSurface)
                mockSub.text = "Keeping the app's original UI colors"
                mockSub.setTextColor(onSurfaceVar)
                mockBtn.setTextColor(Color.WHITE)
                mockBtn.background = GradientDrawable().apply {
                    cornerRadius = 999f
                    setColor(primaryUi)
                }
                return
            }

            val surf = scheme.resolvedSurfaceColor() ?: surfaceHigh
            val surfDark = isDark(surf)
            val surfOn = if (surfDark) Color.WHITE else "#1A1C20".toColorInt()
            val surfSub = if (surfDark) "#B0B7C6".toColorInt() else "#5C6370".toColorInt()
            val barBg = scheme.primaryColor
            val barOn = if (isDark(barBg)) Color.WHITE else "#14161A".toColorInt()
            val statusBg = scheme.resolvedStatusBarColor() ?: scheme.resolvedPrimaryDark()
            val accentOn = if (isDark(scheme.accentColor)) Color.WHITE else "#14161A".toColorInt()

            statusBarStrip.setBackgroundColor(statusBg)
            topAppBar.setBackgroundColor(barBg)
            topBarTitle.setTextColor(barOn)
            topBarPill.text = scheme.presetName.uppercase(Locale.US)
            topBarPill.setTextColor(barOn)
            topBarPill.background = GradientDrawable().apply {
                cornerRadius = 999f
                setColor(ColorUtils.setAlphaComponent(barOn, 36))
            }
            previewCard.setCardBackgroundColor(surf)
            mockHeading.setTextColor(surfOn)
            mockSub.text = "Surface: ${scheme.surfaceMode.label} · Bars: ${if (scheme.tintSystemBars) "Tinted" else "Original"}"
            mockSub.setTextColor(surfSub)
            mockBtn.setTextColor(accentOn)
            mockBtn.background = GradientDrawable().apply {
                cornerRadius = 999f
                setColor(scheme.accentColor)
            }
        }

        // Dynamic controls container rebuilt cleanly when preset/mode changes
        val controls = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
        }
        root.addView(controls)

        fun addSectionTitle(title: String) {
            controls.addView(TextView(activity).apply {
                text = title
                textSize = 12.5f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(primaryUi)
                setPadding(d(2), d(10), 0, d(4))
            })
        }

        fun showRgbColorPicker(title: String, initialColor: Int, onPick: (Int) -> Unit) {
            var r = Color.red(initialColor)
            var g = Color.green(initialColor)
            var b = Color.blue(initialColor)

            val wrap = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(d(20), d(10), d(20), d(8))
            }
            val swatchBox = View(activity).apply {
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, d(48)).apply {
                    bottomMargin = d(10)
                }
            }
            val hexInput = EditText(activity).apply {
                hint = "#RRGGBB"
                setSingleLine(true)
            }
            fun syncBox() {
                val c = Color.rgb(r, g, b)
                swatchBox.background = GradientDrawable().apply {
                    cornerRadius = d(16).toFloat()
                    setColor(c)
                }
                val hex = String.format(Locale.US, "#%06X", 0xFFFFFF and c)
                if (hexInput.text?.toString() != hex) {
                    hexInput.setText(hex)
                }
            }
            fun addChannelSlider(name: String, initial: Int, onSet: (Int) -> Unit) {
                val lbl = TextView(activity).apply {
                    text = "$name: $initial"
                    textSize = 12f
                    setTextColor(onSurfaceVar)
                }
                val sl = Slider(activity).apply {
                    valueFrom = 0f
                    valueTo = 255f
                    value = initial.toFloat()
                    addOnChangeListener { _, v, _ ->
                        val iv = v.toInt()
                        lbl.text = "$name: $iv"
                        onSet(iv)
                        syncBox()
                    }
                }
                wrap.addView(lbl)
                wrap.addView(sl)
            }

            wrap.addView(swatchBox)
            wrap.addView(hexInput)
            addChannelSlider("Red", r) { r = it }
            addChannelSlider("Green", g) { g = it }
            addChannelSlider("Blue", b) { b = it }
            syncBox()

            MaterialAlertDialogBuilder(activity)
                .setTitle(title)
                .setView(wrap)
                .setPositiveButton(android.R.string.ok) { _, _ ->
                    val typed = hexInput.text?.toString()?.trim().orEmpty()
                    val parsed = runCatching { (if (typed.startsWith("#")) typed else "#$typed").toColorInt() }.getOrNull()
                    onPick(parsed ?: Color.rgb(r, g, b))
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }

        fun addColorSwatchRow(pickerTitle: String, currentColor: Int, onSelect: (Int) -> Unit) {
            val row = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(d(2), d(4), d(2), d(4))
            }
            SWATCHES.forEach { col ->
                val selected = col == currentColor
                val dot = View(activity).apply {
                    layoutParams = LinearLayout.LayoutParams(d(32), d(32)).apply { marginEnd = d(8) }
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(col)
                        setStroke(
                            if (selected) d(3) else d(1),
                            if (selected) primaryUi else Color.argb(85, 128, 128, 128)
                        )
                    }
                    setOnClickListener {
                        if (ShizukuSettings.getAppHapticFeedback()) {
                            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        }
                        onSelect(col)
                    }
                }
                row.addView(dot)
            }
            val customChip = Chip(activity).apply {
                text = "Picker"
                setEnsureMinTouchTargetSize(false)
                setOnClickListener {
                    showRgbColorPicker(pickerTitle, currentColor) { picked ->
                        onSelect(picked)
                    }
                }
            }
            row.addView(customChip)
            controls.addView(HorizontalScrollView(activity).apply {
                isHorizontalScrollBarEnabled = false
                addView(row)
            })
        }

        fun rebuildControls() {
            controls.removeAllViews()

            // 1. Preset Chips
            addSectionTitle("UI Color Presets")
            val presetGroup = ChipGroup(activity).apply {
                isSingleSelection = true
                isSelectionRequired = true
                chipSpacingHorizontal = d(6)
            }
            PRESETS.forEach { preset ->
                presetGroup.addView(Chip(activity).apply {
                    text = preset.name
                    isCheckable = true
                    isChecked = if (!scheme.enabled) !preset.enabled else scheme.presetName == preset.name
                    setEnsureMinTouchTargetSize(false)
                    setOnClickListener {
                        if (ShizukuSettings.getAppHapticFeedback()) {
                            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        }
                        scheme = if (!preset.enabled) {
                            scheme.copy(enabled = false, presetName = "Original")
                        } else {
                            scheme.copy(
                                enabled = true,
                                presetName = preset.name,
                                primaryColor = preset.primary,
                                accentColor = preset.accent,
                                surfaceMode = preset.surfaceMode,
                                customSurfaceColor = preset.customSurface
                            )
                        }
                        refreshPreview()
                        rebuildControls()
                    }
                })
            }
            controls.addView(HorizontalScrollView(activity).apply {
                isHorizontalScrollBarEnabled = false
                addView(presetGroup)
            })

            if (!scheme.enabled) {
                controls.addView(TextView(activity).apply {
                    text = "Select any preset above (or tap Custom below) to override the cloned app's primary, accent, and surface colors."
                    textSize = 12f
                    setTextColor(onSurfaceVar)
                    setPadding(d(2), d(8), d(2), d(6))
                })
                controls.addView(Chip(activity).apply {
                    text = "Customize Colors Manually"
                    setEnsureMinTouchTargetSize(false)
                    setOnClickListener {
                        scheme = scheme.copy(enabled = true, presetName = "Custom")
                        refreshPreview()
                        rebuildControls()
                    }
                })
                return
            }

            // 2. Primary Color
            addSectionTitle("Primary / Toolbar Color")
            addColorSwatchRow("Primary Color", scheme.primaryColor) { col ->
                scheme = scheme.copy(
                    enabled = true,
                    presetName = "Custom",
                    primaryColor = col,
                    accentColor = ColorUtils.blendARGB(col, Color.WHITE, 0.22f)
                )
                refreshPreview()
                rebuildControls()
            }

            // 3. Accent / Button Color
            addSectionTitle("Accent / Button Color")
            addColorSwatchRow("Accent Color", scheme.accentColor) { col ->
                scheme = scheme.copy(enabled = true, presetName = "Custom", accentColor = col)
                refreshPreview()
                rebuildControls()
            }

            // 4. Surface / Background Tint
            addSectionTitle("Surface / Background")
            val surfGroup = ChipGroup(activity).apply {
                isSingleSelection = true
                isSelectionRequired = true
                chipSpacingHorizontal = d(6)
            }
            SurfaceMode.entries.forEach { sm ->
                surfGroup.addView(Chip(activity).apply {
                    text = sm.label
                    isCheckable = true
                    isChecked = scheme.surfaceMode == sm
                    setEnsureMinTouchTargetSize(false)
                    setOnClickListener {
                        scheme = scheme.copy(surfaceMode = sm)
                        refreshPreview()
                        rebuildControls()
                    }
                })
            }
            controls.addView(HorizontalScrollView(activity).apply {
                isHorizontalScrollBarEnabled = false
                addView(surfGroup)
            })

            if (scheme.surfaceMode == SurfaceMode.CUSTOM) {
                addSectionTitle("Custom Background Color")
                addColorSwatchRow("Background Color", scheme.customSurfaceColor) { col ->
                    scheme = scheme.copy(customSurfaceColor = col)
                    refreshPreview()
                    rebuildControls()
                }
            }

            // 5. Status & Nav Bar Toggle
            val barRow = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(d(2), d(12), d(2), d(4))
            }
            barRow.addView(TextView(activity).apply {
                text = "Tint status and navigation bars"
                textSize = 13f
                setTextColor(onSurface)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            barRow.addView(MaterialSwitch(activity).apply {
                isChecked = scheme.tintSystemBars
                setOnCheckedChangeListener { _, checked ->
                    scheme = scheme.copy(tintSystemBars = checked)
                    refreshPreview()
                }
            })
            controls.addView(barRow)
        }

        refreshPreview()
        rebuildControls()

        val builder = MaterialAlertDialogBuilder(activity)
            .setTitle("Clone UI Color Scheme")
            .setView(outerScroll)
            .setPositiveButton(positiveLabel) { _, _ ->
                onProceed(scheme)
            }
            .setNegativeButton(android.R.string.cancel, null)

        if (onSkip != null) {
            builder.setNeutralButton("Skip Colors") { _, _ ->
                onSkip()
            }
        }

        val dialog = builder.create()
        dialog.setOnShowListener {
            moe.shizuku.manager.app.AppFontHelper.applyToView(activity, dialog.window?.decorView)
        }
        dialog.show()
    }
}
