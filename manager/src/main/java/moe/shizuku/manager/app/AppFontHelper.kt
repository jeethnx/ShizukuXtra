package moe.shizuku.manager.app

import android.app.Activity
import android.content.Context
import android.graphics.Typeface
import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.content.res.ResourcesCompat
import androidx.recyclerview.widget.RecyclerView
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuSettings
import java.util.concurrent.ConcurrentHashMap

/**
 * Manages the 10 selectable app-wide UI fonts across both Standard Shizuku and Shizuku Xtra.
 * Preserves existing bold/italic weights while applying true bundled rounded/bubbly TTFs cleanly.
 */
object AppFontHelper {

    const val FONT_SYSTEM = "system"
    const val FONT_ROUNDED = "rounded"
    const val FONT_BUBBLY_BOLD = "bubbly_bold"
    const val FONT_FREDOKA = "fredoka"
    const val FONT_COMFORTAA = "comfortaa"
    const val FONT_QUICKSAND = "quicksand"
    const val FONT_NUNITO = "nunito"
    const val FONT_BOLD_STUDIO = "bold_studio"
    const val FONT_SERIF = "serif"
    const val FONT_MONO = "mono"

    private val cache = ConcurrentHashMap<String, Typeface>()

    fun isDefaultSystem(fontId: String?): Boolean =
        fontId.isNullOrBlank() || fontId == FONT_SYSTEM

    fun isForcedBold(fontId: String?): Boolean =
        fontId == FONT_BUBBLY_BOLD || fontId == FONT_BOLD_STUDIO

    fun resolveTypeface(context: Context, fontId: String = ShizukuSettings.getUiFont()): Typeface {
        cache[fontId]?.let { return it }
        val tf = loadTypeface(context, fontId)
        cache[fontId] = tf
        return tf
    }

    private fun loadTypeface(context: Context, fontId: String): Typeface {
        return when (fontId) {
            FONT_ROUNDED -> loadFontRes(context, R.font.font_rounded) ?: Typeface.DEFAULT
            FONT_BUBBLY_BOLD -> loadVariableFont(context, R.font.font_baloo2, "'wght' 750") ?: loadFontRes(context, R.font.font_bubbly_bold) ?: Typeface.DEFAULT_BOLD
            FONT_FREDOKA -> loadVariableFont(context, R.font.font_fredoka, "'wght' 560, 'wdth' 102") ?: loadFontRes(context, R.font.font_rounded) ?: Typeface.DEFAULT
            FONT_COMFORTAA -> loadVariableFont(context, R.font.font_comfortaa, "'wght' 580") ?: loadFontRes(context, R.font.font_rounded) ?: Typeface.DEFAULT
            FONT_QUICKSAND -> loadVariableFont(context, R.font.font_quicksand, "'wght' 560") ?: loadFontRes(context, R.font.font_rounded) ?: Typeface.DEFAULT
            FONT_NUNITO -> loadVariableFont(context, R.font.font_nunito, "'wght' 540") ?: loadFontRes(context, R.font.font_rounded) ?: Typeface.DEFAULT
            FONT_BOLD_STUDIO -> loadFontRes(context, R.font.font_bubbly_bold) ?: Typeface.DEFAULT_BOLD
            FONT_SERIF -> Typeface.SERIF
            FONT_MONO -> loadFontRes(context, R.font.font_mono) ?: Typeface.MONOSPACE
            else -> Typeface.DEFAULT
        }
    }

    private fun loadFontRes(context: Context, resId: Int): Typeface? =
        runCatching { ResourcesCompat.getFont(context, resId) }.getOrNull()

    private fun loadVariableFont(context: Context, resId: Int, variationSettings: String): Typeface? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val built: Typeface? = runCatching {
                val font = android.graphics.fonts.Font.Builder(context.resources, resId)
                    .setFontVariationSettings(variationSettings)
                    .build()
                val family = android.graphics.fonts.FontFamily.Builder(font).build()
                Typeface.CustomFallbackBuilder(family).build()
            }.getOrNull()
            if (built != null) return built
        }
        return loadFontRes(context, resId)
    }

    fun applyToActivity(activity: Activity) {
        val fontId = ShizukuSettings.getUiFont()
        if (isDefaultSystem(fontId)) return
        val decor = activity.window?.decorView ?: return
        decor.post {
            if (!activity.isFinishing && !activity.isDestroyed) {
                applyToViewTree(decor, resolveTypeface(activity, fontId), isForcedBold(fontId))
            }
        }
    }

    fun applyToView(context: Context, view: View?) {
        view ?: return
        val fontId = ShizukuSettings.getUiFont()
        if (isDefaultSystem(fontId)) return
        applyToViewTree(view, resolveTypeface(context, fontId), isForcedBold(fontId))
    }

    fun attachToRecyclerView(context: Context, recyclerView: RecyclerView?) {
        recyclerView ?: return
        val appCtx = context.applicationContext
        recyclerView.addOnChildAttachStateChangeListener(object : RecyclerView.OnChildAttachStateChangeListener {
            override fun onChildViewAttachedToWindow(view: View) {
                val fontId = ShizukuSettings.getUiFont()
                if (!isDefaultSystem(fontId)) {
                    applyToViewTree(view, resolveTypeface(appCtx, fontId), isForcedBold(fontId))
                }
            }

            override fun onChildViewDetachedFromWindow(view: View) = Unit
        })
        applyToView(appCtx, recyclerView)
    }

    private fun applyToViewTree(view: View, base: Typeface, forceBold: Boolean) {
        if (view is TextView) {
            val cur = view.typeface
            val style = cur?.style ?: Typeface.NORMAL
            val targetStyle = if (forceBold) {
                if (style == Typeface.ITALIC || style == Typeface.BOLD_ITALIC) Typeface.BOLD_ITALIC else Typeface.BOLD
            } else {
                style
            }
            val target = if (targetStyle == Typeface.NORMAL) base else Typeface.create(base, targetStyle)
            if (cur !== target) {
                view.typeface = target
            }
            if (forceBold && !view.paint.isFakeBoldText) {
                view.paint.isFakeBoldText = true
            }
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                applyToViewTree(view.getChildAt(i), base, forceBold)
            }
        }
    }
}
