package moe.shizuku.manager.cloner

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.Icon
import android.os.Build
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.toColorInt
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.slider.Slider
import moe.shizuku.manager.MainActivity
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.settings.AppIconManager
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/**
 * Material 3 Icon Studio for native Shizuku Xtra app icons and Xtra Space cloned shortcuts.
 *
 * - Clean, rounded Pixel & One UI shapes with soft tonal presets
 * - Single smooth outer rim (no double or dashed borders)
 * - Tidy, context-aware Color, Tray, and standalone bubbly Badge controls
 * - Single unified ScrollView so the entire popup scrolls effortlessly
 */
object ShortcutIconStudio {

    private const val PREF_STUDIO_CONFIG = "app_space_icon_studio_config"
    private const val PREF_STUDIO_PER_APP_PREFIX = "app_space_icon_cfg_"
    private const val PREF_STUDIO_OVERRIDE_PREFIX = "app_space_icon_override_"
    private const val CUSTOM_NATIVE_ICON_FILE = "custom_native_app_icon.png"

    enum class BadgeType(val label: String) {
        PLUS("+"),
        XTRA("xtra"),
        TWO("2"),
        STAR("Star"),
        CROSS("×"),
        HEART("Heart"),
        BUTTERFLY("Butterfly"),
        LOCK("Lock"),
        DIAMOND("Diamond"),
        BOLT("Bolt"),
        LEAF("Leaf"),
        SPARKLE("Sparkle"),
        PAW("Paw"),
        CROWN("Crown"),
        MOON("Moon"),
        GHOST("Ghost"),
        SHIELD("Shield"),
        FLAME("Flame"),
        PLAIN("None")
    }

    enum class BadgeCorner(val label: String) {
        BOTTOM_RIGHT("Bottom-Right"),
        BOTTOM_LEFT("Bottom-Left"),
        TOP_RIGHT("Top-Right"),
        TOP_LEFT("Top-Left")
    }

    enum class IconShape(val label: String) {
        ORIGINAL("Original"),
        CIRCLE("Circle"),
        SQUIRCLE("Squircle"),
        ROUNDED_SQ("Rounded"),
        SQUARE("Square"),
        TEARDROP("Teardrop"),
        PEBBLE("Pebble"),
        COOKIE_4("Cookie 4"),
        COOKIE_7("Cookie 7"),
        ARCH("Arch"),
        CLOVER("Clover"),
        HEART("Heart"),
        STAR("Star"),
        DIAMOND("Diamond"),
        SHIELD("Shield");

        fun toPreviewShape(): AppIconManager.IconPreviewShape? = when (this) {
            ORIGINAL -> null
            CIRCLE -> AppIconManager.IconPreviewShape.CIRCLE
            SQUIRCLE -> AppIconManager.IconPreviewShape.SQUIRCLE
            ROUNDED_SQ -> AppIconManager.IconPreviewShape.ROUNDED
            SQUARE -> AppIconManager.IconPreviewShape.SQUARE
            TEARDROP -> AppIconManager.IconPreviewShape.TEARDROP
            PEBBLE -> AppIconManager.IconPreviewShape.PEBBLE
            COOKIE_4 -> AppIconManager.IconPreviewShape.COOKIE_4
            COOKIE_7 -> AppIconManager.IconPreviewShape.COOKIE_7
            ARCH -> AppIconManager.IconPreviewShape.ARCH
            CLOVER -> AppIconManager.IconPreviewShape.CLOVER
            HEART -> AppIconManager.IconPreviewShape.HEART
            STAR -> AppIconManager.IconPreviewShape.STAR
            DIAMOND -> AppIconManager.IconPreviewShape.DIAMOND
            SHIELD -> AppIconManager.IconPreviewShape.SHIELD
        }
    }

    enum class ColorMode(val label: String) {
        ORIGINAL("Original"),
        TINT("Tint Wash"),
        DUOTONE("Duotone"),
        MONOCHROME("Mono")
    }

    enum class TrayStyle(val label: String) {
        NONE("None"),
        SOLID("Solid"),
        GRADIENT("Gradient"),
        AMOLED("AMOLED"),
        WHITE("White")
    }

    enum class IconEffect(val label: String) {
        NONE("None"),
        GLOSSY("Glossy"),
        FROSTED("Frosted"),
        SEPIA("Warm"),
        INVERT("Invert"),
        VIGNETTE("Vignette"),
        NEON_GLOW("Soft Glow")
    }

    private val VISIBLE_EFFECTS = listOf(
        IconEffect.NONE,
        IconEffect.GLOSSY,
        IconEffect.FROSTED,
        IconEffect.VIGNETTE,
        IconEffect.NEON_GLOW,
        IconEffect.SEPIA
    )

    private enum class StudioTab(val label: String) {
        SHAPE("Style"),
        COLOR("Color"),
        TRAY_FX("Tray"),
        BADGE("Badge")
    }

    enum class BorderStyle(val label: String) {
        SOLID("Solid")
    }

    data class Config(
        val badgeType: BadgeType = BadgeType.PLUS,
        val badgeCorner: BadgeCorner = BadgeCorner.BOTTOM_RIGHT,
        val badgeColor: Int = "#4253B4".toColorInt(),
        val badgeScale: Float = 1.0f,
        val shape: IconShape = IconShape.SQUIRCLE,
        val cornerRoundness: Float = 0.50f,
        val colorMode: ColorMode = ColorMode.ORIGINAL,
        val iconTintColor: Int = "#4253B4".toColorInt(),
        val tintStrength: Float = 0.55f,
        val hueShiftDeg: Float = 0f,
        val saturation: Float = 1.0f,
        val brightness: Float = 0f,
        val contrast: Float = 1.0f,
        val opacity: Float = 1.0f,
        val rotationDeg: Float = 0f,
        val offsetX: Float = 0f,
        val offsetY: Float = 0f,
        val flipHorizontal: Boolean = false,
        val trayStyle: TrayStyle = TrayStyle.NONE,
        val trayColor: Int = "#202430".toColorInt(),
        val trayColor2: Int = "#4253B4".toColorInt(),
        val gradientAngleDeg: Float = 135f,
        val effect: IconEffect = IconEffect.NONE,
        val shadowStrength: Float = 0f,
        val borderWidth: Float = 0f,
        val borderStyle: BorderStyle = BorderStyle.SOLID,
        val borderColor: Int = Color.WHITE,
        val iconScale: Float = 1.04f
    )

    private val COLOR_SWATCHES = intArrayOf(
        "#4253B4".toColorInt(), // Shizuku Indigo
        "#24262A".toColorInt(), // Charcoal
        "#FFFFFF".toColorInt(), // White
        "#5E4FA2".toColorInt(), // Lavender
        "#3B6E5C".toColorInt(), // Sage
        "#9E3E5C".toColorInt(), // Rose
        "#35556E".toColorInt(), // Slate
        "#C9821E".toColorInt(), // Amber
        "#1B7F71".toColorInt(), // Mint
        "#9E1E32".toColorInt(), // Crimson
        "#1C92A8".toColorInt(), // Ocean Cyan
        "#146C43".toColorInt(), // Emerald
        "#D95D48".toColorInt(), // Sunset
        "#C9A23F".toColorInt(), // Champagne Gold
        "#5D2678".toColorInt()  // Royal Plum
    )

    private data class StudioPreset(val name: String, val apply: (Config, Int) -> Config)

    private val PRESETS = listOf(
        StudioPreset("Classic") { cur, _ ->
            cur.copy(shape = IconShape.CIRCLE, colorMode = ColorMode.ORIGINAL, trayStyle = TrayStyle.NONE, effect = IconEffect.NONE, borderWidth = 0f, borderStyle = BorderStyle.SOLID, iconScale = 1.04f, offsetX = 0f, offsetY = 0f, flipHorizontal = false, saturation = 1f, brightness = 0f, contrast = 1f, hueShiftDeg = 0f, opacity = 1f, rotationDeg = 0f, shadowStrength = 0f)
        },
        StudioPreset("One UI") { cur, _ ->
            cur.copy(shape = IconShape.SQUIRCLE, colorMode = ColorMode.ORIGINAL, trayStyle = TrayStyle.NONE, effect = IconEffect.NONE, borderWidth = 0f, borderStyle = BorderStyle.SOLID, iconScale = 1.04f, offsetX = 0f, offsetY = 0f, flipHorizontal = false, rotationDeg = 0f, shadowStrength = 0f)
        },
        StudioPreset("Tonal") { cur, primary ->
            cur.copy(shape = IconShape.SQUIRCLE, colorMode = ColorMode.TINT, iconTintColor = primary, tintStrength = 0.22f, trayStyle = TrayStyle.SOLID, trayColor = ColorUtils.blendARGB(primary, Color.BLACK, 0.52f), effect = IconEffect.NONE, borderWidth = 0f, borderStyle = BorderStyle.SOLID, iconScale = 1.0f, shadowStrength = 0.18f)
        },
        StudioPreset("Cookie") { cur, primary ->
            cur.copy(shape = IconShape.COOKIE_7, colorMode = ColorMode.TINT, iconTintColor = primary, tintStrength = 0.20f, trayStyle = TrayStyle.SOLID, trayColor = primary, effect = IconEffect.FROSTED, borderWidth = 0f, borderStyle = BorderStyle.SOLID, iconScale = 1.02f, shadowStrength = 0.14f)
        },
        StudioPreset("Glass") { cur, primary ->
            cur.copy(shape = IconShape.ROUNDED_SQ, cornerRoundness = 0.62f, colorMode = ColorMode.ORIGINAL, trayStyle = TrayStyle.GRADIENT, trayColor = ColorUtils.blendARGB(primary, Color.WHITE, 0.30f), trayColor2 = ColorUtils.blendARGB(primary, Color.BLACK, 0.28f), effect = IconEffect.FROSTED, borderWidth = 1.5f, borderStyle = BorderStyle.SOLID, borderColor = Color.argb(170, 255, 255, 255), iconScale = 1.0f, opacity = 0.96f, shadowStrength = 0.20f)
        },
        StudioPreset("Clay") { cur, primary ->
            cur.copy(shape = IconShape.PEBBLE, colorMode = ColorMode.ORIGINAL, trayStyle = TrayStyle.SOLID, trayColor = ColorUtils.blendARGB(primary, Color.WHITE, 0.18f), effect = IconEffect.GLOSSY, shadowStrength = 0.28f, borderWidth = 0f, borderStyle = BorderStyle.SOLID, iconScale = 1.02f)
        },
        StudioPreset("Mono") { cur, _ ->
            cur.copy(shape = IconShape.CIRCLE, colorMode = ColorMode.MONOCHROME, trayStyle = TrayStyle.AMOLED, effect = IconEffect.NONE, borderWidth = 1.8f, borderStyle = BorderStyle.SOLID, borderColor = Color.argb(160, 255, 255, 255), iconScale = 1.02f, shadowStrength = 0f)
        },
        StudioPreset("Obsidian") { cur, _ ->
            cur.copy(shape = IconShape.SQUIRCLE, colorMode = ColorMode.ORIGINAL, trayStyle = TrayStyle.AMOLED, effect = IconEffect.VIGNETTE, borderWidth = 1.8f, borderStyle = BorderStyle.SOLID, borderColor = "#D4AF37".toColorInt(), contrast = 1.08f, iconScale = 1.02f, shadowStrength = 0.18f)
        }
    )

    fun loadCustomNativeIconBitmap(context: Context): Bitmap? {
        val f = File(context.filesDir, CUSTOM_NATIVE_ICON_FILE)
        if (!f.exists()) return null
        return runCatching { BitmapFactory.decodeFile(f.absolutePath) }.getOrNull()
    }

    fun clearCustomNativeIcon(context: Context) {
        runCatching { File(context.filesDir, CUSTOM_NATIVE_ICON_FILE).delete() }
    }

    private fun saveCustomNativeIconBitmap(context: Context, bmp: Bitmap) {
        runCatching {
            val f = File(context.filesDir, CUSTOM_NATIVE_ICON_FILE)
            FileOutputStream(f).use { out ->
                bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
        }
    }

    fun renderDefaultPlusBadgeIcon(context: Context, baseDrawable: Drawable?, sizePx: Int = 192): Bitmap {
        val primary = MaterialColors.getColor(context, androidx.appcompat.R.attr.colorPrimary, "#4253B4".toColorInt())
        return renderCustomIcon(
            context = context,
            baseDrawable = baseDrawable,
            cfg = Config(
                badgeType = BadgeType.PLUS,
                badgeCorner = BadgeCorner.BOTTOM_RIGHT,
                badgeColor = primary,
                badgeScale = 1.0f,
                shape = IconShape.ORIGINAL,
                colorMode = ColorMode.ORIGINAL,
                trayStyle = TrayStyle.NONE,
                shadowStrength = 0f,
                iconScale = 0.96f
            ),
            sizePx = sizePx
        )
    }

    fun loadBakedCustomIconFromApk(context: Context, packageName: String): Bitmap? = runCatching {
        val ai = context.packageManager.getApplicationInfo(packageName, 0)
        val apkPath = ai.sourceDir ?: return@runCatching null
        java.util.zip.ZipFile(apkPath).use { zip ->
            val entry = zip.getEntry("res/mipmap-xxxhdpi-v4/xtra_custom_icon.png") ?: return@use null
            zip.getInputStream(entry).use { BitmapFactory.decodeStream(it) }
        }
    }.getOrNull()

    /**
     * Loads the app's true unmodified icon straight from its APK resources, bypassing
     * Samsung Theme Park / One UI icon overlays that can poison [android.content.pm.PackageManager.getApplicationIcon].
     */
    fun loadUnmodifiedAppIcon(context: Context, packageName: String): Drawable? {
        val baked = loadBakedCustomIconFromApk(context, packageName)
        if (baked != null) {
            return BitmapDrawable(context.resources, baked)
        }
        val pm = context.packageManager
        val fromApkRes = runCatching {
            val ai = pm.getApplicationInfo(packageName, 0)
            if (ai.icon != 0) {
                pm.getResourcesForApplication(ai)
                    .getDrawableForDensity(ai.icon, android.util.DisplayMetrics.DENSITY_XXXHIGH, null)
            } else null
        }.getOrNull()
        return fromApkRes ?: runCatching { pm.getApplicationIcon(packageName) }.getOrNull()
    }

    fun markCustomIconOverride(packageName: String, overridden: Boolean) {
        val ed = ShizukuSettings.getPreferences()?.edit() ?: return
        if (overridden) ed.putBoolean("$PREF_STUDIO_OVERRIDE_PREFIX$packageName", true)
        else ed.remove("$PREF_STUDIO_OVERRIDE_PREFIX$packageName")
        ed.apply()
    }

    fun hasCustomIconOverride(packageName: String): Boolean =
        ShizukuSettings.getPreferences()?.getBoolean("$PREF_STUDIO_OVERRIDE_PREFIX$packageName", false) ?: false

    /**
     * Loads the cleanest un-badged source icon for a package:
     * - For a standalone `.xtra` clone, prefers the installed original package's raw APK icon
     *   (so editing badges in Icon Studio never double-badges on top of the previously baked icon).
     * - Bypasses Samsung Theme Park overlays using `getDrawableForDensity(..., DENSITY_XXXHIGH)`.
     */
    fun loadOriginalOrUnmodifiedAppIcon(context: Context, packageName: String): Drawable? {
        val pm = context.packageManager
        val origPkg = AppSpaceEngine.extractOriginalPackage(packageName)
        if (origPkg != packageName && origPkg.isNotBlank()) {
            val origDrawable = runCatching {
                val ai = pm.getApplicationInfo(origPkg, 0)
                if (ai.icon != 0) {
                    pm.getResourcesForApplication(ai)
                        .getDrawableForDensity(ai.icon, android.util.DisplayMetrics.DENSITY_XXXHIGH, null)
                } else null
            }.getOrNull() ?: runCatching { pm.getApplicationIcon(origPkg) }.getOrNull()
            if (origDrawable != null) return origDrawable
        }
        return loadUnmodifiedAppIcon(context, packageName)
    }

    /**
     * Returns a razor-sharp display bitmap for XtraSpace tabs, grid tiles, App Info, and floating bubble:
     * - If the user has NOT overridden the icon after rebuilding, reads the baked 512px `xtra_custom_icon.png`
     *   straight from the APK (zero Theme Park blur, zero double-badging).
     * - If overridden in Icon Studio (or for intact sandbox clones), renders the raw source icon with the
     *   latest saved [Config] & badge!
     */
    fun loadCrispCloneDisplayBitmap(
        context: Context,
        packageName: String,
        sizePx: Int = 256,
        fallbackEyeColor: Int = Color.parseColor("#6B7AE8")
    ): Bitmap? {
        val safe = sizePx.coerceIn(64, 512)
        if (!hasCustomIconOverride(packageName)) {
            val baked = loadBakedCustomIconFromApk(context, packageName)
            if (baked != null) {
                return if (baked.width == safe && baked.height == safe) {
                    baked
                } else {
                    Bitmap.createScaledBitmap(baked, safe, safe, true)
                }
            }
        }
        val rawDrawable = loadOriginalOrUnmodifiedAppIcon(context, packageName)
        if (rawDrawable != null) {
            val cfg = loadConfigForPackage(packageName)
            return renderCustomIcon(context, rawDrawable, cfg, safe)
        }
        return renderUprightCatFallback(context, fallbackEyeColor, safe)
    }

    fun loadConfigForPackage(packageName: String): Config {
        val raw = ShizukuSettings.getPreferences()?.getString("$PREF_STUDIO_PER_APP_PREFIX$packageName", null)
            ?: return Config(badgeType = BadgeType.PLUS)
        return parseConfigJson(raw)
    }

    fun saveConfigForPackage(packageName: String, cfg: Config) {
        ShizukuSettings.getPreferences()?.edit()
            ?.putString("$PREF_STUDIO_PER_APP_PREFIX$packageName", serializeConfigJson(cfg))
            ?.apply()
    }

    fun clearConfigForPackage(packageName: String) {
        ShizukuSettings.getPreferences()?.edit()?.remove("$PREF_STUDIO_PER_APP_PREFIX$packageName")?.apply()
    }

    fun loadSavedConfig(): Config {
        val raw = ShizukuSettings.getPreferences()?.getString(PREF_STUDIO_CONFIG, null) ?: return Config()
        return parseConfigJson(raw)
    }

    private inline fun <reified E : Enum<E>> safeEnum(name: String?, fallback: E): E {
        if (name.isNullOrBlank()) return fallback
        return runCatching { enumValueOf<E>(name) }.getOrDefault(fallback)
    }

    private fun parseConfigJson(raw: String): Config {
        return runCatching {
            val o = JSONObject(raw)
            val rawShape = o.optString("shape", IconShape.SQUIRCLE.name)
            val shape = if (rawShape == "HEXAGON") IconShape.COOKIE_7 else safeEnum(rawShape, IconShape.SQUIRCLE)
            Config(
                badgeType = safeEnum(o.optString("badgeType"), BadgeType.PLUS),
                badgeCorner = safeEnum(o.optString("badgeCorner"), BadgeCorner.BOTTOM_RIGHT),
                badgeColor = o.optInt("badgeColor", "#4253B4".toColorInt()),
                badgeScale = o.optDouble("badgeScale", 1.0).toFloat().coerceIn(0.6f, 1.35f),
                shape = shape,
                cornerRoundness = o.optDouble("cornerRoundness", 0.50).toFloat().coerceIn(0.18f, 0.96f),
                colorMode = safeEnum(o.optString("colorMode"), ColorMode.ORIGINAL),
                iconTintColor = o.optInt("iconTintColor", "#4253B4".toColorInt()),
                tintStrength = o.optDouble("tintStrength", 0.55).toFloat().coerceIn(0f, 1f),
                hueShiftDeg = o.optDouble("hueShiftDeg", 0.0).toFloat().coerceIn(-180f, 180f),
                saturation = o.optDouble("saturation", 1.0).toFloat().coerceIn(0f, 2f),
                brightness = o.optDouble("brightness", 0.0).toFloat().coerceIn(-0.45f, 0.45f),
                contrast = o.optDouble("contrast", 1.0).toFloat().coerceIn(0.5f, 1.8f),
                opacity = o.optDouble("opacity", 1.0).toFloat().coerceIn(0.3f, 1f),
                rotationDeg = o.optDouble("rotationDeg", 0.0).toFloat().coerceIn(-45f, 45f),
                offsetX = o.optDouble("offsetX", 0.0).toFloat().coerceIn(-0.25f, 0.25f),
                offsetY = o.optDouble("offsetY", 0.0).toFloat().coerceIn(-0.25f, 0.25f),
                flipHorizontal = o.optBoolean("flipHorizontal", false),
                trayStyle = safeEnum(o.optString("trayStyle"), TrayStyle.NONE),
                trayColor = o.optInt("trayColor", "#202430".toColorInt()),
                trayColor2 = o.optInt("trayColor2", "#4253B4".toColorInt()),
                gradientAngleDeg = o.optDouble("gradientAngleDeg", 135.0).toFloat().coerceIn(0f, 360f),
                effect = safeEnum(o.optString("effect"), IconEffect.NONE),
                shadowStrength = o.optDouble("shadowStrength", 0.0).toFloat().coerceIn(0f, 1f),
                borderWidth = o.optDouble("borderWidth", 0.0).toFloat().coerceIn(0f, 12f),
                borderStyle = safeEnum(o.optString("borderStyle"), BorderStyle.SOLID),
                borderColor = o.optInt("borderColor", Color.WHITE),
                iconScale = o.optDouble("iconScale", 1.04).toFloat().coerceIn(0.55f, 1.35f)
            )
        }.getOrDefault(Config())
    }

    private fun serializeConfigJson(cfg: Config): String {
        return JSONObject().apply {
            put("badgeType", cfg.badgeType.name)
            put("badgeCorner", cfg.badgeCorner.name)
            put("badgeColor", cfg.badgeColor)
            put("badgeScale", cfg.badgeScale.toDouble())
            put("shape", cfg.shape.name)
            put("cornerRoundness", cfg.cornerRoundness.toDouble())
            put("colorMode", cfg.colorMode.name)
            put("iconTintColor", cfg.iconTintColor)
            put("tintStrength", cfg.tintStrength.toDouble())
            put("hueShiftDeg", cfg.hueShiftDeg.toDouble())
            put("saturation", cfg.saturation.toDouble())
            put("brightness", cfg.brightness.toDouble())
            put("contrast", cfg.contrast.toDouble())
            put("opacity", cfg.opacity.toDouble())
            put("rotationDeg", cfg.rotationDeg.toDouble())
            put("offsetX", cfg.offsetX.toDouble())
            put("offsetY", cfg.offsetY.toDouble())
            put("flipHorizontal", cfg.flipHorizontal)
            put("trayStyle", cfg.trayStyle.name)
            put("trayColor", cfg.trayColor)
            put("trayColor2", cfg.trayColor2)
            put("gradientAngleDeg", cfg.gradientAngleDeg.toDouble())
            put("effect", cfg.effect.name)
            put("shadowStrength", cfg.shadowStrength.toDouble())
            put("borderWidth", cfg.borderWidth.toDouble())
            put("borderStyle", cfg.borderStyle.name)
            put("borderColor", cfg.borderColor)
            put("iconScale", cfg.iconScale.toDouble())
        }.toString()
    }

    private fun saveConfig(cfg: Config) {
        ShizukuSettings.getPreferences()?.edit()?.putString(PREF_STUDIO_CONFIG, serializeConfigJson(cfg))?.apply()
    }

    fun renderCustomIcon(context: Context, baseDrawable: Drawable?, cfg: Config, sizePx: Int = 384): Bitmap {
        val safeSize = sizePx.coerceIn(64, 512)
        val out = Bitmap.createBitmap(safeSize, safeSize, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val s = safeSize.toFloat()

        // Fit tightly edge-to-edge inside the selected shape with zero gaps by default.
        // Only reserve minimal halo margin when drop shadow or neon glow is enabled.
        val needsHalo = cfg.shadowStrength > 0.05f || cfg.effect == IconEffect.NEON_GLOW
        val inset = if (needsHalo) s * 0.045f else 0f
        val rect = RectF(inset, inset, s - inset, s - inset)
        val effectiveMaskShape = if (cfg.shape == IconShape.ORIGINAL) IconShape.SQUIRCLE else cfg.shape
        val shapePath = buildShapePath(effectiveMaskShape, rect, cfg.cornerRoundness)

        // 0. Drop Shadow or Neon Glow behind the icon contour
        if (cfg.effect == IconEffect.NEON_GLOW) {
            val glowColor = if (cfg.borderWidth > 0.5f) cfg.borderColor else cfg.iconTintColor
            for (pass in 3 downTo 1) {
                val gp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = ColorUtils.setAlphaComponent(glowColor, 55 + pass * 18)
                    style = Paint.Style.STROKE
                    strokeWidth = s * (0.018f * pass)
                }
                canvas.drawPath(shapePath, gp)
            }
        } else if (cfg.shadowStrength > 0.05f && cfg.shape != IconShape.ORIGINAL) {
            val alpha = (cfg.shadowStrength.coerceIn(0f, 1f) * 115f).toInt()
            val shPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(alpha, 0, 0, 0)
                style = Paint.Style.FILL
            }
            canvas.save()
            canvas.translate(0f, s * 0.024f)
            canvas.drawPath(shapePath, shPaint)
            canvas.restore()
        }

        // 1. Render clipped base icon + tray + filters into offscreen layer
        val baseLayer = Bitmap.createBitmap(safeSize, safeSize, Bitmap.Config.ARGB_8888)
        val bgCanvas = Canvas(baseLayer)

        val trayPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        when (cfg.trayStyle) {
            TrayStyle.NONE -> Unit
            TrayStyle.SOLID -> {
                trayPaint.color = cfg.trayColor
                bgCanvas.drawPath(shapePath, trayPaint)
            }
            TrayStyle.GRADIENT -> {
                val rad = Math.toRadians(cfg.gradientAngleDeg.toDouble())
                val dx = (cos(rad) * rect.width() * 0.5f).toFloat()
                val dy = (sin(rad) * rect.height() * 0.5f).toFloat()
                trayPaint.shader = LinearGradient(
                    rect.centerX() - dx, rect.centerY() - dy,
                    rect.centerX() + dx, rect.centerY() + dy,
                    cfg.trayColor, cfg.trayColor2, Shader.TileMode.CLAMP
                )
                bgCanvas.drawPath(shapePath, trayPaint)
            }
            TrayStyle.AMOLED -> {
                trayPaint.color = "#08090C".toColorInt()
                bgCanvas.drawPath(shapePath, trayPaint)
            }
            TrayStyle.WHITE -> {
                trayPaint.color = Color.WHITE
                bgCanvas.drawPath(shapePath, trayPaint)
            }
        }

        if (baseDrawable != null) {
            val iconBmp = drawableToBitmap(baseDrawable, safeSize)
            val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            iconPaint.alpha = (cfg.opacity.coerceIn(0.3f, 1f) * 255f).toInt()

            val cm = when (cfg.colorMode) {
                ColorMode.ORIGINAL -> buildHsbMatrix(cfg.hueShiftDeg, cfg.saturation, cfg.brightness, cfg.contrast)
                ColorMode.MONOCHROME -> ColorMatrix().apply {
                    setSaturation(0f)
                    if (cfg.contrast != 1f) postConcat(buildContrastMatrix(cfg.contrast))
                }
                else -> null
            }

            if (cfg.effect == IconEffect.SEPIA && cm != null) {
                cm.postConcat(ColorMatrix(
                    floatArrayOf(
                        0.393f, 0.769f, 0.189f, 0f, 0f,
                        0.349f, 0.686f, 0.168f, 0f, 0f,
                        0.272f, 0.534f, 0.131f, 0f, 0f,
                        0f, 0f, 0f, 1f, 0f
                    )
                ))
            } else if (cfg.effect == IconEffect.INVERT && cm != null) {
                cm.postConcat(ColorMatrix(
                    floatArrayOf(
                        -1f, 0f, 0f, 0f, 255f,
                        0f, -1f, 0f, 0f, 255f,
                        0f, 0f, -1f, 0f, 255f,
                        0f, 0f, 0f, 1f, 0f
                    )
                ))
            }

            when (cfg.colorMode) {
                ColorMode.TINT -> {
                    val alphaTint = Color.argb(
                        (cfg.tintStrength.coerceIn(0f, 1f) * 255).toInt(),
                        Color.red(cfg.iconTintColor),
                        Color.green(cfg.iconTintColor),
                        Color.blue(cfg.iconTintColor)
                    )
                    iconPaint.colorFilter = PorterDuffColorFilter(alphaTint, PorterDuff.Mode.SRC_ATOP)
                }
                ColorMode.DUOTONE -> {
                    iconPaint.colorFilter = PorterDuffColorFilter(cfg.iconTintColor, PorterDuff.Mode.SRC_IN)
                }
                else -> if (cm != null) {
                    iconPaint.colorFilter = ColorMatrixColorFilter(cm)
                }
            }

            val scaledSize = rect.width() * cfg.iconScale.coerceIn(0.55f, 1.35f)
            val dx = cfg.offsetX.coerceIn(-0.25f, 0.25f) * rect.width()
            val dy = cfg.offsetY.coerceIn(-0.25f, 0.25f) * rect.height()
            val left = (s - scaledSize) * 0.5f + dx
            val top = (s - scaledSize) * 0.5f + dy
            val dst = RectF(left, top, left + scaledSize, top + scaledSize)
            bgCanvas.save()
            if (cfg.rotationDeg != 0f) {
                bgCanvas.rotate(cfg.rotationDeg, s * 0.5f, s * 0.5f)
            }
            if (cfg.flipHorizontal) {
                bgCanvas.scale(-1f, 1f, s * 0.5f, s * 0.5f)
            }
            iconPaint.isDither = true
            bgCanvas.drawBitmap(iconBmp, null, dst, iconPaint)
            bgCanvas.restore()
        }

        // Visual FX overlays
        when (cfg.effect) {
            IconEffect.GLOSSY -> {
                val glossPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    shader = LinearGradient(
                        0f, rect.top, 0f, rect.centerY() + rect.height() * 0.1f,
                        Color.argb(120, 255, 255, 255), Color.argb(0, 255, 255, 255),
                        Shader.TileMode.CLAMP
                    )
                }
                bgCanvas.drawOval(
                    RectF(rect.left - rect.width() * 0.2f, rect.top - rect.height() * 0.1f, rect.right + rect.width() * 0.2f, rect.centerY() + rect.height() * 0.06f),
                    glossPaint
                )
            }
            IconEffect.VIGNETTE -> {
                val vigPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    shader = RadialGradient(
                        rect.centerX(), rect.centerY(), rect.width() * 0.62f,
                        intArrayOf(Color.TRANSPARENT, Color.argb(150, 0, 0, 0)),
                        floatArrayOf(0.5f, 1f),
                        Shader.TileMode.CLAMP
                    )
                }
                bgCanvas.drawRect(rect, vigPaint)
            }
            else -> Unit
        }

        if (cfg.shape != IconShape.ORIGINAL || cfg.trayStyle != TrayStyle.NONE) {
            val maskPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
                color = Color.WHITE
            }
            val maskBmp = Bitmap.createBitmap(safeSize, safeSize, Bitmap.Config.ARGB_8888)
            val mc = Canvas(maskBmp)
            mc.drawPath(shapePath, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE })
            bgCanvas.drawBitmap(maskBmp, 0f, 0f, maskPaint)
        }

        canvas.drawBitmap(baseLayer, 0f, 0f, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG))

        if (cfg.effect == IconEffect.FROSTED) {
            val rimW = s * 0.018f
            val innerRect = RectF(rect.left + rimW, rect.top + rimW, rect.right - rimW, rect.bottom - rimW)
            val innerPath = buildShapePath(effectiveMaskShape, innerRect, cfg.cornerRoundness)
            canvas.drawPath(innerPath, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = rimW
                color = Color.argb(130, 255, 255, 255)
            })
        }

        // 2. Clean Material 3 single outer rim (no double or dashed borders)
        if (cfg.borderWidth > 0.5f) {
            val bw = (cfg.borderWidth.coerceIn(0f, 8f) / 100f) * s
            val borderRect = RectF(rect.left + bw * 0.5f, rect.top + bw * 0.5f, rect.right - bw * 0.5f, rect.bottom - bw * 0.5f)
            val borderPath = buildShapePath(effectiveMaskShape, borderRect, cfg.cornerRoundness)
            val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = bw
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
                color = cfg.borderColor
            }
            canvas.drawPath(borderPath, borderPaint)
        }

        // 3. Standalone thick bubbly corner badge (NO circle disk around the shapes!)
        if (cfg.badgeType != BadgeType.PLAIN) {
            drawStandaloneBubblyBadge(canvas, s, cfg)
        }

        return out
    }

    private fun buildShapePath(shape: IconShape, r: RectF, roundness: Float): Path {
        val ps = shape.toPreviewShape() ?: return Path().apply { addRect(r, Path.Direction.CW) }
        val roundOverride = when (shape) {
            IconShape.ROUNDED_SQ -> roundness
            IconShape.SQUARE -> (roundness * 0.56f).coerceIn(0.18f, 0.52f)
            else -> null
        }
        return AppIconManager.buildShapePath(ps, r, roundOverride)
    }

    /**
     * Draws a crisp white-outlined, softly shadowed, THICK & BUBBLY standalone badge shape
     * with NO circle disk behind it — matching the user's rounded-point curved-edge style.
     */
    private fun drawBadgeShapeWithRim(
        canvas: Canvas,
        path: Path,
        fillColor: Int,
        rimWidth: Float,
        shadowOffsetY: Float
    ) {
        // Soft drop shadow hugging the exact badge silhouette
        canvas.save()
        canvas.translate(0f, shadowOffsetY)
        canvas.drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(72, 0, 0, 0)
            style = Paint.Style.FILL_AND_STROKE
            strokeWidth = rimWidth * 1.05f
            strokeJoin = Paint.Join.ROUND
            strokeCap = Paint.Cap.ROUND
        })
        canvas.restore()

        // Thick bubbly white outer outline
        canvas.drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.FILL_AND_STROKE
            strokeWidth = rimWidth
            strokeJoin = Paint.Join.ROUND
            strokeCap = Paint.Cap.ROUND
        })

        // Filled curved badge body in the chosen color
        canvas.drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = fillColor
            style = Paint.Style.FILL_AND_STROKE
            strokeWidth = rimWidth * 0.22f
            strokeJoin = Paint.Join.ROUND
            strokeCap = Paint.Cap.ROUND
        })
    }

    /**
     * Renders an Android 108dp adaptive-icon `<foreground>` bitmap (`512×512`) where the app artwork
     * fills the circle nicely (~58%) and the customised corner badge sits cleanly **inside** the
     * 66.7% (`72dp`) circular safe zone so Samsung Theme Park, One UI, and Pixel masks never clip it.
     */
    fun renderAdaptiveForegroundIcon(
        context: Context,
        baseDrawable: Drawable?,
        cfg: Config,
        sizePx: Int = 512
    ): Bitmap {
        val safeSize = sizePx.coerceIn(192, 512)
        val out = Bitmap.createBitmap(safeSize, safeSize, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val s = safeSize.toFloat()

        // 1. Render base icon WITHOUT badge at crisp resolution, then place at 56% centered inside 108dp canvas
        val unbadgedCfg = cfg.copy(badgeType = BadgeType.PLAIN)
        val core = renderCustomIcon(context, baseDrawable, unbadgedCfg, safeSize)
        val coreSize = s * 0.56f
        val left = (s - coreSize) * 0.5f
        val top = (s - coreSize) * 0.5f
        canvas.drawBitmap(
            core,
            null,
            RectF(left, top, left + coreSize, top + coreSize),
            Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        )

        // 2. Draw customised corner badge tucked snugly INSIDE the 66.7% circular mask (r <= 0.312s from center)
        if (cfg.badgeType != BadgeType.PLAIN) {
            drawStandaloneBubblyBadge(canvas, s, cfg, adaptiveSafeZone = true)
        }
        return out
    }

    private fun drawStandaloneBubblyBadge(canvas: Canvas, s: Float, cfg: Config, adaptiveSafeZone: Boolean = false) {
        val scale = cfg.badgeScale.coerceIn(0.6f, 1.35f)
        val isXtraPill = cfg.badgeType == BadgeType.XTRA

        val r = if (adaptiveSafeZone) {
            s * (if (isXtraPill) 0.088f else 0.098f) * scale.coerceIn(0.75f, 1.15f)
        } else {
            s * 0.165f * scale
        }
        val halfW = if (isXtraPill) r * 1.55f else r
        val halfH = if (isXtraPill) r * 0.85f else r

        val cx: Float
        val cy: Float
        if (adaptiveSafeZone) {
            // Pull badge inward so its outermost rim stays well inside r = 0.315 * s from center (never clipped by 72dp circle!)
            val center = s * 0.5f
            val dx = if (isXtraPill) s * 0.128f else s * 0.155f
            val dy = if (isXtraPill) s * 0.165f else s * 0.155f
            cx = when (cfg.badgeCorner) {
                BadgeCorner.BOTTOM_RIGHT, BadgeCorner.TOP_RIGHT -> center + dx
                BadgeCorner.BOTTOM_LEFT, BadgeCorner.TOP_LEFT -> center - dx
            }
            cy = when (cfg.badgeCorner) {
                BadgeCorner.BOTTOM_RIGHT, BadgeCorner.BOTTOM_LEFT -> center + dy
                BadgeCorner.TOP_RIGHT, BadgeCorner.TOP_LEFT -> center - dy
            }
        } else {
            val margin = s * 0.048f
            cx = when (cfg.badgeCorner) {
                BadgeCorner.BOTTOM_RIGHT, BadgeCorner.TOP_RIGHT -> s - margin - halfW
                BadgeCorner.BOTTOM_LEFT, BadgeCorner.TOP_LEFT -> margin + halfW
            }
            cy = when (cfg.badgeCorner) {
                BadgeCorner.BOTTOM_RIGHT, BadgeCorner.BOTTOM_LEFT -> s - margin - halfH
                BadgeCorner.TOP_RIGHT, BadgeCorner.TOP_LEFT -> margin + halfH
            }
        }

        val fillColor = cfg.badgeColor
        val contrastColor = if (ColorUtils.calculateLuminance(fillColor) > 0.56) "#181A20".toColorInt() else Color.WHITE
        val rimW = r * 0.34f
        val shadowY = r * 0.12f

        when (cfg.badgeType) {
            BadgeType.STAR -> {
                // Thick, round-pointed, curved-edge, bubbly standalone 5-point star (NO circle!)
                val star = Path()
                AppIconManager.addBubblyStarPath(star, cx, cy, r * 0.98f, innerFactor = 0.56f, roundness = 0.44f)
                drawBadgeShapeWithRim(canvas, star, fillColor, rimW, shadowY)
            }
            BadgeType.HEART -> {
                val hs = r * 0.94f
                drawBadgeShapeWithRim(canvas, buildHeartPath(cx, cy + r * 0.03f, hs), fillColor, rimW * 0.86f, shadowY)
            }
            BadgeType.DIAMOND -> {
                // Faceted brilliant-cut gem diamond (flat crown table, sloped shoulders, sharp culet)
                val ds = r * 0.96f
                val gem = buildGemDiamondPath(cx, cy, ds)
                drawBadgeShapeWithRim(canvas, gem, fillColor, rimW * 0.85f, shadowY)
                val facetPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = ColorUtils.setAlphaComponent(contrastColor, 150)
                    style = Paint.Style.STROKE
                    strokeWidth = (ds * 0.095f).coerceAtLeast(1.4f)
                    strokeCap = Paint.Cap.ROUND
                    strokeJoin = Paint.Join.ROUND
                }
                canvas.drawPath(buildGemDiamondFacetsPath(cx, cy, ds), facetPaint)
            }
            BadgeType.BUTTERFLY -> {
                // Plump bubbly standalone butterfly silhouette (NO circle!)
                val bs = r * 0.82f
                val bfly = Path().apply {
                    addOval(RectF(cx - bs * 1.02f, cy - bs * 0.78f, cx - bs * 0.02f, cy + bs * 0.10f), Path.Direction.CW)
                    addOval(RectF(cx + bs * 0.02f, cy - bs * 0.78f, cx + bs * 1.02f, cy + bs * 0.10f), Path.Direction.CW)
                    addOval(RectF(cx - bs * 0.76f, cy - bs * 0.04f, cx - bs * 0.02f, cy + bs * 0.76f), Path.Direction.CW)
                    addOval(RectF(cx + bs * 0.02f, cy - bs * 0.04f, cx + bs * 0.76f, cy + bs * 0.76f), Path.Direction.CW)
                    addRoundRect(RectF(cx - bs * 0.16f, cy - bs * 0.62f, cx + bs * 0.16f, cy + bs * 0.72f), bs * 0.16f, bs * 0.16f, Path.Direction.CW)
                }
                drawBadgeShapeWithRim(canvas, bfly, fillColor, rimW * 0.88f, shadowY)
            }
            BadgeType.LOCK -> {
                // Thick rounded bubbly padlock (NO circle!)
                val ls = r * 0.74f
                val shackle = Path().apply {
                    addArc(RectF(cx - ls * 0.52f, cy - ls * 1.00f, cx + ls * 0.52f, cy + ls * 0.06f), 180f, 180f)
                }
                val body = Path().apply {
                    addRoundRect(RectF(cx - ls * 0.82f, cy - ls * 0.24f, cx + ls * 0.82f, cy + ls * 0.92f), ls * 0.34f, ls * 0.34f, Path.Direction.CW)
                }
                // Shadow & white rim for shackle + body
                canvas.save()
                canvas.translate(0f, shadowY)
                canvas.drawPath(shackle, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.argb(70, 0, 0, 0); style = Paint.Style.STROKE; strokeWidth = ls * 0.62f; strokeCap = Paint.Cap.ROUND
                })
                canvas.restore()
                canvas.drawPath(shackle, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.WHITE; style = Paint.Style.STROKE; strokeWidth = ls * 0.60f; strokeCap = Paint.Cap.ROUND
                })
                drawBadgeShapeWithRim(canvas, body, fillColor, rimW * 0.85f, shadowY)
                canvas.drawPath(shackle, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = fillColor; style = Paint.Style.STROKE; strokeWidth = ls * 0.30f; strokeCap = Paint.Cap.ROUND
                })
                // Tiny cute keyhole dot
                canvas.drawCircle(cx, cy + ls * 0.32f, ls * 0.16f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = contrastColor })
            }
            BadgeType.BOLT -> {
                // Thick rounded curved lightning bolt (NO circle!)
                val zs = r * 0.86f
                val bolt = Path().apply {
                    moveTo(cx + zs * 0.18f, cy - zs * 0.92f)
                    lineTo(cx - zs * 0.60f, cy + zs * 0.08f)
                    lineTo(cx + zs * 0.02f, cy + zs * 0.08f)
                    lineTo(cx - zs * 0.18f, cy + zs * 0.92f)
                    lineTo(cx + zs * 0.60f, cy - zs * 0.08f)
                    lineTo(cx - zs * 0.02f, cy - zs * 0.08f)
                    close()
                }
                drawBadgeShapeWithRim(canvas, bolt, fillColor, rimW * 1.1f, shadowY)
            }
            BadgeType.LEAF -> {
                // True botanical leaf with pointed tip, petiole stem & delicate veins
                val fs = r * 0.96f
                val leaf = buildBotanicalLeafPath(cx, cy, fs)
                val stem = buildLeafStemPath(cx, cy, fs)
                canvas.save()
                canvas.translate(0f, shadowY)
                canvas.drawPath(stem, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.argb(72, 0, 0, 0); style = Paint.Style.STROKE; strokeWidth = fs * 0.34f; strokeCap = Paint.Cap.ROUND
                })
                canvas.restore()
                canvas.drawPath(stem, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.WHITE; style = Paint.Style.STROKE; strokeWidth = fs * 0.32f; strokeCap = Paint.Cap.ROUND
                })
                drawBadgeShapeWithRim(canvas, leaf, fillColor, rimW * 0.86f, shadowY)
                canvas.drawPath(stem, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = fillColor; style = Paint.Style.STROKE; strokeWidth = (fs * 0.14f).coerceAtLeast(1.8f); strokeCap = Paint.Cap.ROUND
                })
                canvas.drawPath(buildLeafVeinsPath(cx, cy, fs), Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = ColorUtils.setAlphaComponent(contrastColor, 175)
                    style = Paint.Style.STROKE
                    strokeWidth = (fs * 0.095f).coerceAtLeast(1.3f)
                    strokeCap = Paint.Cap.ROUND
                    strokeJoin = Paint.Join.ROUND
                })
            }
            BadgeType.SPARKLE -> {
                val ss = r * 0.94f
                val sp = Path().apply {
                    moveTo(cx, cy - ss)
                    quadTo(cx + ss * 0.26f, cy - ss * 0.26f, cx + ss, cy)
                    quadTo(cx + ss * 0.26f, cy + ss * 0.26f, cx, cy + ss)
                    quadTo(cx - ss * 0.26f, cy + ss * 0.26f, cx - ss, cy)
                    quadTo(cx - ss * 0.26f, cy - ss * 0.26f, cx, cy - ss)
                    close()
                }
                drawBadgeShapeWithRim(canvas, sp, fillColor, rimW * 1.0f, shadowY)
            }
            BadgeType.PAW -> {
                val ps = r * 0.94f
                drawBadgeShapeWithRim(canvas, buildPawPath(cx, cy, ps), fillColor, rimW * 0.82f, shadowY)
            }
            BadgeType.CROWN -> {
                val cs = r * 0.94f
                drawBadgeShapeWithRim(canvas, buildCrownPath(cx, cy, cs), fillColor, rimW * 0.84f, shadowY)
                canvas.drawLine(
                    cx - cs * 0.60f, cy + cs * 0.34f,
                    cx + cs * 0.60f, cy + cs * 0.34f,
                    Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = ColorUtils.setAlphaComponent(contrastColor, 170)
                        style = Paint.Style.STROKE
                        strokeWidth = (cs * 0.11f).coerceAtLeast(1.4f)
                        strokeCap = Paint.Cap.ROUND
                    }
                )
            }
            BadgeType.MOON -> {
                val ms = r * 0.92f
                drawBadgeShapeWithRim(canvas, buildCrescentMoonPath(cx, cy, ms), fillColor, rimW * 0.88f, shadowY)
            }
            BadgeType.GHOST -> {
                val gs = r * 0.90f
                drawBadgeShapeWithRim(canvas, buildGhostPath(cx, cy, gs), fillColor, rimW * 0.86f, shadowY)
                val eyePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = contrastColor
                    style = Paint.Style.FILL
                }
                canvas.drawOval(RectF(cx - gs * 0.40f, cy - gs * 0.34f, cx - gs * 0.12f, cy + gs * 0.04f), eyePaint)
                canvas.drawOval(RectF(cx + gs * 0.12f, cy - gs * 0.34f, cx + gs * 0.40f, cy + gs * 0.04f), eyePaint)
            }
            BadgeType.SHIELD -> {
                val sh = r * 0.92f
                drawBadgeShapeWithRim(canvas, buildShieldPath(cx, cy, sh), fillColor, rimW * 0.86f, shadowY)
            }
            BadgeType.FLAME -> {
                val fl = r * 0.94f
                drawBadgeShapeWithRim(canvas, buildFlameOuterPath(cx, cy, fl), fillColor, rimW * 0.86f, shadowY)
                canvas.drawPath(buildFlameInnerPath(cx, cy, fl), Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = ColorUtils.setAlphaComponent(contrastColor, 195)
                    style = Paint.Style.FILL
                })
            }
            BadgeType.PLUS -> {
                // Chunky bubbly standalone "+" (NO circle!)
                val arm = r * 0.68f
                val strokeW = r * 0.48f
                val p = Path().apply {
                    moveTo(cx - arm, cy); lineTo(cx + arm, cy)
                    moveTo(cx, cy - arm); lineTo(cx, cy + arm)
                }
                canvas.save()
                canvas.translate(0f, shadowY)
                canvas.drawPath(p, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.argb(70, 0, 0, 0); style = Paint.Style.STROKE; strokeWidth = strokeW + rimW; strokeCap = Paint.Cap.ROUND
                })
                canvas.restore()
                canvas.drawPath(p, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.WHITE; style = Paint.Style.STROKE; strokeWidth = strokeW + rimW; strokeCap = Paint.Cap.ROUND
                })
                canvas.drawPath(p, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = fillColor; style = Paint.Style.STROKE; strokeWidth = strokeW; strokeCap = Paint.Cap.ROUND
                })
            }
            BadgeType.CROSS -> {
                // Chunky bubbly standalone "×" (NO circle!)
                val arm = r * 0.56f
                val strokeW = r * 0.46f
                val p = Path().apply {
                    moveTo(cx - arm, cy - arm); lineTo(cx + arm, cy + arm)
                    moveTo(cx + arm, cy - arm); lineTo(cx - arm, cy + arm)
                }
                canvas.save()
                canvas.translate(0f, shadowY)
                canvas.drawPath(p, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.argb(70, 0, 0, 0); style = Paint.Style.STROKE; strokeWidth = strokeW + rimW; strokeCap = Paint.Cap.ROUND
                })
                canvas.restore()
                canvas.drawPath(p, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.WHITE; style = Paint.Style.STROKE; strokeWidth = strokeW + rimW; strokeCap = Paint.Cap.ROUND
                })
                canvas.drawPath(p, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = fillColor; style = Paint.Style.STROKE; strokeWidth = strokeW; strokeCap = Paint.Cap.ROUND
                })
            }
            BadgeType.TWO -> {
                // Chunky bubbly standalone "2" with white contour (NO circle!)
                val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    typeface = Typeface.create("sans-serif-rounded", Typeface.BOLD)
                    textAlign = Paint.Align.CENTER
                    textSize = r * 1.85f
                    strokeJoin = Paint.Join.ROUND
                    strokeCap = Paint.Cap.ROUND
                }
                val fm = tp.fontMetrics
                val baseY = cy - (fm.ascent + fm.descent) * 0.5f
                tp.color = Color.argb(70, 0, 0, 0); tp.style = Paint.Style.STROKE; tp.strokeWidth = rimW * 1.25f
                canvas.drawText("2", cx, baseY + shadowY, tp)
                tp.color = Color.WHITE; tp.style = Paint.Style.STROKE; tp.strokeWidth = rimW * 1.2f
                canvas.drawText("2", cx, baseY, tp)
                tp.color = fillColor; tp.style = Paint.Style.FILL
                canvas.drawText("2", cx, baseY, tp)
            }
            BadgeType.XTRA -> {
                // Chunky rounded pill-free "xtra" wordmark with crisp white contour!
                val badgeRect = RectF(cx - halfW, cy - halfH, cx + halfW, cy + halfH)
                drawChunkyXtraInRect(canvas, badgeRect, Color.argb(70, 0, 0, 0), extraStroke = rimW * 0.95f, dy = shadowY)
                drawChunkyXtraInRect(canvas, badgeRect, Color.WHITE, extraStroke = rimW * 0.95f, dy = 0f)
                drawChunkyXtraInRect(canvas, badgeRect, fillColor, extraStroke = 0f, dy = 0f)
            }
            BadgeType.PLAIN -> Unit
        }
    }

    // ---- Shared Crisp Vector Paths for Badges & Monochrome Quick Settings Tiles ----

    private fun buildHeartPath(cx: Float, cy: Float, s: Float): Path = Path().apply {
        // Bold, plump, symmetrical Material-style heart with a deep crisp upper cleft
        moveTo(cx, cy + s * 0.84f)
        cubicTo(cx - s * 0.22f, cy + s * 0.66f, cx - s * 0.96f, cy + s * 0.24f, cx - s * 0.96f, cy - s * 0.24f)
        cubicTo(cx - s * 0.96f, cy - s * 0.62f, cx - s * 0.72f, cy - s * 0.84f, cx - s * 0.48f, cy - s * 0.84f)
        cubicTo(cx - s * 0.24f, cy - s * 0.84f, cx - s * 0.06f, cy - s * 0.64f, cx, cy - s * 0.44f)
        cubicTo(cx + s * 0.06f, cy - s * 0.64f, cx + s * 0.24f, cy - s * 0.84f, cx + s * 0.48f, cy - s * 0.84f)
        cubicTo(cx + s * 0.72f, cy - s * 0.84f, cx + s * 0.96f, cy - s * 0.62f, cx + s * 0.96f, cy - s * 0.24f)
        cubicTo(cx + s * 0.96f, cy + s * 0.24f, cx + s * 0.22f, cy + s * 0.66f, cx, cy + s * 0.84f)
        close()
    }

    private fun buildGemDiamondPath(cx: Float, cy: Float, s: Float): Path = Path().apply {
        // Brilliant-cut gem: flat crown table, angled shoulders, sharp bottom culet
        moveTo(cx - s * 0.52f, cy - s * 0.68f)
        lineTo(cx + s * 0.52f, cy - s * 0.68f)
        lineTo(cx + s * 0.98f, cy - s * 0.14f)
        lineTo(cx, cy + s * 0.88f)
        lineTo(cx - s * 0.98f, cy - s * 0.14f)
        close()
    }

    private fun buildGemDiamondFacetsPath(cx: Float, cy: Float, s: Float): Path = Path().apply {
        // Horizontal girdle line
        moveTo(cx - s * 0.88f, cy - s * 0.14f)
        lineTo(cx + s * 0.88f, cy - s * 0.14f)
        // Left & right inner facet triangles from crown table down to girdle and culet
        moveTo(cx - s * 0.34f, cy - s * 0.64f)
        lineTo(cx - s * 0.38f, cy - s * 0.14f)
        lineTo(cx, cy + s * 0.80f)
        moveTo(cx + s * 0.34f, cy - s * 0.64f)
        lineTo(cx + s * 0.38f, cy - s * 0.14f)
        lineTo(cx, cy + s * 0.80f)
    }

    private fun buildBotanicalLeafPath(cx: Float, cy: Float, s: Float): Path = Path().apply {
        // True pointed leaf oriented diagonally (base bottom-left, crisp tip top-right)
        moveTo(cx - s * 0.62f, cy + s * 0.56f)
        cubicTo(cx - s * 0.90f, cy - s * 0.24f, cx - s * 0.14f, cy - s * 0.90f, cx + s * 0.84f, cy - s * 0.78f)
        cubicTo(cx + s * 0.92f, cy + s * 0.22f, cx + s * 0.20f, cy + s * 0.88f, cx - s * 0.62f, cy + s * 0.56f)
        close()
    }

    private fun buildLeafStemPath(cx: Float, cy: Float, s: Float): Path = Path().apply {
        moveTo(cx - s * 0.56f, cy + s * 0.50f)
        quadTo(cx - s * 0.74f, cy + s * 0.68f, cx - s * 0.86f, cy + s * 0.86f)
    }

    private fun buildLeafVeinsPath(cx: Float, cy: Float, s: Float): Path = Path().apply {
        // Curved central midrib
        moveTo(cx - s * 0.50f, cy + s * 0.44f)
        quadTo(cx + s * 0.04f, cy - s * 0.02f, cx + s * 0.52f, cy - s * 0.48f)
        // Two delicate side veins branching up-left and right
        moveTo(cx - s * 0.14f, cy + s * 0.12f)
        lineTo(cx - s * 0.34f, cy - s * 0.20f)
        moveTo(cx + s * 0.06f, cy - s * 0.06f)
        lineTo(cx + s * 0.36f, cy + s * 0.10f)
    }

    private fun buildPawPath(cx: Float, cy: Float, s: Float): Path = Path().apply {
        // Central rounded heel pad
        val pad = Path().apply {
            moveTo(cx - s * 0.50f, cy + s * 0.44f)
            cubicTo(cx - s * 0.56f, cy + s * 0.06f, cx - s * 0.24f, cy - s * 0.16f, cx, cy - s * 0.16f)
            cubicTo(cx + s * 0.24f, cy - s * 0.16f, cx + s * 0.56f, cy + s * 0.06f, cx + s * 0.50f, cy + s * 0.44f)
            cubicTo(cx + s * 0.46f, cy + s * 0.78f, cx + s * 0.14f, cy + s * 0.78f, cx, cy + s * 0.68f)
            cubicTo(cx - s * 0.14f, cy + s * 0.78f, cx - s * 0.46f, cy + s * 0.78f, cx - s * 0.50f, cy + s * 0.44f)
            close()
        }
        addPath(pad)
        // Helper to add a rotated oval toe bean
        fun addToe(tx: Float, ty: Float, rx: Float, ry: Float, deg: Float) {
            val oval = Path().apply {
                addOval(RectF(-rx, -ry, rx, ry), Path.Direction.CW)
            }
            val m = android.graphics.Matrix().apply {
                postRotate(deg)
                postTranslate(tx, ty)
            }
            oval.transform(m)
            addPath(oval)
        }
        addToe(cx - s * 0.62f, cy - s * 0.08f, s * 0.19f, s * 0.27f, -26f)
        addToe(cx - s * 0.26f, cy - s * 0.46f, s * 0.20f, s * 0.28f, -10f)
        addToe(cx + s * 0.26f, cy - s * 0.46f, s * 0.20f, s * 0.28f, 10f)
        addToe(cx + s * 0.62f, cy - s * 0.08f, s * 0.19f, s * 0.27f, 26f)
    }

    private fun buildCrownPath(cx: Float, cy: Float, s: Float): Path = Path().apply {
        // 3-peak royal crown with softly curved base and jewel orbs on the tips
        moveTo(cx - s * 0.72f, cy + s * 0.56f)
        lineTo(cx - s * 0.86f, cy - s * 0.30f)
        lineTo(cx - s * 0.36f, cy + s * 0.08f)
        lineTo(cx, cy - s * 0.64f)
        lineTo(cx + s * 0.36f, cy + s * 0.08f)
        lineTo(cx + s * 0.86f, cy - s * 0.30f)
        lineTo(cx + s * 0.72f, cy + s * 0.56f)
        quadTo(cx, cy + s * 0.68f, cx - s * 0.72f, cy + s * 0.56f)
        close()
        addCircle(cx - s * 0.86f, cy - s * 0.34f, s * 0.14f, Path.Direction.CW)
        addCircle(cx, cy - s * 0.68f, s * 0.15f, Path.Direction.CW)
        addCircle(cx + s * 0.86f, cy - s * 0.34f, s * 0.14f, Path.Direction.CW)
    }

    private fun buildCrescentMoonPath(cx: Float, cy: Float, s: Float): Path {
        val outer = Path().apply {
            addCircle(cx - s * 0.06f, cy + s * 0.02f, s * 0.84f, Path.Direction.CW)
        }
        val cutout = Path().apply {
            addCircle(cx + s * 0.34f, cy - s * 0.24f, s * 0.68f, Path.Direction.CW)
        }
        outer.op(cutout, Path.Op.DIFFERENCE)
        return outer
    }

    private fun buildGhostPath(cx: Float, cy: Float, s: Float): Path = Path().apply {
        // Domed head + straight sides + 3-scallop wavy hem
        moveTo(cx - s * 0.72f, cy + s * 0.72f)
        lineTo(cx - s * 0.72f, cy - s * 0.12f)
        cubicTo(cx - s * 0.72f, cy - s * 0.98f, cx + s * 0.72f, cy - s * 0.98f, cx + s * 0.72f, cy - s * 0.12f)
        lineTo(cx + s * 0.72f, cy + s * 0.72f)
        quadTo(cx + s * 0.48f, cy + s * 0.92f, cx + s * 0.24f, cy + s * 0.70f)
        quadTo(cx, cy + s * 0.94f, cx - s * 0.24f, cy + s * 0.70f)
        quadTo(cx - s * 0.48f, cy + s * 0.92f, cx - s * 0.72f, cy + s * 0.72f)
        close()
    }

    private fun buildShieldPath(cx: Float, cy: Float, s: Float): Path = Path().apply {
        // Classic curved heater shield
        moveTo(cx, cy - s * 0.88f)
        cubicTo(cx + s * 0.32f, cy - s * 0.72f, cx + s * 0.62f, cy - s * 0.66f, cx + s * 0.78f, cy - s * 0.64f)
        cubicTo(cx + s * 0.80f, cy + s * 0.12f, cx + s * 0.56f, cy + s * 0.60f, cx, cy + s * 0.92f)
        cubicTo(cx - s * 0.56f, cy + s * 0.60f, cx - s * 0.80f, cy + s * 0.12f, cx - s * 0.78f, cy - s * 0.64f)
        cubicTo(cx - s * 0.62f, cy - s * 0.66f, cx - s * 0.32f, cy - s * 0.72f, cx, cy - s * 0.88f)
        close()
    }

    private fun buildFlameOuterPath(cx: Float, cy: Float, s: Float): Path = Path().apply {
        moveTo(cx + s * 0.06f, cy - s * 0.92f)
        cubicTo(cx + s * 0.52f, cy - s * 0.44f, cx + s * 0.82f, cy - s * 0.06f, cx + s * 0.70f, cy + s * 0.40f)
        cubicTo(cx + s * 0.58f, cy + s * 0.84f, cx + s * 0.28f, cy + s * 0.92f, cx, cy + s * 0.92f)
        cubicTo(cx - s * 0.46f, cy + s * 0.92f, cx - s * 0.78f, cy + s * 0.58f, cx - s * 0.66f, cy + s * 0.06f)
        cubicTo(cx - s * 0.58f, cy - s * 0.26f, cx - s * 0.34f, cy - s * 0.46f, cx - s * 0.28f, cy - s * 0.58f)
        cubicTo(cx - s * 0.22f, cy - s * 0.34f, cx - s * 0.12f, cy - s * 0.26f, cx - s * 0.06f, cy - s * 0.30f)
        cubicTo(cx + s * 0.02f, cy - s * 0.50f, cx + s * 0.08f, cy - s * 0.72f, cx + s * 0.06f, cy - s * 0.92f)
        close()
    }

    private fun buildFlameInnerPath(cx: Float, cy: Float, s: Float): Path = Path().apply {
        moveTo(cx + s * 0.02f, cy - s * 0.02f)
        cubicTo(cx + s * 0.28f, cy + s * 0.22f, cx + s * 0.36f, cy + s * 0.54f, cx, cy + s * 0.72f)
        cubicTo(cx - s * 0.36f, cy + s * 0.54f, cx - s * 0.26f, cy + s * 0.22f, cx + s * 0.02f, cy - s * 0.02f)
        close()
    }

    /**
     * Renders any [BadgeType] as a crisp monochrome white silhouette on a transparent canvas,
     * tailored for Android SystemUI Quick Settings tiles (with transparent cutout interior details).
     */
    fun renderTileIconBitmap(context: Context, badgeType: BadgeType, sizePx: Int = 96, tintColor: Int = Color.WHITE): Bitmap {
        val safe = sizePx.coerceIn(48, 256)
        val bmp = Bitmap.createBitmap(safe, safe, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val cx = safe * 0.5f
        val cy = safe * 0.5f
        val s = safe * 0.36f

        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = tintColor
            style = Paint.Style.FILL
            strokeJoin = Paint.Join.ROUND
            strokeCap = Paint.Cap.ROUND
        }
        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = tintColor
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        val clearStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        val clearFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
            style = Paint.Style.FILL
        }

        when (badgeType) {
            BadgeType.PLUS -> {
                val arm = s * 0.78f
                strokePaint.strokeWidth = s * 0.36f
                canvas.drawLine(cx - arm, cy, cx + arm, cy, strokePaint)
                canvas.drawLine(cx, cy - arm, cx, cy + arm, strokePaint)
            }
            BadgeType.CROSS -> {
                val arm = s * 0.64f
                strokePaint.strokeWidth = s * 0.36f
                canvas.drawLine(cx - arm, cy - arm, cx + arm, cy + arm, strokePaint)
                canvas.drawLine(cx + arm, cy - arm, cx - arm, cy + arm, strokePaint)
            }
            BadgeType.TWO -> {
                val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = tintColor
                    typeface = Typeface.create("sans-serif-rounded", Typeface.BOLD)
                    textAlign = Paint.Align.CENTER
                    textSize = s * 2.05f
                }
                val fm = tp.fontMetrics
                canvas.drawText("2", cx, cy - (fm.ascent + fm.descent) * 0.5f, tp)
            }
            BadgeType.XTRA -> {
                val rect = RectF(cx - s * 1.15f, cy - s * 0.62f, cx + s * 1.15f, cy + s * 0.62f)
                drawChunkyXtraInRect(canvas, rect, tintColor)
            }
            BadgeType.STAR -> {
                val star = Path()
                AppIconManager.addBubblyStarPath(star, cx, cy, s * 1.02f, innerFactor = 0.52f, roundness = 0.36f)
                canvas.drawPath(star, fillPaint)
            }
            BadgeType.HEART -> {
                canvas.drawPath(buildHeartPath(cx, cy + s * 0.04f, s * 1.02f), fillPaint)
            }
            BadgeType.BUTTERFLY -> {
                val bs = s * 0.88f
                val bfly = Path().apply {
                    addOval(RectF(cx - bs * 1.02f, cy - bs * 0.78f, cx - bs * 0.02f, cy + bs * 0.10f), Path.Direction.CW)
                    addOval(RectF(cx + bs * 0.02f, cy - bs * 0.78f, cx + bs * 1.02f, cy + bs * 0.10f), Path.Direction.CW)
                    addOval(RectF(cx - bs * 0.76f, cy - bs * 0.04f, cx - bs * 0.02f, cy + bs * 0.76f), Path.Direction.CW)
                    addOval(RectF(cx + bs * 0.02f, cy - bs * 0.04f, cx + bs * 0.76f, cy + bs * 0.76f), Path.Direction.CW)
                    addRoundRect(RectF(cx - bs * 0.16f, cy - bs * 0.62f, cx + bs * 0.16f, cy + bs * 0.72f), bs * 0.16f, bs * 0.16f, Path.Direction.CW)
                }
                canvas.drawPath(bfly, fillPaint)
            }
            BadgeType.LOCK -> {
                val ls = s * 0.82f
                val shackle = Path().apply {
                    addArc(RectF(cx - ls * 0.50f, cy - ls * 0.98f, cx + ls * 0.50f, cy + ls * 0.04f), 180f, 180f)
                }
                strokePaint.strokeWidth = ls * 0.28f
                canvas.drawPath(shackle, strokePaint)
                val body = Path().apply {
                    addRoundRect(RectF(cx - ls * 0.80f, cy - ls * 0.22f, cx + ls * 0.80f, cy + ls * 0.90f), ls * 0.30f, ls * 0.30f, Path.Direction.CW)
                }
                canvas.drawPath(body, fillPaint)
                canvas.drawCircle(cx, cy + ls * 0.34f, ls * 0.18f, clearFill)
            }
            BadgeType.DIAMOND -> {
                canvas.drawPath(buildGemDiamondPath(cx, cy, s), fillPaint)
                clearStroke.strokeWidth = (s * 0.11f).coerceAtLeast(2f)
                canvas.drawPath(buildGemDiamondFacetsPath(cx, cy, s), clearStroke)
            }
            BadgeType.BOLT -> {
                val zs = s * 0.98f
                val bolt = Path().apply {
                    moveTo(cx + zs * 0.18f, cy - zs * 0.92f)
                    lineTo(cx - zs * 0.60f, cy + zs * 0.08f)
                    lineTo(cx + zs * 0.02f, cy + zs * 0.08f)
                    lineTo(cx - zs * 0.18f, cy + zs * 0.92f)
                    lineTo(cx + zs * 0.60f, cy - zs * 0.08f)
                    lineTo(cx - zs * 0.02f, cy - zs * 0.08f)
                    close()
                }
                canvas.drawPath(bolt, fillPaint)
            }
            BadgeType.LEAF -> {
                canvas.drawPath(buildBotanicalLeafPath(cx, cy, s), fillPaint)
                strokePaint.strokeWidth = (s * 0.18f).coerceAtLeast(2.2f)
                canvas.drawPath(buildLeafStemPath(cx, cy, s), strokePaint)
                clearStroke.strokeWidth = (s * 0.11f).coerceAtLeast(1.8f)
                canvas.drawPath(buildLeafVeinsPath(cx, cy, s), clearStroke)
            }
            BadgeType.SPARKLE -> {
                val ss = s * 1.0f
                val sp = Path().apply {
                    moveTo(cx, cy - ss)
                    quadTo(cx + ss * 0.24f, cy - ss * 0.24f, cx + ss, cy)
                    quadTo(cx + ss * 0.24f, cy + ss * 0.24f, cx, cy + ss)
                    quadTo(cx - ss * 0.24f, cy + ss * 0.24f, cx - ss, cy)
                    quadTo(cx - ss * 0.24f, cy - ss * 0.24f, cx, cy - ss)
                    close()
                }
                canvas.drawPath(sp, fillPaint)
            }
            BadgeType.PAW -> canvas.drawPath(buildPawPath(cx, cy, s), fillPaint)
            BadgeType.CROWN -> {
                canvas.drawPath(buildCrownPath(cx, cy, s), fillPaint)
                clearStroke.strokeWidth = (s * 0.12f).coerceAtLeast(1.8f)
                canvas.drawLine(cx - s * 0.58f, cy + s * 0.34f, cx + s * 0.58f, cy + s * 0.34f, clearStroke)
            }
            BadgeType.MOON -> canvas.drawPath(buildCrescentMoonPath(cx, cy, s), fillPaint)
            BadgeType.GHOST -> {
                canvas.drawPath(buildGhostPath(cx, cy, s), fillPaint)
                canvas.drawOval(RectF(cx - s * 0.40f, cy - s * 0.34f, cx - s * 0.12f, cy + s * 0.04f), clearFill)
                canvas.drawOval(RectF(cx + s * 0.12f, cy - s * 0.34f, cx + s * 0.40f, cy + s * 0.04f), clearFill)
            }
            BadgeType.SHIELD -> canvas.drawPath(buildShieldPath(cx, cy, s), fillPaint)
            BadgeType.FLAME -> {
                canvas.drawPath(buildFlameOuterPath(cx, cy, s), fillPaint)
                canvas.drawPath(buildFlameInnerPath(cx, cy, s), clearFill)
            }
            BadgeType.PLAIN -> {
                val d = ContextCompat.getDrawable(context, R.drawable.ic_app_space_24)?.mutate()
                if (d != null) {
                    val pad = (safe * 0.14f).toInt()
                    d.setTint(tintColor)
                    d.setBounds(pad, pad, safe - pad, safe - pad)
                    d.draw(canvas)
                }
            }
        }
        return bmp
    }

    /**
     * Renders a crisp upright Shizuku cat head bitmap tinted with the active theme primary color
     * for fallback display on Open Tabs if an app icon resource cannot be loaded cleanly.
     */
    fun renderUprightCatFallback(context: Context, eyeColor: Int, sizePx: Int = 192): Bitmap? = runCatching {
        val raw = BitmapFactory.decodeResource(context.resources, R.drawable.ic_icon_fg_standard) ?: return null
        val tmpSize = raw.width
        val tmp = Bitmap.createBitmap(tmpSize, tmpSize, Bitmap.Config.ARGB_8888)
        val tmpCanvas = Canvas(tmp)
        val m = android.graphics.Matrix().apply {
            postRotate(-25.12f, tmpSize / 2f, tmpSize / 2f)
        }
        tmpCanvas.drawBitmap(raw, m, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))

        val targetR = Color.red(eyeColor)
        val targetG = Color.green(eyeColor)
        val targetB = Color.blue(eyeColor)
        val pixels = IntArray(tmpSize * tmpSize)
        tmp.getPixels(pixels, 0, tmpSize, 0, 0, tmpSize, tmpSize)
        var minX = tmpSize
        var maxX = 0
        var minY = tmpSize
        var maxY = 0
        for (y in 0 until tmpSize) {
            val rowOff = y * tmpSize
            for (x in 0 until tmpSize) {
                val px = pixels[rowOff + x]
                val a = px ushr 24
                if (a > 100) {
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y
                }
                if (a > 120) {
                    val r = (px shr 16) and 0xFF
                    val g = (px shr 8) and 0xFF
                    val b = px and 0xFF
                    val eyeScore = ((b - r) - 20) / 85f
                    if (eyeScore > 0f) {
                        val t = eyeScore.coerceIn(0f, 1f)
                        val nr = (r + (targetR - r) * t).toInt().coerceIn(0, 255)
                        val ng = (g + (targetG - g) * t).toInt().coerceIn(0, 255)
                        val nb = (b + (targetB - b) * t).toInt().coerceIn(0, 255)
                        pixels[rowOff + x] = (a shl 24) or (nr shl 16) or (ng shl 8) or nb
                    }
                }
            }
        }
        tmp.setPixels(pixels, 0, tmpSize, 0, 0, tmpSize, tmpSize)
        if (maxX <= minX || maxY <= minY) return raw
        val cropped = Bitmap.createBitmap(tmp, minX, minY, maxX - minX + 1, maxY - minY + 1)
        val out = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val outCanvas = Canvas(out)
        val pad = sizePx * 0.08f
        val avail = sizePx - pad * 2f
        val sc = minOf(avail / cropped.width, avail / cropped.height)
        val dw = cropped.width * sc
        val dh = cropped.height * sc
        outCanvas.drawBitmap(
            cropped,
            null,
            RectF((sizePx - dw) * 0.5f, (sizePx - dh) * 0.5f, (sizePx + dw) * 0.5f, (sizePx + dh) * 0.5f),
            Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        )
        out
    }.getOrNull()

    private fun drawChunkyXtraInRect(
        canvas: Canvas,
        rect: RectF,
        color: Int,
        extraStroke: Float = 0f,
        dy: Float = 0f
    ) {
        val w = rect.width() * 0.88f
        val sc = w / 186f
        val xCx = rect.centerX() - 69f * sc
        val yMid = rect.centerY() - 2f * sc + dy

        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color; style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
        }
        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            style = if (extraStroke > 0f) Paint.Style.FILL_AND_STROKE else Paint.Style.FILL
            strokeWidth = extraStroke
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }

        val xArm = 16.5f * sc
        strokePaint.strokeWidth = 23.5f * sc + extraStroke
        canvas.drawLine(xCx - xArm, yMid - xArm, xCx + xArm, yMid + xArm, strokePaint)
        canvas.drawLine(xCx + xArm, yMid - xArm, xCx - xArm, yMid + xArm, strokePaint)

        val tCx = xCx + 51f * sc
        strokePaint.strokeWidth = 21f * sc + extraStroke
        val tPath = Path().apply {
            moveTo(tCx, yMid - 27f * sc); lineTo(tCx, yMid + 10f * sc); quadTo(tCx, yMid + 19f * sc, tCx + 10f * sc, yMid + 19f * sc)
        }
        canvas.drawPath(tPath, strokePaint)
        strokePaint.strokeWidth = 17.5f * sc + extraStroke
        canvas.drawLine(tCx - 12f * sc, yMid - 12f * sc, tCx + 13f * sc, yMid - 12f * sc, strokePaint)

        val rCx = xCx + 94f * sc
        strokePaint.strokeWidth = 21f * sc + extraStroke
        canvas.drawLine(rCx, yMid - 11f * sc, rCx, yMid + 19f * sc, strokePaint)
        strokePaint.strokeWidth = 18.5f * sc + extraStroke
        val rArch = Path().apply {
            moveTo(rCx, yMid); cubicTo(rCx, yMid - 12f * sc, rCx + 11f * sc, yMid - 14f * sc, rCx + 19f * sc, yMid - 11f * sc)
        }
        canvas.drawPath(rArch, strokePaint)

        val aCx = xCx + 144f * sc
        val aCy = yMid + 1.5f * sc
        val aOuter = Path().apply {
            addOval(RectF(aCx - 22f * sc, aCy - 23f * sc, aCx + 19f * sc, aCy + 28f * sc), Path.Direction.CW)
            addRoundRect(RectF(aCx + 3f * sc, aCy - 22.5f * sc, aCx + 24f * sc, aCy + 27.5f * sc), 10.5f * sc, 10.5f * sc, Path.Direction.CW)
        }
        val aHole = Path().apply {
            addOval(RectF(aCx - 8.5f * sc, aCy - 5.5f * sc, aCx + 5.5f * sc, aCy + 11.5f * sc), Path.Direction.CW)
        }
        aOuter.op(aHole, Path.Op.DIFFERENCE)
        canvas.drawPath(aOuter, fillPaint)
    }

    private fun buildContrastMatrix(contrast: Float): ColorMatrix {
        val c = contrast.coerceIn(0.5f, 1.8f)
        val t = (1f - c) * 127.5f
        return ColorMatrix(
            floatArrayOf(
                c, 0f, 0f, 0f, t,
                0f, c, 0f, 0f, t,
                0f, 0f, c, 0f, t,
                0f, 0f, 0f, 1f, 0f
            )
        )
    }

    private fun buildHsbMatrix(hueDeg: Float, saturation: Float, brightness: Float, contrast: Float = 1f): ColorMatrix {
        val cm = ColorMatrix()
        cm.setSaturation(saturation.coerceIn(0f, 2f))
        if (contrast != 1f) {
            cm.postConcat(buildContrastMatrix(contrast))
        }
        if (hueDeg != 0f) {
            val rad = Math.toRadians(hueDeg.toDouble())
            val cosV = cos(rad).toFloat()
            val sinV = sin(rad).toFloat()
            val lumR = 0.213f; val lumG = 0.715f; val lumB = 0.072f
            val hueMat = ColorMatrix(
                floatArrayOf(
                    lumR + cosV * (1 - lumR) + sinV * (-lumR), lumG + cosV * (-lumG) + sinV * (-lumG), lumB + cosV * (-lumB) + sinV * (1 - lumB), 0f, 0f,
                    lumR + cosV * (-lumR) + sinV * 0.143f, lumG + cosV * (1 - lumG) + sinV * 0.140f, lumB + cosV * (-lumB) + sinV * (-0.283f), 0f, 0f,
                    lumR + cosV * (-lumR) + sinV * (-(1 - lumR)), lumG + cosV * (-lumG) + sinV * lumG, lumB + cosV * (1 - lumB) + sinV * lumB, 0f, 0f,
                    0f, 0f, 0f, 1f, 0f
                )
            )
            cm.postConcat(hueMat)
        }
        if (brightness != 0f) {
            val b = (brightness.coerceIn(-0.45f, 0.45f) * 255f)
            cm.postConcat(
                ColorMatrix(
                    floatArrayOf(
                        1f, 0f, 0f, 0f, b,
                        0f, 1f, 0f, 0f, b,
                        0f, 0f, 1f, 0f, b,
                        0f, 0f, 0f, 1f, 0f
                    )
                )
            )
        }
        return cm
    }

    private fun drawableToBitmap(drawable: Drawable, size: Int): Bitmap {
        if (drawable is BitmapDrawable && drawable.bitmap != null) {
            return Bitmap.createScaledBitmap(drawable.bitmap, size, size, true)
        }
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        drawable.setBounds(0, 0, size, size)
        drawable.draw(c)
        return bmp
    }

    /**
     * Opens Icon Studio for an Xtra Space cloned app shortcut.
     */
    fun showCustomizerDialog(
        activity: Activity,
        packageName: String,
        defaultLabel: String,
        userId: Int,
        onApplyToApk: ((Config, String, Bitmap, Bitmap) -> Unit)? = null,
        onSaved: (() -> Unit)? = null
    ) {
        if (activity.isFinishing || activity.isDestroyed) return
        val baseDrawable = loadOriginalOrUnmodifiedAppIcon(activity, packageName)
        val isDirectApply = onApplyToApk != null
        showStudioCore(
            activity = activity,
            baseDrawable = baseDrawable,
            defaultLabel = defaultLabel,
            initialConfig = loadConfigForPackage(packageName),
            positiveLabel = if (isDirectApply) "Apply" else "Save and Pin",
            onConfirm = { cfg, customLabel, finalBmp ->
                saveConfig(cfg)
                saveConfigForPackage(packageName, cfg)
                if (onApplyToApk != null) {
                    markCustomIconOverride(packageName, false)
                    val adaptiveFg = renderAdaptiveForegroundIcon(activity, baseDrawable, cfg, 512)
                    onApplyToApk(cfg, customLabel, finalBmp, adaptiveFg)
                } else {
                    markCustomIconOverride(packageName, true)
                    val ok = AppSpaceEngine.pinClonedShortcutToHome(
                        context = activity,
                        packageName = packageName,
                        label = customLabel,
                        userId = userId,
                        customBitmap = finalBmp,
                        shortcutIdSuffix = "${cfg.badgeType.name}_${System.currentTimeMillis() % 10000}"
                    )
                    onSaved?.invoke()
                    Toast.makeText(
                        activity,
                        if (ok) "Saved icon & badge and pinned '$customLabel' to Home"
                        else "Saved custom icon & badge for '$customLabel'",
                        Toast.LENGTH_LONG
                    ).show()
                }
            },
            onReset = {
                clearConfigForPackage(packageName)
                markCustomIconOverride(packageName, false)
                onSaved?.invoke()
                showCustomizerDialog(activity, packageName, defaultLabel, userId, onApplyToApk, onSaved)
            }
        )
    }

    /**
     * Opens Icon Studio as part of the Re-signed Clone customization flow.
     * Saves the icon config and passes the rendered icon + mask-safe adaptive foreground back to the builder.
     */
    fun showCloneIconStudioDialog(
        activity: Activity,
        packageName: String,
        defaultLabel: String,
        positiveLabel: String = "Build & Install",
        onReady: (Config, String, Bitmap) -> Unit
    ) {
        if (activity.isFinishing || activity.isDestroyed) return
        val baseDrawable = loadOriginalOrUnmodifiedAppIcon(activity, packageName)
        showStudioCore(
            activity = activity,
            baseDrawable = baseDrawable,
            defaultLabel = defaultLabel,
            initialConfig = loadConfigForPackage(packageName),
            positiveLabel = positiveLabel,
            onConfirm = { cfg, customLabel, finalBmp ->
                saveConfig(cfg)
                saveConfigForPackage(packageName, cfg)
                markCustomIconOverride(packageName, false)
                onReady(cfg, customLabel, finalBmp)
            },
            onReset = {
                clearConfigForPackage(packageName)
                markCustomIconOverride(packageName, false)
                showCloneIconStudioDialog(activity, packageName, defaultLabel, positiveLabel, onReady)
            }
        )
    }

    /**
     * Opens Icon Studio for Shizuku Xtra's native app icon customization.
     */
    fun showNativeAppIconStudioDialog(
        activity: Activity,
        onApplied: () -> Unit
    ) {
        if (activity.isFinishing || activity.isDestroyed) return
        val currentOpt = AppIconManager.getCurrentOption(activity)
        val baseDrawable = ContextCompat.getDrawable(activity, currentOpt.previewRes)
        val savedExists = ShizukuSettings.getPreferences()?.contains(PREF_STUDIO_CONFIG) == true
        val currentPreviewShape = AppIconManager.IconPreviewShape.fromId(ShizukuSettings.getIconPreviewShape())
        val mappedShape = IconShape.entries.firstOrNull { it.toPreviewShape() == currentPreviewShape } ?: IconShape.SQUIRCLE
        val defaultCfg = if (savedExists) {
            loadSavedConfig().copy(badgeType = BadgeType.PLAIN)
        } else {
            Config(shape = mappedShape, badgeType = BadgeType.PLAIN, iconScale = 1.04f, shadowStrength = 0f)
        }
        showStudioCore(
            activity = activity,
            baseDrawable = baseDrawable,
            defaultLabel = activity.getString(R.string.app_name),
            initialConfig = defaultCfg,
            positiveLabel = "Apply and Pin",
            onConfirm = { cfg, customLabel, finalBmp ->
                saveConfig(cfg)
                saveCustomNativeIconBitmap(activity, finalBmp)
                cfg.shape.toPreviewShape()?.let { ShizukuSettings.setIconPreviewShape(it.id) }
                var pinned = false
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    val sm = activity.getSystemService(ShortcutManager::class.java)
                    if (sm != null && sm.isRequestPinShortcutSupported) {
                        val launchIntent = Intent(activity, MainActivity::class.java).apply {
                            action = Intent.ACTION_MAIN
                        }
                        val info = ShortcutInfo.Builder(
                            activity,
                            "shizuku_studio_${System.currentTimeMillis() % 100000}"
                        )
                            .setShortLabel(customLabel.ifBlank { "Shizuku Xtra" })
                            .setIcon(Icon.createWithBitmap(finalBmp))
                            .setIntent(launchIntent)
                            .build()
                        val cb = android.app.PendingIntent.getBroadcast(
                            activity,
                            9912,
                            Intent(),
                            android.app.PendingIntent.FLAG_IMMUTABLE
                        )
                        pinned = runCatching { sm.requestPinShortcut(info, cb.intentSender) }.getOrDefault(false)
                    }
                }
                onApplied()
                Toast.makeText(
                    activity,
                    if (pinned) "Icon Studio style saved and Home shortcut pinned"
                    else "Icon Studio style saved",
                    Toast.LENGTH_LONG
                ).show()
            },
            onReset = {
                clearCustomNativeIcon(activity)
                saveConfig(Config())
                onApplied()
                Toast.makeText(activity, "Reset to Icon Gallery theme", Toast.LENGTH_SHORT).show()
            }
        )
    }

    private fun showStudioCore(
        activity: Activity,
        baseDrawable: Drawable?,
        defaultLabel: String,
        initialConfig: Config,
        positiveLabel: String,
        onConfirm: (Config, String, Bitmap) -> Unit,
        onReset: () -> Unit
    ) {
        val dp = activity.resources.displayMetrics.density
        fun d(v: Int) = (v * dp).toInt()

        var cfg = initialConfig
        var customLabel = defaultLabel
        var activeTab = StudioTab.SHAPE

        val onSurface = MaterialColors.getColor(activity, com.google.android.material.R.attr.colorOnSurface, Color.WHITE)
        val onSurfaceVar = MaterialColors.getColor(activity, com.google.android.material.R.attr.colorOnSurfaceVariant, Color.LTGRAY)
        val surfaceHigh = MaterialColors.getColor(activity, com.google.android.material.R.attr.colorSurfaceContainerHigh, "#20242D".toColorInt())
        val primary = MaterialColors.getColor(activity, androidx.appcompat.R.attr.colorPrimary, "#5C6BC0".toColorInt())

        // Single unified ScrollView so the ENTIRE Icon Studio dialog scrolls cleanly on all screen sizes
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
            setPadding(d(16), d(6), d(16), d(12))
        }
        outerScroll.addView(root)

        // Material 3 Live Preview Card
        val previewCard = MaterialCardView(activity).apply {
            radius = d(24).toFloat()
            setCardBackgroundColor(surfaceHigh)
            cardElevation = 0f
            strokeWidth = 0
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = d(10)
            }
        }
        val previewRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(d(14), d(12), d(14), d(12))
        }
        val previewImage = ImageView(activity).apply {
            layoutParams = LinearLayout.LayoutParams(d(76), d(76)).apply { marginEnd = d(14) }
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        val previewMeta = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val labelInput = EditText(activity).apply {
            setText(defaultLabel)
            hint = "Shortcut name"
            textSize = 14.5f
            setTextColor(onSurface)
            setHintTextColor(onSurfaceVar)
            inputType = InputType.TYPE_CLASS_TEXT
            setSingleLine(true)
            setPadding(0, d(2), 0, d(4))
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) {
                    customLabel = s?.toString()?.trim().orEmpty().ifEmpty { defaultLabel }
                }
            })
        }
        val previewSummary = TextView(activity).apply {
            textSize = 11.5f
            setTextColor(onSurfaceVar)
        }

        val quickActions = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = d(6)
            }
        }
        val btnMatch = MaterialButton(activity, null, com.google.android.material.R.attr.materialButtonTonalStyle).apply {
            text = "Match Theme"
            textSize = 11.5f
            isAllCaps = false
            cornerRadius = d(20)
            minHeight = 0
            minimumHeight = 0
            setPadding(d(12), d(5), d(12), d(5))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = d(6) }
        }
        val btnRandom = MaterialButton(activity, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = "Shuffle"
            textSize = 11.5f
            isAllCaps = false
            cornerRadius = d(20)
            minHeight = 0
            minimumHeight = 0
            setPadding(d(12), d(5), d(12), d(5))
        }
        quickActions.addView(btnMatch)
        quickActions.addView(btnRandom)

        previewMeta.addView(labelInput)
        previewMeta.addView(previewSummary)
        previewMeta.addView(quickActions)
        previewRow.addView(previewImage)
        previewRow.addView(previewMeta)
        previewCard.addView(previewRow)
        root.addView(previewCard)

        fun refreshPreview() {
            previewImage.setImageBitmap(renderCustomIcon(activity, baseDrawable, cfg, 384))
            val parts = mutableListOf(cfg.shape.label, cfg.colorMode.label)
            if (cfg.effect != IconEffect.NONE) parts.add(cfg.effect.label)
            if (cfg.badgeType != BadgeType.PLAIN) parts.add("Badge")
            previewSummary.text = parts.joinToString(" · ")
        }

        // Clean Material 3 category tab chips
        val tabChipGroup = ChipGroup(activity).apply {
            isSingleSelection = true
            isSelectionRequired = true
            chipSpacingHorizontal = d(6)
            setPadding(0, 0, 0, d(4))
        }
        root.addView(HorizontalScrollView(activity).apply {
            isHorizontalScrollBarEnabled = false
            addView(tabChipGroup)
        })

        // Controls live directly inside the single outer ScrollView — zero nested scroll conflict!
        val controls = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, d(2), 0, d(8))
        }
        root.addView(controls)

        fun addSectionTitle(text: String) {
            controls.addView(TextView(activity).apply {
                this.text = text
                textSize = 12.5f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(primary)
                setPadding(d(2), d(12), 0, d(4))
            })
        }

        var rebuildActiveTabRef: (() -> Unit)? = null

        fun <T> addChipRow(
            items: List<T>,
            labelOf: (T) -> String,
            selectedItem: T,
            rebuildOnPick: Boolean = false,
            onPick: (T) -> Unit
        ) {
            val cg = ChipGroup(activity).apply {
                isSingleSelection = true
                isSelectionRequired = true
                chipSpacingHorizontal = d(6)
            }
            items.forEach { item ->
                val chip = Chip(activity).apply {
                    text = labelOf(item)
                    isCheckable = true
                    isChecked = item == selectedItem
                    setEnsureMinTouchTargetSize(false)
                    setOnClickListener {
                        if (ShizukuSettings.getAppHapticFeedback()) {
                            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        }
                        onPick(item)
                        refreshPreview()
                        if (rebuildOnPick) {
                            controls.post { rebuildActiveTabRef?.invoke() }
                        }
                    }
                }
                cg.addView(chip)
            }
            controls.addView(HorizontalScrollView(activity).apply {
                isHorizontalScrollBarEnabled = false
                addView(cg)
            })
        }

        fun addSwatchRow(selectedColor: Int, onPick: (Int) -> Unit) {
            val row = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(d(2), d(4), d(2), d(4))
            }
            var cur = selectedColor
            val swatchViews = mutableListOf<Pair<Int, View>>()
            fun updateBorders() {
                swatchViews.forEach { (col, v) ->
                    v.background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(col)
                        setStroke(
                            if (col == cur) d(3) else d(1),
                            if (col == cur) primary else Color.argb(80, 128, 128, 128)
                        )
                    }
                }
            }
            COLOR_SWATCHES.forEach { col ->
                val dot = View(activity).apply {
                    layoutParams = LinearLayout.LayoutParams(d(30), d(30)).apply { marginEnd = d(8) }
                    setOnClickListener {
                        cur = col
                        updateBorders()
                        onPick(col)
                        refreshPreview()
                    }
                }
                swatchViews.add(col to dot)
                row.addView(dot)
            }
            val hexChip = Chip(activity).apply {
                text = "#Hex"
                setEnsureMinTouchTargetSize(false)
                setOnClickListener {
                    val input = EditText(activity).apply {
                        hint = "#4253B4"
                        setText(String.format("#%06X", 0xFFFFFF and cur))
                    }
                    MaterialAlertDialogBuilder(activity)
                        .setTitle("Custom Hex Color")
                        .setView(input)
                        .setPositiveButton(android.R.string.ok) { _, _ ->
                            val raw = input.text?.toString()?.trim().orEmpty()
                            val parsed = runCatching { (if (raw.startsWith("#")) raw else "#$raw").toColorInt() }.getOrNull()
                            if (parsed != null) {
                                cur = parsed
                                updateBorders()
                                onPick(parsed)
                                refreshPreview()
                            } else {
                                Toast.makeText(activity, "Invalid hex color (use #RRGGBB)", Toast.LENGTH_SHORT).show()
                            }
                        }
                        .setNegativeButton(android.R.string.cancel, null)
                        .show()
                }
            }
            row.addView(hexChip)
            updateBorders()
            controls.addView(HorizontalScrollView(activity).apply {
                isHorizontalScrollBarEnabled = false
                addView(row)
            })
        }

        fun addSlider(
            label: String,
            from: Float,
            to: Float,
            value: Float,
            format: (Float) -> String,
            onChange: (Float) -> Unit
        ) {
            val header = TextView(activity).apply {
                text = "$label: ${format(value)}"
                textSize = 12f
                setTextColor(onSurfaceVar)
                setPadding(d(2), d(8), 0, 0)
            }
            val slider = Slider(activity).apply {
                valueFrom = from
                valueTo = to
                this.value = value.coerceIn(from, to)
                addOnChangeListener { _, v, _ ->
                    header.text = "$label: ${format(v)}"
                    onChange(v)
                    refreshPreview()
                }
            }
            controls.addView(header)
            controls.addView(slider)
        }

        fun rebuildActiveTab() {
            controls.removeAllViews()
            when (activeTab) {
                StudioTab.SHAPE -> {
                    addSectionTitle("Presets")
                    val presetGroup = ChipGroup(activity).apply { chipSpacingHorizontal = d(6) }
                    PRESETS.forEach { preset ->
                        presetGroup.addView(Chip(activity).apply {
                            text = preset.name
                            setEnsureMinTouchTargetSize(false)
                            setOnClickListener {
                                cfg = preset.apply(cfg, primary).copy(borderStyle = BorderStyle.SOLID)
                                refreshPreview()
                                rebuildActiveTab()
                            }
                        })
                    }
                    controls.addView(HorizontalScrollView(activity).apply {
                        isHorizontalScrollBarEnabled = false
                        addView(presetGroup)
                    })

                    addSectionTitle("Shape")
                    addChipRow(IconShape.entries, { it.label }, cfg.shape, rebuildOnPick = true) {
                        cfg = cfg.copy(shape = it)
                    }
                    if (cfg.shape == IconShape.ROUNDED_SQ || cfg.shape == IconShape.SQUARE) {
                        addSlider("Corner Radius", 0.18f, 0.96f, cfg.cornerRoundness, { "${(it * 100).toInt()}%" }) {
                            cfg = cfg.copy(cornerRoundness = it)
                        }
                    }
                    addSlider("Icon Scale", 0.65f, 1.25f, cfg.iconScale, { "${(it * 100).toInt()}%" }) {
                        cfg = cfg.copy(iconScale = it)
                    }
                    addSlider("Opacity", 0.40f, 1.0f, cfg.opacity, { "${(it * 100).toInt()}%" }) {
                        cfg = cfg.copy(opacity = it)
                    }
                }
                StudioTab.COLOR -> {
                    addSectionTitle("Color Mode")
                    addChipRow(ColorMode.entries, { it.label }, cfg.colorMode, rebuildOnPick = true) {
                        cfg = cfg.copy(colorMode = it)
                    }
                    if (cfg.colorMode == ColorMode.TINT || cfg.colorMode == ColorMode.DUOTONE) {
                        addSectionTitle("Tint Color")
                        addSwatchRow(cfg.iconTintColor) { cfg = cfg.copy(iconTintColor = it) }
                        if (cfg.colorMode == ColorMode.TINT) {
                            addSlider("Tint Strength", 0f, 1f, cfg.tintStrength, { "${(it * 100).toInt()}%" }) {
                                cfg = cfg.copy(tintStrength = it)
                            }
                        }
                    } else if (cfg.colorMode == ColorMode.ORIGINAL) {
                        addSlider("Hue Shift", -180f, 180f, cfg.hueShiftDeg, { "${it.toInt()}°" }) {
                            cfg = cfg.copy(hueShiftDeg = it)
                        }
                        addSlider("Saturation", 0f, 2f, cfg.saturation, { "${(it * 100).toInt()}%" }) {
                            cfg = cfg.copy(saturation = it)
                        }
                        addSlider("Brightness", -0.35f, 0.35f, cfg.brightness, { "${(it * 100).toInt()}%" }) {
                            cfg = cfg.copy(brightness = it)
                        }
                    } else {
                        addSlider("Contrast", 0.7f, 1.5f, cfg.contrast, { "${(it * 100).toInt()}%" }) {
                            cfg = cfg.copy(contrast = it)
                        }
                    }
                }
                StudioTab.TRAY_FX -> {
                    addSectionTitle("Background")
                    addChipRow(TrayStyle.entries, { it.label }, cfg.trayStyle, rebuildOnPick = true) {
                        cfg = cfg.copy(trayStyle = it)
                    }
                    if (cfg.trayStyle == TrayStyle.SOLID || cfg.trayStyle == TrayStyle.GRADIENT) {
                        addSectionTitle(if (cfg.trayStyle == TrayStyle.GRADIENT) "Start Color" else "Background Color")
                        addSwatchRow(cfg.trayColor) { cfg = cfg.copy(trayColor = it) }
                    }
                    if (cfg.trayStyle == TrayStyle.GRADIENT) {
                        addSectionTitle("End Color")
                        addSwatchRow(cfg.trayColor2) { cfg = cfg.copy(trayColor2 = it) }
                        addSlider("Angle", 0f, 360f, cfg.gradientAngleDeg, { "${it.toInt()}°" }) {
                            cfg = cfg.copy(gradientAngleDeg = it)
                        }
                    }

                    addSectionTitle("Surface Finish")
                    addChipRow(VISIBLE_EFFECTS, { it.label }, if (cfg.effect in VISIBLE_EFFECTS) cfg.effect else IconEffect.NONE) {
                        cfg = cfg.copy(effect = it)
                    }
                    addSlider("Soft Shadow", 0f, 0.75f, cfg.shadowStrength.coerceAtMost(0.75f), { "${(it * 100).toInt()}%" }) {
                        cfg = cfg.copy(shadowStrength = it)
                    }

                    addSectionTitle("Outer Rim")
                    addSlider("Rim Width", 0f, 6f, cfg.borderWidth.coerceAtMost(6f), {
                        if (it < 0.5f) "Off" else String.format(Locale.US, "%.1f%%", it)
                    }) {
                        cfg = cfg.copy(borderWidth = it, borderStyle = BorderStyle.SOLID)
                    }
                    addSwatchRow(cfg.borderColor) { cfg = cfg.copy(borderColor = it) }
                }
                StudioTab.BADGE -> {
                    addSectionTitle("Corner Badge")
                    addChipRow(BadgeType.entries, { it.label }, cfg.badgeType, rebuildOnPick = true) {
                        cfg = cfg.copy(badgeType = it)
                    }
                    if (cfg.badgeType != BadgeType.PLAIN) {
                        addSectionTitle("Position")
                        addChipRow(BadgeCorner.entries, { it.label }, cfg.badgeCorner) {
                            cfg = cfg.copy(badgeCorner = it)
                        }
                        addSectionTitle("Badge Color")
                        addSwatchRow(cfg.badgeColor) { cfg = cfg.copy(badgeColor = it) }
                        addSlider("Badge Size", 0.7f, 1.25f, cfg.badgeScale.coerceIn(0.7f, 1.25f), { "${(it * 100).toInt()}%" }) {
                            cfg = cfg.copy(badgeScale = it)
                        }
                    }
                }
            }
        }

        rebuildActiveTabRef = ::rebuildActiveTab

        StudioTab.entries.forEach { tab ->
            tabChipGroup.addView(Chip(activity).apply {
                text = tab.label
                isCheckable = true
                isChecked = tab == activeTab
                setEnsureMinTouchTargetSize(false)
                setOnClickListener {
                    activeTab = tab
                    rebuildActiveTab()
                }
            })
        }

        btnMatch.setOnClickListener {
            cfg = cfg.copy(
                iconTintColor = primary,
                badgeColor = primary,
                trayColor = ColorUtils.blendARGB(primary, Color.BLACK, 0.50f),
                trayColor2 = primary,
                borderColor = ColorUtils.blendARGB(primary, Color.WHITE, 0.25f),
                borderStyle = BorderStyle.SOLID
            )
            refreshPreview()
            rebuildActiveTab()
        }

        btnRandom.setOnClickListener {
            val shapes = listOf(IconShape.CIRCLE, IconShape.SQUIRCLE, IconShape.ROUNDED_SQ, IconShape.PEBBLE, IconShape.COOKIE_7, IconShape.CLOVER, IconShape.ARCH, IconShape.SHIELD)
            val fxList = listOf(IconEffect.NONE, IconEffect.GLOSSY, IconEffect.FROSTED, IconEffect.VIGNETTE)
            val trays = listOf(TrayStyle.NONE, TrayStyle.SOLID, TrayStyle.GRADIENT, TrayStyle.AMOLED)
            val c1 = COLOR_SWATCHES[Random.nextInt(COLOR_SWATCHES.size)]
            val c2 = COLOR_SWATCHES[Random.nextInt(COLOR_SWATCHES.size)]
            cfg = cfg.copy(
                shape = shapes[Random.nextInt(shapes.size)],
                effect = fxList[Random.nextInt(fxList.size)],
                trayStyle = trays[Random.nextInt(trays.size)],
                trayColor = c1,
                trayColor2 = c2,
                borderColor = Color.argb(180, 255, 255, 255),
                borderStyle = BorderStyle.SOLID,
                borderWidth = if (Random.nextBoolean()) 1.8f else 0f,
                hueShiftDeg = 0f,
                saturation = 1.0f,
                iconScale = 1.02f,
                offsetX = 0f,
                offsetY = 0f,
                rotationDeg = 0f,
                flipHorizontal = false
            )
            refreshPreview()
            rebuildActiveTab()
        }

        rebuildActiveTab()
        refreshPreview()

        val dialog = MaterialAlertDialogBuilder(activity)
            .setTitle("Icon Studio")
            .setView(outerScroll)
            .setPositiveButton(positiveLabel) { _, _ ->
                val cleanCfg = cfg.copy(borderStyle = BorderStyle.SOLID)
                val finalBmp = renderCustomIcon(activity, baseDrawable, cleanCfg, 512)
                onConfirm(cleanCfg, customLabel, finalBmp)
            }
            .setNeutralButton("Reset") { _, _ ->
                onReset()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        dialog.setOnShowListener {
            moe.shizuku.manager.app.AppFontHelper.applyToView(activity, dialog.window?.decorView)
        }
        dialog.show()
    }
}
