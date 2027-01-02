package moe.shizuku.manager.app

import android.app.Activity
import android.content.Context
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.SpannableString
import android.text.Spanned
import android.text.TextPaint
import android.text.style.TypefaceSpan
import android.view.Menu
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.TextView
import androidx.core.content.res.ResourcesCompat
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.CollapsingToolbarLayout
import com.google.android.material.textfield.TextInputLayout
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuSettings
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap

/**
 * Manages the 10 selectable app-wide UI fonts across both Standard Shizuku and Shizuku Xtra.
 *
 * - Caches true bold/italic variable-font axis variants so Android 10+ never drops `wght`/`wdth`.
 * - Tracks all live Activities and sweeps WindowManagerGlobal root windows (AlertDialogs,
 *   PopupWindows, 3-dots overflow menus, dropdowns, Snackbars, Toolbars, RecyclerViews, and
 *   CollapsingToolbarLayouts) so every single word renders in the chosen font.
 * - Applies font switches instantaneously across every live window without waiting for restart.
 * - Skips views tagged with [R.id.tag_font_preview_skip] so font picker rows display their own font.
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
    private val mainHandler = Handler(Looper.getMainLooper())
    private val liveActivities = Collections.synchronizedSet(Collections.newSetFromMap(WeakHashMap<Activity, Boolean>()))

    @Volatile
    private var lastAppliedGlobalFont: String = FONT_SYSTEM

    fun isDefaultSystem(fontId: String?): Boolean =
        fontId.isNullOrBlank() || fontId == FONT_SYSTEM

    fun isForcedBold(fontId: String?): Boolean =
        fontId == FONT_BUBBLY_BOLD || fontId == FONT_BOLD_STUDIO

    fun registerActivity(activity: Activity) {
        liveActivities.add(activity)
    }

    fun unregisterActivity(activity: Activity) {
        liveActivities.remove(activity)
    }

    fun resolveTypeface(context: Context, fontId: String = ShizukuSettings.getUiFont()): Typeface =
        resolveStyledTypeface(context, fontId, Typeface.NORMAL)

    fun resolveStyledTypeface(
        context: Context,
        fontId: String = ShizukuSettings.getUiFont(),
        style: Int = Typeface.NORMAL
    ): Typeface {
        val cleanStyle = style and (Typeface.BOLD or Typeface.ITALIC)
        val cacheKey = "$fontId:$cleanStyle"
        cache[cacheKey]?.let { return it }
        val tf = loadTypeface(context, fontId, cleanStyle)
        cache[cacheKey] = tf
        return tf
    }

    private fun loadTypeface(context: Context, fontId: String, style: Int): Typeface {
        val isBold = (style and Typeface.BOLD) != 0
        val isItalic = (style and Typeface.ITALIC) != 0

        if (isDefaultSystem(fontId)) {
            return when {
                isBold && isItalic -> Typeface.create(Typeface.DEFAULT, Typeface.BOLD_ITALIC)
                isBold -> Typeface.DEFAULT_BOLD
                isItalic -> Typeface.create(Typeface.DEFAULT, Typeface.ITALIC)
                else -> Typeface.DEFAULT
            }
        }

        val base: Typeface? = when (fontId) {
            FONT_ROUNDED -> loadFontRes(context, R.font.font_rounded)
            FONT_BUBBLY_BOLD -> loadVariableFont(context, R.font.font_baloo2, "'wght' 800")
                ?: loadFontRes(context, R.font.font_bubbly_bold)
            FONT_FREDOKA -> loadVariableFont(
                context,
                R.font.font_fredoka,
                if (isBold) "'wght' 700, 'wdth' 102" else "'wght' 540, 'wdth' 102"
            ) ?: loadFontRes(context, R.font.font_rounded)
            FONT_COMFORTAA -> loadVariableFont(
                context,
                R.font.font_comfortaa,
                if (isBold) "'wght' 720" else "'wght' 540"
            ) ?: loadFontRes(context, R.font.font_rounded)
            FONT_QUICKSAND -> loadVariableFont(
                context,
                R.font.font_quicksand,
                if (isBold) "'wght' 720" else "'wght' 540"
            ) ?: loadFontRes(context, R.font.font_rounded)
            FONT_NUNITO -> loadVariableFont(
                context,
                R.font.font_nunito,
                if (isBold) "'wght' 760" else "'wght' 520"
            ) ?: loadFontRes(context, R.font.font_rounded)
            FONT_BOLD_STUDIO -> loadFontRes(context, R.font.font_bubbly_bold)
            FONT_SERIF -> Typeface.SERIF
            FONT_MONO -> loadFontRes(context, R.font.font_mono) ?: Typeface.MONOSPACE
            else -> Typeface.DEFAULT
        }

        val resolved = base ?: if (isBold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        val isBakedBoldVariable = fontId in setOf(
            FONT_BUBBLY_BOLD, FONT_FREDOKA, FONT_COMFORTAA, FONT_QUICKSAND, FONT_NUNITO
        )
        return when {
            isBakedBoldVariable && !isItalic -> resolved
            isBakedBoldVariable && isItalic -> Typeface.create(resolved, Typeface.ITALIC)
            style == Typeface.NORMAL -> resolved
            else -> Typeface.create(resolved, style)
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

    /**
     * Wraps [label] in a custom [TypefaceSpan] so menus, preference summaries, and font names
     * render accurately in the specified font style.
     */
    fun formatInFont(context: Context, label: CharSequence, fontId: String = ShizukuSettings.getUiFont()): CharSequence {
        if (label.isEmpty()) return label
        val tf = resolveStyledTypeface(context, fontId, if (isForcedBold(fontId)) Typeface.BOLD else Typeface.NORMAL)
        val span = object : TypefaceSpan("") {
            override fun updateDrawState(ds: TextPaint) {
                applyCustomTypeface(ds, tf, fontId)
            }

            override fun updateMeasureState(paint: TextPaint) {
                applyCustomTypeface(paint, tf, fontId)
            }

            private fun applyCustomTypeface(paint: Paint, typeface: Typeface, id: String) {
                paint.typeface = typeface
                paint.isFakeBoldText = id == FONT_BOLD_STUDIO
            }
        }
        return SpannableString(label.toString()).apply {
            setSpan(span, 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }

    /**
     * Styles every MenuItem (including nested SubMenus & 3-dots overflow items) in the active font.
     */
    fun applyMenuFont(context: Context, menu: Menu?) {
        menu ?: return
        val fontId = ShizukuSettings.getUiFont()
        val forceRestore = !isDefaultSystem(lastAppliedGlobalFont)
        if (isDefaultSystem(fontId) && !forceRestore) return
        for (i in 0 until menu.size()) {
            val item = menu.getItem(i) ?: continue
            val rawTitle = item.title?.toString()
            if (!rawTitle.isNullOrEmpty()) {
                item.title = if (isDefaultSystem(fontId)) rawTitle else formatInFont(context, rawTitle, fontId)
            }
            if (item.hasSubMenu()) {
                applyMenuFont(context, item.subMenu)
            }
        }
    }

    /**
     * Instantly applies a newly chosen font across every live Activity and every open
     * dialog/popup window in the process.
     */
    fun onFontChanged(context: Context) {
        val fontId = ShizukuSettings.getUiFont()
        lastAppliedGlobalFont = fontId
        val appCtx = context.applicationContext
        val runSweep = Runnable {
            applyToAllWindows(appCtx, forceSystemRestore = true)
            val snapshot = synchronized(liveActivities) { liveActivities.toList() }
            snapshot.forEach { act ->
                if (!act.isFinishing && !act.isDestroyed) {
                    act.window?.decorView?.let { decor ->
                        applyToViewTree(act, decor, fontId, forceSystemRestore = true)
                        attachDecorObserver(act, decor)
                    }
                    runCatching { act.invalidateOptionsMenu() }
                }
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            runSweep.run()
        } else {
            mainHandler.post(runSweep)
        }
    }

    fun applyToActivity(activity: Activity) {
        registerActivity(activity)
        val fontId = ShizukuSettings.getUiFont()
        val forceRestore = !isDefaultSystem(lastAppliedGlobalFont)
        if (!isDefaultSystem(fontId)) {
            lastAppliedGlobalFont = fontId
        }
        val decor = activity.window?.decorView ?: return
        decor.post {
            if (!activity.isFinishing && !activity.isDestroyed) {
                val live = ShizukuSettings.getUiFont()
                if (!isDefaultSystem(live) || forceRestore) {
                    applyToViewTree(activity, decor, live, forceSystemRestore = forceRestore)
                    applyToAllWindows(activity, forceSystemRestore = forceRestore)
                }
                attachDecorObserver(activity, decor)
            }
        }
    }

    fun applyToView(context: Context, view: View?) {
        view ?: return
        val fontId = ShizukuSettings.getUiFont()
        val forceRestore = !isDefaultSystem(lastAppliedGlobalFont)
        if (isDefaultSystem(fontId) && !forceRestore) return
        if (!isDefaultSystem(fontId)) lastAppliedGlobalFont = fontId
        applyToViewTree(context, view, fontId, forceSystemRestore = forceRestore)
    }

    /**
     * Sweeps every root window currently managed by WindowManagerGlobal (Activities, AlertDialogs,
     * PopupWindows, 3-dots overflow menus, dropdowns, Snackbars) so popups never miss the font.
     */
    fun applyToAllWindows(context: Context, forceSystemRestore: Boolean = false) {
        val fontId = ShizukuSettings.getUiFont()
        val shouldApply = !isDefaultSystem(fontId) || forceSystemRestore || !isDefaultSystem(lastAppliedGlobalFont)
        if (!shouldApply) return
        val appCtx = context.applicationContext
        val roots = getWindowManagerRootViews()
        for (root in roots) {
            applyToViewTree(appCtx, root, fontId, forceSystemRestore = forceSystemRestore)
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun getWindowManagerRootViews(): List<View> {
        return runCatching {
            val wmgClass = Class.forName("android.view.WindowManagerGlobal")
            val getInstance = wmgClass.getMethod("getInstance")
            val instance = getInstance.invoke(null) ?: return emptyList()
            val viewsField = wmgClass.getDeclaredField("mViews")
            viewsField.isAccessible = true
            when (val raw = viewsField.get(instance)) {
                is List<*> -> raw.filterIsInstance<View>().toList()
                is Array<*> -> raw.filterIsInstance<View>()
                else -> emptyList()
            }
        }.getOrDefault(emptyList())
    }

    fun attachToRecyclerView(context: Context, recyclerView: RecyclerView?) {
        recyclerView ?: return
        if (recyclerView.getTag(R.id.tag_font_rv_attached) == true) return
        recyclerView.setTag(R.id.tag_font_rv_attached, true)
        val appCtx = context.applicationContext
        recyclerView.addOnChildAttachStateChangeListener(object : RecyclerView.OnChildAttachStateChangeListener {
            override fun onChildViewAttachedToWindow(view: View) {
                val fontId = ShizukuSettings.getUiFont()
                val forceRestore = !isDefaultSystem(lastAppliedGlobalFont)
                if (!isDefaultSystem(fontId) || forceRestore) {
                    applyToViewTree(appCtx, view, fontId, forceSystemRestore = forceRestore)
                }
            }

            override fun onChildViewDetachedFromWindow(view: View) = Unit
        })
        applyToView(appCtx, recyclerView)
    }

    private fun attachDecorObserver(activity: Activity, decor: View) {
        if (decor.getTag(R.id.tag_font_observer_attached) == true) return
        decor.setTag(R.id.tag_font_observer_attached, true)

        var pending = false
        val appCtx = activity.applicationContext
        val listener = ViewTreeObserver.OnGlobalLayoutListener {
            if (pending || activity.isFinishing || activity.isDestroyed) return@OnGlobalLayoutListener
            val fontId = ShizukuSettings.getUiFont()
            if (isDefaultSystem(fontId)) return@OnGlobalLayoutListener
            pending = true
            decor.post {
                pending = false
                if (!activity.isFinishing && !activity.isDestroyed) {
                    val liveFont = ShizukuSettings.getUiFont()
                    if (!isDefaultSystem(liveFont)) {
                        applyToViewTree(appCtx, decor, liveFont, forceSystemRestore = false)
                        applyToAllWindows(appCtx, forceSystemRestore = false)
                    }
                }
            }
        }
        decor.viewTreeObserver.addOnGlobalLayoutListener(listener)
        decor.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = Unit
            override fun onViewDetachedFromWindow(v: View) {
                runCatching {
                    if (v.viewTreeObserver.isAlive) {
                        v.viewTreeObserver.removeOnGlobalLayoutListener(listener)
                    }
                }
                v.setTag(R.id.tag_font_observer_attached, null)
            }
        })
    }

    private fun applyToViewTree(
        context: Context,
        view: View,
        fontId: String,
        forceSystemRestore: Boolean
    ) {
        if (view.getTag(R.id.tag_font_preview_skip) == true) return
        if (isDefaultSystem(fontId) && !forceSystemRestore) return

        val forceBold = isForcedBold(fontId)

        when (view) {
            is CollapsingToolbarLayout -> {
                val key = "$fontId:ct"
                if (view.getTag(R.id.tag_font_applied) != key) {
                    val boldTf = resolveStyledTypeface(context, fontId, Typeface.BOLD)
                    view.setCollapsedTitleTypeface(boldTf)
                    view.setExpandedTitleTypeface(boldTf)
                    view.setTag(R.id.tag_font_applied, key)
                }
            }
            is TextInputLayout -> {
                val key = "$fontId:til"
                if (view.getTag(R.id.tag_font_applied) != key) {
                    val tf = resolveStyledTypeface(context, fontId, if (forceBold) Typeface.BOLD else Typeface.NORMAL)
                    view.typeface = tf
                    view.setTag(R.id.tag_font_applied, key)
                }
            }
            is TextView -> {
                val cur = view.typeface
                val curStyle = cur?.style ?: Typeface.NORMAL
                val targetStyle = if (forceBold) {
                    if (curStyle == Typeface.ITALIC || curStyle == Typeface.BOLD_ITALIC) {
                        Typeface.BOLD_ITALIC
                    } else {
                        Typeface.BOLD
                    }
                } else {
                    curStyle
                }
                val key = "$fontId:$targetStyle"
                val target = resolveStyledTypeface(context, fontId, targetStyle)
                if (view.getTag(R.id.tag_font_applied) != key || cur !== target) {
                    view.typeface = target
                    view.paint.isFakeBoldText = fontId == FONT_BOLD_STUDIO
                    view.setTag(R.id.tag_font_applied, key)
                }
            }
            is RecyclerView -> {
                attachToRecyclerView(context, view)
            }
        }

        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                val child = view.getChildAt(i) ?: continue
                applyToViewTree(context, child, fontId, forceSystemRestore)
            }
        }
    }
}
