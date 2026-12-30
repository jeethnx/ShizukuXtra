package moe.shizuku.manager.settings

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.LruCache
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.DrawableRes
import com.google.android.material.card.MaterialCardView
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuSettings
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Manages the selectable Shizuku & Shizuku Xtra launcher icon themes via deferred <activity-alias> toggling,
 * high-res multi-shape icon previews, and a smooth RecyclerView-backed Icon Gallery.
 */
object AppIconManager {

    enum class Category(val label: String) {
        ALL("All (21)"),
        ESSENTIALS("Classic and Mono"),
        ACCENTS("App Accents"),
        SPECIAL("Special")
    }

    enum class IconPreviewShape(val id: String, val label: String) {
        CIRCLE("circle", "Circle"),
        SQUIRCLE("squircle", "Squircle"),
        ROUNDED("rounded", "Rounded"),
        SQUARE("square", "Square"),
        TEARDROP("teardrop", "Teardrop"),
        PEBBLE("pebble", "Pebble"),
        COOKIE_4("cookie_4", "Cookie 4"),
        COOKIE_7("cookie_7", "Cookie 7"),
        ARCH("arch", "Arch"),
        CLOVER("clover", "Clover"),
        HEART("heart", "Heart"),
        STAR("star", "Star"),
        DIAMOND("diamond", "Diamond"),
        SHIELD("shield", "Shield");

        companion object {
            fun fromId(id: String?): IconPreviewShape = when (id) {
                "hexagon", null, "" -> CIRCLE
                else -> entries.firstOrNull { it.id == id } ?: CIRCLE
            }
        }
    }

    data class IconOption(
        val id: String,
        val accentPaletteKey: String,
        val displayName: String,
        val aliasClassName: String,
        @param:DrawableRes val previewRes: Int,
        val category: Category,
        val accentHex: String
    )

    private const val PKG_ALIAS_PREFIX = "moe.shizuku.manager.MainActivityAlias"

    val STANDARD_OPTION = IconOption(
        id = "standard",
        accentPaletteKey = "standard",
        displayName = "Standard Shizuku",
        aliasClassName = "${PKG_ALIAS_PREFIX}Standard",
        previewRes = R.drawable.ic_icon_preview_standard,
        category = Category.ESSENTIALS,
        accentHex = "#4253B4"
    )

    val OPTIONS: List<IconOption> = listOf(
        IconOption("classic", "shizuku", "Classic Indigo", "${PKG_ALIAS_PREFIX}Classic", R.drawable.ic_icon_preview_classic, Category.ESSENTIALS, "#4253B4"),
        STANDARD_OPTION,
        IconOption("mono_bw", "mono_bw", "Monochrome Ring", "${PKG_ALIAS_PREFIX}MonoBw", R.drawable.ic_icon_preview_mono_bw, Category.ESSENTIALS, "#24262A"),
        IconOption("amoled_obsidian", "amoled_obsidian", "Void Obsidian", "${PKG_ALIAS_PREFIX}AmoledObsidian", R.drawable.ic_icon_preview_amoled_obsidian, Category.ESSENTIALS, "#1E2229"),
        IconOption("inverted_mono", "inverted_mono", "Inverted Ring", "${PKG_ALIAS_PREFIX}InvertedMono", R.drawable.ic_icon_preview_inverted_mono, Category.ESSENTIALS, "#6B7280"),
        IconOption("lavender", "lavender", "Pastel Lavender", "${PKG_ALIAS_PREFIX}Lavender", R.drawable.ic_icon_preview_lavender, Category.ACCENTS, "#5E4FA2"),
        IconOption("sage", "sage", "Forest Sage", "${PKG_ALIAS_PREFIX}Sage", R.drawable.ic_icon_preview_sage, Category.ACCENTS, "#3B6E5C"),
        IconOption("rose", "rose", "Velvet Rose", "${PKG_ALIAS_PREFIX}Rose", R.drawable.ic_icon_preview_rose, Category.ACCENTS, "#9E3E5C"),
        IconOption("slate", "slate", "Arctic Slate", "${PKG_ALIAS_PREFIX}Slate", R.drawable.ic_icon_preview_slate, Category.ACCENTS, "#35556E"),
        IconOption("amber", "amber", "Solar Amber", "${PKG_ALIAS_PREFIX}Amber", R.drawable.ic_icon_preview_amber, Category.ACCENTS, "#B86B1A"),
        IconOption("mint", "mint", "Cyber Mint", "${PKG_ALIAS_PREFIX}Mint", R.drawable.ic_icon_preview_mint, Category.ACCENTS, "#1B7F71"),
        IconOption("mauve", "mauve", "Twilight Mauve", "${PKG_ALIAS_PREFIX}Mauve", R.drawable.ic_icon_preview_mauve, Category.ACCENTS, "#6F4470"),
        IconOption("crimson", "crimson", "Crimson Pulse", "${PKG_ALIAS_PREFIX}Crimson", R.drawable.ic_icon_preview_crimson, Category.SPECIAL, "#9E1E32"),
        IconOption("ocean_teal", "ocean_teal", "Ocean Cyan", "${PKG_ALIAS_PREFIX}OceanTeal", R.drawable.ic_icon_preview_ocean_teal, Category.SPECIAL, "#1C92A8"),
        IconOption("emerald", "emerald", "Emerald Core", "${PKG_ALIAS_PREFIX}Emerald", R.drawable.ic_icon_preview_emerald, Category.SPECIAL, "#146C43"),
        IconOption("sunset_glow", "sunset_glow", "Sunset Glow", "${PKG_ALIAS_PREFIX}SunsetGlow", R.drawable.ic_icon_preview_sunset_glow, Category.SPECIAL, "#D95D48"),
        IconOption("midnight_navy", "midnight_navy", "Midnight Navy", "${PKG_ALIAS_PREFIX}MidnightNavy", R.drawable.ic_icon_preview_midnight_navy, Category.SPECIAL, "#1F335E"),
        IconOption("gold_prestige", "gold_prestige", "Champagne Gold", "${PKG_ALIAS_PREFIX}GoldPrestige", R.drawable.ic_icon_preview_gold_prestige, Category.SPECIAL, "#C9A23F"),
        IconOption("glacier_blue", "glacier_blue", "Glacier Blue", "${PKG_ALIAS_PREFIX}GlacierBlue", R.drawable.ic_icon_preview_glacier_blue, Category.SPECIAL, "#246C9E"),
        IconOption("terracotta", "terracotta", "Warm Terracotta", "${PKG_ALIAS_PREFIX}Terracotta", R.drawable.ic_icon_preview_terracotta, Category.SPECIAL, "#9C442A"),
        IconOption("royal_plum", "royal_plum", "Royal Plum", "${PKG_ALIAS_PREFIX}RoyalPlum", R.drawable.ic_icon_preview_royal_plum, Category.SPECIAL, "#5D2678")
    )

    private val previewCache = object : LruCache<String, Bitmap>(48) {}

    fun getOptionById(id: String?): IconOption =
        OPTIONS.firstOrNull { it.id == id } ?: OPTIONS.first()

    fun getOptionForAccentPalette(palette: String?, context: Context? = null): IconOption {
        if (palette == "system" && context != null) {
            val dynamicColor = runCatching {
                moe.shizuku.manager.app.ThemeHelper.getBootEmblemColors(context).getOrElse(0) { 0 }
            }.getOrDefault(0)
            if (dynamicColor != 0) {
                return getNearestOptionForColor(dynamicColor)
            }
        }
        val key = if (palette.isNullOrBlank() || palette == "default" || palette == "system") "shizuku" else palette
        return OPTIONS.firstOrNull { it.accentPaletteKey == key } ?: OPTIONS.first()
    }

    /**
     * Finds the built-in launcher icon whose accent color is perceptually closest
     * to the given ARGB color (used to match Android/One UI dynamic system palettes).
     */
    private fun getNearestOptionForColor(color: Int): IconOption {
        val tr = Color.red(color)
        val tg = Color.green(color)
        val tb = Color.blue(color)
        val candidates = OPTIONS.filter { it.id != STANDARD_OPTION.id }
        return candidates.minByOrNull { opt ->
            val c = runCatching { Color.parseColor(opt.accentHex) }.getOrDefault(0xFF4253B4.toInt())
            val dr = Color.red(c) - tr
            val dg = Color.green(c) - tg
            val db = Color.blue(c) - tb
            // Weighted Euclidean RGB distance (approximates human perceptual color matching)
            2 * dr * dr + 4 * dg * dg + 3 * db * db
        } ?: OPTIONS.first()
    }

    /**
     * Switches the launcher icon to match Standard Shizuku (no xtra) or Shizuku Xtra cleanly
     * via the deferred background swap so switching NEVER closes the app.
     */
    fun switchIconForExperienceMode(context: Context, toStandard: Boolean): IconOption {
        return if (toStandard) {
            val cur = getCurrentOption(context)
            if (cur.id != STANDARD_OPTION.id) {
                ShizukuSettings.setLastXtraIconId(cur.id)
            }
            applyIcon(context, STANDARD_OPTION)
            STANDARD_OPTION
        } else {
            val targetId = if (ShizukuSettings.isAutoMatchIconThemeEnabled()) {
                getOptionForAccentPalette(ShizukuSettings.getAccentPalette(), context).id
            } else {
                ShizukuSettings.getLastXtraIconId()
            }
            val target = getOptionById(targetId)
            applyIcon(context, target)
            target
        }
    }

    /**
     * Switches the launcher icon to match the given app accent palette if Auto-match is enabled.
     * Clears any stale custom Icon Studio bitmap so both the Settings preview and launcher icon
     * strictly reflect the active theme color.
     */
    fun syncIconToAccentPalette(context: Context, palette: String?): IconOption? {
        if (!ShizukuSettings.isAutoMatchIconThemeEnabled()) return null
        if (ShizukuSettings.isStandardMode()) return STANDARD_OPTION
        runCatching {
            moe.shizuku.manager.cloner.ShortcutIconStudio.clearCustomNativeIcon(context)
        }
        val target = getOptionForAccentPalette(palette, context)
        applyIcon(context, target)
        return target
    }

    fun getCurrentOption(context: Context): IconOption {
        if (!ShizukuSettings.isStandardMode() && ShizukuSettings.isAutoMatchIconThemeEnabled()) {
            return getOptionForAccentPalette(ShizukuSettings.getAccentPalette(), context)
        }
        val savedId = ShizukuSettings.getAppIconId()
        if (ShizukuSettings.isPendingIconApply()) {
            return getOptionById(savedId)
        }
        val pm = context.packageManager
        val pkg = context.packageName
        for (opt in OPTIONS) {
            val state = runCatching {
                pm.getComponentEnabledSetting(ComponentName(pkg, opt.aliasClassName))
            }.getOrDefault(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT)
            if (state == PackageManager.COMPONENT_ENABLED_STATE_ENABLED) {
                return opt
            }
        }
        return getOptionById(savedId)
    }

    /**
     * Queues the launcher icon swap so changing themes, modes, or icons NEVER closes or kills
     * the app while you're using it. The actual PackageManager alias swap runs cleanly when the
     * app moves to the background (via ShizukuApplication.ActivityLifecycleCallbacks).
     */
    fun applyIcon(context: Context, option: IconOption): Boolean {
        ShizukuSettings.setAppIconId(option.id)
        if (option.id != STANDARD_OPTION.id) {
            ShizukuSettings.setLastXtraIconId(option.id)
        }
        ShizukuSettings.setPendingIconApply(true)
        return true
    }

    /**
     * Performs the actual <activity-alias> swap synchronously when the app backgrounds.
     * Only touches aliases whose enabled state actually differs (typically 2 fast IPC calls
     * instead of 21), preventing Samsung One UI and Pixel launchers from interrupting the swap.
     */
    fun applyPendingIconIfNeeded(context: Context): Boolean {
        if (!ShizukuSettings.isPendingIconApply()) return false
        val targetId = if (ShizukuSettings.isStandardMode()) {
            STANDARD_OPTION.id
        } else if (ShizukuSettings.isAutoMatchIconThemeEnabled()) {
            getOptionForAccentPalette(ShizukuSettings.getAccentPalette(), context).id
        } else {
            ShizukuSettings.getAppIconId()
        }
        val option = getOptionById(targetId)
        if (ShizukuSettings.getAppIconId() != option.id) {
            ShizukuSettings.setAppIconId(option.id)
        }
        val ok = runCatching {
            val pm = context.packageManager
            val pkg = context.packageName
            val targetCn = ComponentName(pkg, option.aliasClassName)
            if (pm.getComponentEnabledSetting(targetCn) != PackageManager.COMPONENT_ENABLED_STATE_ENABLED) {
                pm.setComponentEnabledSetting(
                    targetCn,
                    PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                    PackageManager.DONT_KILL_APP
                )
            }
            for (other in OPTIONS) {
                if (other.id == option.id) continue
                val otherCn = ComponentName(pkg, other.aliasClassName)
                val curState = pm.getComponentEnabledSetting(otherCn)
                if (curState != PackageManager.COMPONENT_ENABLED_STATE_DISABLED) {
                    pm.setComponentEnabledSetting(
                        otherCn,
                        PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                        PackageManager.DONT_KILL_APP
                    )
                }
            }
            true
        }.getOrDefault(false)
        if (ok) {
            ShizukuSettings.setPendingIconApply(false)
        }
        return ok
    }

    /**
     * Resolves the exact active display icon bitmap matching Settings, 3-dots About dialog,
     * AboutActivity, and Recents: respects Standard mode, Auto-Match Theme Color, Icon Studio
     * custom bitmaps, and the chosen IconPreviewShape.
     */
    fun loadActiveDisplayIconBitmap(context: Context, sizePx: Int = 256): Bitmap? {
        val isStd = moe.shizuku.manager.app.AppExperienceController.isEffectiveStandardMode()
        val shape = IconPreviewShape.fromId(ShizukuSettings.getIconPreviewShape())
        if (isStd) {
            return renderShapedPreviewBitmap(context, STANDARD_OPTION.previewRes, shape, sizePx)
        }
        val autoMatch = ShizukuSettings.isAutoMatchIconThemeEnabled()
        if (!autoMatch) {
            val custom = runCatching {
                moe.shizuku.manager.cloner.ShortcutIconStudio.loadCustomNativeIconBitmap(context)
            }.getOrNull()
            if (custom != null) return custom
        }
        val opt = if (autoMatch) {
            getOptionForAccentPalette(ShizukuSettings.getAccentPalette(), context)
        } else {
            getCurrentOption(context)
        }
        return renderShapedPreviewBitmap(context, opt.previewRes, shape, sizePx)
    }

    /**
     * Updates the Activity's Recents TaskDescription label & icon so Standard Shizuku displays
     * "Shizuku" with the classic icon in Android Recents, and Xtra mode displays "Shizuku Xtra"
     * with the active theme-matched icon.
     */
    fun syncTaskDescription(activity: android.app.Activity) {
        runCatching {
            val isStd = moe.shizuku.manager.app.AppExperienceController.isEffectiveStandardMode()
            val label = if (isStd) "Shizuku" else activity.getString(R.string.app_name)
            val iconOpt = if (isStd) STANDARD_OPTION else getCurrentOption(activity)
            val iconRes = iconOpt.previewRes
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                val td = android.app.ActivityManager.TaskDescription.Builder()
                    .setLabel(label)
                    .setIcon(iconRes)
                    .build()
                activity.setTaskDescription(td)
            } else if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
                @Suppress("DEPRECATION")
                activity.setTaskDescription(android.app.ActivityManager.TaskDescription(label, iconRes))
            } else {
                val bmp = BitmapFactory.decodeResource(activity.resources, iconRes)
                @Suppress("DEPRECATION")
                activity.setTaskDescription(android.app.ActivityManager.TaskDescription(label, bmp))
            }
        }
    }

    /**
     * Renders a crisp, antialiased preview bitmap masked into the requested adaptive icon shape.
     */
    fun renderShapedPreviewBitmap(
        context: Context,
        @DrawableRes previewRes: Int,
        shape: IconPreviewShape,
        outSizePx: Int = 256
    ): Bitmap? {
        val key = "$previewRes:${shape.id}:$outSizePx"
        previewCache.get(key)?.let { cached ->
            if (!cached.isRecycled) return cached
        }
        val raw = runCatching {
            val opts = BitmapFactory.Options().apply { inScaled = false }
            BitmapFactory.decodeResource(context.resources, previewRes, opts)
        }.getOrNull() ?: return null
        val masked = maskBitmapToShape(raw, shape, outSizePx)
        previewCache.put(key, masked)
        return masked
    }

    fun maskBitmapToShape(src: Bitmap, shape: IconPreviewShape, outSizePx: Int = 256): Bitmap {
        val size = outSizePx.coerceIn(64, 512)
        val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val s = size.toFloat()
        val maskPath = buildShapePath(shape, s)

        val maskPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        canvas.drawPath(maskPath, maskPaint)

        maskPaint.xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN)
        val srcRect = Rect(0, 0, src.width, src.height)
        val dstRect = RectF(0f, 0f, s, s)
        canvas.drawBitmap(src, srcRect, dstRect, maskPaint)
        maskPaint.xfermode = null
        return out
    }

    fun buildShapePath(shape: IconPreviewShape, bounds: RectF, roundnessOverride: Float? = null): Path {
        val path = Path()
        val l = bounds.left
        val t = bounds.top
        val r = bounds.right
        val b = bounds.bottom
        val w = bounds.width()
        val h = bounds.height()
        val cx = bounds.centerX()
        val cy = bounds.centerY()
        val rad = min(w, h) * 0.5f

        when (shape) {
            IconPreviewShape.CIRCLE -> {
                path.addOval(bounds, Path.Direction.CW)
            }
            IconPreviewShape.SQUIRCLE -> {
                // Authentic Samsung One UI superellipse squircle Bezier contour
                val c = rad * 0.14f
                path.moveTo(cx, t)
                path.cubicTo(r - c, t, r, t + c, r, cy)
                path.cubicTo(r, b - c, r - c, b, cx, b)
                path.cubicTo(l + c, b, l, b - c, l, cy)
                path.cubicTo(l, t + c, l + c, t, cx, t)
                path.close()
            }
            IconPreviewShape.ROUNDED -> {
                val factor = (roundnessOverride ?: 0.50f).coerceIn(0.18f, 0.96f)
                val cr = rad * factor
                path.addRoundRect(bounds, cr, cr, Path.Direction.CW)
            }
            IconPreviewShape.SQUARE -> {
                // Bubbly soft-corner square (no sharp edges)
                val factor = (roundnessOverride ?: 0.28f).coerceIn(0.18f, 0.54f)
                val cr = rad * factor
                path.addRoundRect(bounds, cr, cr, Path.Direction.CW)
            }
            IconPreviewShape.TEARDROP -> {
                val big = rad * 0.98f
                val corner = rad * 0.34f
                path.addRoundRect(bounds, floatArrayOf(big, big, big, big, corner, corner, big, big), Path.Direction.CW)
            }
            IconPreviewShape.PEBBLE -> {
                path.moveTo(cx - w * 0.04f, t + h * 0.02f)
                path.cubicTo(r + w * 0.02f, t + h * 0.01f, r + w * 0.02f, cy + h * 0.14f, r - w * 0.07f, b - h * 0.09f)
                path.cubicTo(cx + w * 0.12f, b + h * 0.02f, l + w * 0.06f, b - h * 0.01f, l + w * 0.01f, cy + h * 0.12f)
                path.cubicTo(l - w * 0.01f, t + h * 0.09f, l + w * 0.18f, t + h * 0.02f, cx - w * 0.04f, t + h * 0.02f)
                path.close()
            }
            IconPreviewShape.COOKIE_4 -> {
                // Bubbly Pixel expressive 4-sided cookie
                addPolarCurve(path, cx, cy, rad, 112) { theta ->
                    0.855f + 0.135f * cos(4.0 * theta).toFloat()
                }
            }
            IconPreviewShape.COOKIE_7 -> {
                // Bubbly Pixel expressive 7-sided scalloped cookie
                addPolarCurve(path, cx, cy, rad, 140) { theta ->
                    0.885f + 0.105f * cos(7.0 * theta - Math.PI * 0.5).toFloat()
                }
            }
            IconPreviewShape.ARCH -> {
                // Bubbly dome arch with soft rounded bottom corners
                val br = rad * 0.38f
                path.moveTo(l, cy)
                path.arcTo(RectF(l, t, r, t + h), 180f, 180f, false)
                path.lineTo(r, b - br)
                path.quadTo(r, b, r - br, b)
                path.lineTo(l + br, b)
                path.quadTo(l, b, l, b - br)
                path.close()
            }
            IconPreviewShape.CLOVER -> {
                // Plump bubbly 4-petal blossom / clover
                addPolarCurve(path, cx, cy, rad, 120) { theta ->
                    0.79f + 0.20f * cos(4.0 * (theta - Math.PI * 0.25)).toFloat()
                }
            }
            IconPreviewShape.HEART -> {
                path.moveTo(cx, b - h * 0.07f)
                path.cubicTo(
                    cx - w * 0.60f, cy + h * 0.20f,
                    cx - w * 0.54f, t - h * 0.01f,
                    cx, t + h * 0.25f
                )
                path.cubicTo(
                    cx + w * 0.54f, t - h * 0.01f,
                    cx + w * 0.60f, cy + h * 0.20f,
                    cx, b - h * 0.07f
                )
                path.close()
            }
            IconPreviewShape.STAR -> {
                // Thick, plump, round-pointed, curved-edge bubbly 5-point star
                addBubblyStarPath(path, cx, cy, rad * 0.99f, innerFactor = 0.60f, roundness = 0.42f)
            }
            IconPreviewShape.DIAMOND -> {
                // Plump bubbly rounded diamond (smooth curved sides & tips)
                addPolarCurve(path, cx, cy, rad, 112) { theta ->
                    0.835f + 0.155f * cos(4.0 * (theta - Math.PI * 0.5)).toFloat()
                }
            }
            IconPreviewShape.SHIELD -> {
                // Soft bubbly curved shield (zero sharp corners)
                path.moveTo(cx, t + h * 0.02f)
                path.cubicTo(cx + w * 0.24f, t + h * 0.02f, r - w * 0.04f, t + h * 0.06f, r - w * 0.03f, t + h * 0.26f)
                path.cubicTo(r - w * 0.02f, cy + h * 0.24f, cx + w * 0.28f, b - h * 0.04f, cx, b - h * 0.02f)
                path.cubicTo(cx - w * 0.28f, b - h * 0.04f, l + w * 0.02f, cy + h * 0.24f, l + w * 0.03f, t + h * 0.26f)
                path.cubicTo(l + w * 0.04f, t + h * 0.06f, cx - w * 0.24f, t + h * 0.02f, cx, t + h * 0.02f)
                path.close()
            }
        }
        return path
    }

    /**
     * Generates a thick, round-pointed, curved-edge bubbly 5-point star using smooth quadratic Beziers
     * so both outer tips and inner valleys are plump and softly rounded.
     */
    fun addBubblyStarPath(
        path: Path,
        cx: Float,
        cy: Float,
        outerRadius: Float,
        innerFactor: Float = 0.58f,
        roundness: Float = 0.42f
    ) {
        val points = 5
        val total = points * 2
        val innerRadius = outerRadius * innerFactor
        val xs = FloatArray(total)
        val ys = FloatArray(total)
        for (i in 0 until total) {
            val angle = Math.toRadians(i * 36.0 - 90.0)
            val r = if (i % 2 == 0) outerRadius else innerRadius
            xs[i] = cx + (r * cos(angle)).toFloat()
            ys[i] = cy + (r * sin(angle)).toFloat()
        }
        val t = roundness.coerceIn(0.18f, 0.48f)
        for (i in 0 until total) {
            val prev = (i + total - 1) % total
            val next = (i + 1) % total
            val sx = xs[i] + (xs[prev] - xs[i]) * t
            val sy = ys[i] + (ys[prev] - ys[i]) * t
            val ex = xs[i] + (xs[next] - xs[i]) * t
            val ey = ys[i] + (ys[next] - ys[i]) * t
            if (i == 0) {
                path.moveTo(sx, sy)
            } else {
                path.lineTo(sx, sy)
            }
            path.quadTo(xs[i], ys[i], ex, ey)
        }
        path.close()
    }

    private fun buildShapePath(shape: IconPreviewShape, s: Float): Path =
        buildShapePath(shape, RectF(0f, 0f, s, s))

    private inline fun addPolarCurve(
        path: Path,
        cx: Float,
        cy: Float,
        maxRadius: Float,
        steps: Int,
        radiusFactor: (Double) -> Float
    ) {
        val ptsX = FloatArray(steps)
        val ptsY = FloatArray(steps)
        for (i in 0 until steps) {
            val theta = (2.0 * Math.PI * i) / steps
            val r = maxRadius * radiusFactor(theta)
            ptsX[i] = cx + (r * cos(theta)).toFloat()
            ptsY[i] = cy + (r * sin(theta)).toFloat()
        }
        path.moveTo(ptsX[0], ptsY[0])
        for (i in 1 until steps) {
            path.lineTo(ptsX[i], ptsY[i])
        }
        path.close()
    }

    fun showIconPickerDialog(activity: Activity, onChanged: (IconOption) -> Unit) {
        if (activity.isFinishing || activity.isDestroyed) return
        val dp = activity.resources.displayMetrics.density
        fun d(v: Int) = (v * dp).toInt()

        val current = getCurrentOption(activity)
        var selected = current
        var activeCategory = Category.ALL
        var activeShape = IconPreviewShape.fromId(ShizukuSettings.getIconPreviewShape())
        var autoMatch = ShizukuSettings.isAutoMatchIconThemeEnabled()
        val matchedThemeOption = getOptionForAccentPalette(ShizukuSettings.getAccentPalette(), activity)

        val primaryColor = MaterialColors.getColor(
            activity,
            androidx.appcompat.R.attr.colorPrimary,
            Color.parseColor("#6B7AE8")
        )
        val surfaceHigh = MaterialColors.getColor(
            activity,
            com.google.android.material.R.attr.colorSurfaceContainerHigh,
            Color.parseColor("#1E222A")
        )
        val onSurface = MaterialColors.getColor(
            activity,
            com.google.android.material.R.attr.colorOnSurface,
            Color.WHITE
        )
        val onSurfaceVar = MaterialColors.getColor(
            activity,
            com.google.android.material.R.attr.colorOnSurfaceVariant,
            Color.parseColor("#9AA3B2")
        )

        val outerScroll = ScrollView(activity).apply {
            isFillViewport = false
            isVerticalScrollBarEnabled = true
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(d(14), d(8), d(14), d(12))
        }
        outerScroll.addView(root)

        val primaryLight = androidx.core.graphics.ColorUtils.blendARGB(primaryColor, Color.WHITE, 0.34f)
        val surfaceLow = MaterialColors.getColor(
            activity,
            com.google.android.material.R.attr.colorSurfaceContainerLow,
            Color.parseColor("#181B23")
        )

        val autoCard = MaterialCardView(activity).apply {
            radius = d(24).toFloat()
            cardElevation = 0f
            strokeWidth = 0
            setCardBackgroundColor(surfaceLow)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = d(10)
            }
        }
        val autoRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(d(16), d(12), d(14), d(12))
        }
        val autoLabelWrap = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        autoLabelWrap.addView(TextView(activity).apply {
            text = "Auto-match app theme"
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(onSurface)
        })
        autoLabelWrap.addView(TextView(activity).apply {
            text = "Sync icon to ${matchedThemeOption.displayName}"
            textSize = 11.5f
            setTextColor(onSurfaceVar)
        })
        val autoSwitch = MaterialSwitch(activity).apply {
            isChecked = autoMatch
        }
        autoRow.addView(autoLabelWrap)
        autoRow.addView(autoSwitch)
        autoCard.addView(autoRow)
        root.addView(autoCard)

        // Category chips
        val chipGroup = ChipGroup(activity).apply {
            isSingleSelection = true
            isSelectionRequired = true
            chipSpacingHorizontal = d(6)
            setPadding(0, 0, 0, d(4))
        }
        val chipsScroll = HorizontalScrollView(activity).apply {
            isHorizontalScrollBarEnabled = false
            addView(chipGroup)
        }
        root.addView(chipsScroll)

        // Shape selector chips (Circle, Squircle, Rounded, Teardrop, Hexagon)
        val shapeRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(d(4), 0, 0, d(6))
        }
        shapeRow.addView(TextView(activity).apply {
            text = "Shape:"
            textSize = 11.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(onSurfaceVar)
            setPadding(0, 0, d(8), 0)
        })
        val shapeGroup = ChipGroup(activity).apply {
            isSingleSelection = true
            isSelectionRequired = true
            chipSpacingHorizontal = d(6)
        }
        val shapeScroll = HorizontalScrollView(activity).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            addView(shapeGroup)
        }
        shapeRow.addView(shapeScroll)
        root.addView(shapeRow)

        // Smooth 3-column grid inside the single outer ScrollView (zero nested scroll truncation!)
        val gridContainer = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            setPadding(0, d(4), 0, d(8))
        }
        root.addView(gridContainer)

        fun buildIconTile(opt: IconOption): MaterialCardView {
            val isSelected = opt.id == selected.id
            val card = MaterialCardView(activity).apply {
                radius = d(22).toFloat()
                cardElevation = 0f
                setCardBackgroundColor(
                    if (isSelected) androidx.core.graphics.ColorUtils.setAlphaComponent(primaryColor, 34)
                    else surfaceLow
                )
                strokeWidth = if (isSelected) d(2) else 0
                strokeColor = if (isSelected) primaryLight else Color.TRANSPARENT
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    setMargins(d(4), d(4), d(4), d(4))
                }
            }
            val cell = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(d(6), d(12), d(6), d(10))
            }
            val iconView = ImageView(activity).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                layoutParams = LinearLayout.LayoutParams(d(60), d(60))
                val shapedBmp = renderShapedPreviewBitmap(activity, opt.previewRes, activeShape, 240)
                if (shapedBmp != null) setImageBitmap(shapedBmp) else setImageResource(opt.previewRes)
            }
            val label = TextView(activity).apply {
                text = opt.displayName
                textSize = 11.2f
                gravity = Gravity.CENTER
                maxLines = 2
                minLines = 2
                typeface = if (isSelected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                setTextColor(if (isSelected) primaryLight else onSurface)
                setPadding(0, d(6), 0, 0)
            }
            val showBadge = isSelected || opt.id == current.id
            val badge = TextView(activity).apply {
                textSize = 9.5f
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                setPadding(d(8), d(2), d(8), d(2))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = d(4) }
                text = if (opt.id == current.id) "Active" else if (isSelected) "Selected" else " "
                setTextColor(if (showBadge) primaryLight else Color.TRANSPARENT)
                background = if (showBadge) {
                    GradientDrawable().apply {
                        cornerRadius = 999f
                        setColor(androidx.core.graphics.ColorUtils.setAlphaComponent(primaryColor, 34))
                    }
                } else null
            }
            cell.addView(iconView)
            cell.addView(label)
            cell.addView(badge)
            card.addView(cell)
            return card
        }

        fun rebuildGrid(scrollTop: Boolean = false) {
            val visibleItems = if (activeCategory == Category.ALL) OPTIONS
            else OPTIONS.filter { it.category == activeCategory }
            gridContainer.removeAllViews()
            visibleItems.chunked(3).forEach { rowItems ->
                val row = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                }
                rowItems.forEach { opt ->
                    val tile = buildIconTile(opt)
                    tile.setOnClickListener {
                        if (ShizukuSettings.getAppHapticFeedback()) {
                            it.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        }
                        selected = opt
                        if (autoMatch && opt.id != matchedThemeOption.id) {
                            autoMatch = false
                            autoSwitch.isChecked = false
                        }
                        rebuildGrid(scrollTop = false)
                    }
                    row.addView(tile)
                }
                repeat(3 - rowItems.size) {
                    row.addView(View(activity).apply {
                        layoutParams = LinearLayout.LayoutParams(0, 0, 1f).apply {
                            setMargins(d(4), d(4), d(4), d(4))
                        }
                    })
                }
                gridContainer.addView(row)
            }
            if (scrollTop) outerScroll.post { outerScroll.scrollTo(0, 0) }
        }

        Category.entries.forEach { cat ->
            val chip = Chip(activity).apply {
                text = cat.label
                isCheckable = true
                isChecked = cat == activeCategory
                setOnClickListener {
                    activeCategory = cat
                    rebuildGrid(scrollTop = true)
                }
            }
            chipGroup.addView(chip)
        }

        IconPreviewShape.entries.forEach { shape ->
            val chip = Chip(activity).apply {
                text = shape.label
                textSize = 11.5f
                isCheckable = true
                isChecked = shape == activeShape
                setEnsureMinTouchTargetSize(false)
                setOnClickListener {
                    activeShape = shape
                    ShizukuSettings.setIconPreviewShape(shape.id)
                    rebuildGrid(scrollTop = false)
                    onChanged(current)
                }
            }
            shapeGroup.addView(chip)
        }

        autoSwitch.setOnCheckedChangeListener { _, checked ->
            autoMatch = checked
            if (checked) {
                selected = matchedThemeOption
                rebuildGrid(scrollTop = false)
            }
        }

        rebuildGrid(scrollTop = false)

        val dialog = MaterialAlertDialogBuilder(activity)
            .setTitle("Icon Gallery (${OPTIONS.size})")
            .setView(outerScroll)
            .setPositiveButton("Apply") { _, _ ->
                ShizukuSettings.setIconPreviewShape(activeShape.id)
                ShizukuSettings.setAutoMatchIconThemeEnabled(autoMatch)
                val target = if (autoMatch) matchedThemeOption else selected
                if (target.id == current.id) {
                    onChanged(current)
                    Toast.makeText(
                        activity,
                        if (autoMatch) "Auto-match enabled (${target.displayName})" else "${target.displayName} (${activeShape.label}) active",
                        Toast.LENGTH_SHORT
                    ).show()
                } else {
                    val ok = applyIcon(activity, target)
                    if (ok) {
                        onChanged(target)
                        Toast.makeText(
                            activity,
                            "Icon set to ${target.displayName} · applies when you return to Home",
                            Toast.LENGTH_LONG
                        ).show()
                    } else {
                        Toast.makeText(activity, "Failed to update launcher icon", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        dialog.setOnShowListener {
            moe.shizuku.manager.app.AppFontHelper.applyToView(activity, dialog.window?.decorView)
        }
        dialog.show()
    }
}
