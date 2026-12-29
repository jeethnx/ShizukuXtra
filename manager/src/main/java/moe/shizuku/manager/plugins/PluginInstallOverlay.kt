package moe.shizuku.manager.plugins

import android.animation.ValueAnimator
import android.app.Dialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.DrawableRes
import androidx.core.graphics.ColorUtils
import com.google.android.material.color.MaterialColors

/**
 * Reusable on-screen plugin installation / uninstallation overlay:
 * - Centered matte theme-matched card (adaptive width for phones, foldables, and tablets)
 * - Thick outlined theme-matching pill progress bar with smooth animated fill
 * - Bold "Installing…" / "Uninstalling…" caption directly beneath the bar plus live stage text
 */
class PluginInstallOverlay private constructor(
    private val dialog: Dialog,
    private val progressBar: ThickOutlinedProgressView,
    private val actionLabelTv: TextView,
    private val detailTv: TextView
) {

    fun update(progressPercent: Int, detail: String? = null, actionLabel: String? = null) {
        progressBar.setProgressAnimated(progressPercent.coerceIn(0, 100))
        if (actionLabel != null) actionLabelTv.text = actionLabel
        if (detail != null) detailTv.text = detail
    }

    fun dismissSafe() {
        runCatching {
            if (dialog.isShowing) dialog.dismiss()
        }
    }

    companion object {
        fun show(
            context: Context,
            pluginTitle: String,
            @DrawableRes iconRes: Int,
            actionLabel: String = "Installing…",
            initialDetail: String = "Preparing plugin components…"
        ): PluginInstallOverlay {
            val dp = context.resources.displayMetrics.density
            fun d(v: Int): Int = (v * dp).toInt()

            val primary = MaterialColors.getColor(context, androidx.appcompat.R.attr.colorPrimary, 0xFF6B7AE8.toInt())
            val onPrimary = MaterialColors.getColor(context, com.google.android.material.R.attr.colorOnPrimary, Color.WHITE)
            val surface = MaterialColors.getColor(context, com.google.android.material.R.attr.colorSurfaceContainerHigh, 0xFF1C202B.toInt())
            val onSurface = MaterialColors.getColor(context, com.google.android.material.R.attr.colorOnSurface, Color.WHITE)
            val onSurfaceVar = MaterialColors.getColor(context, com.google.android.material.R.attr.colorOnSurfaceVariant, 0xFFAAB2C2.toInt())

            val card = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(d(26), d(26), d(26), d(24))
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = d(30).toFloat()
                    setColor(surface)
                    setStroke(d(2), ColorUtils.setAlphaComponent(primary, 96))
                }
            }

            val iconView = ImageView(context).apply {
                setImageResource(iconRes)
                setColorFilter(primary)
                layoutParams = LinearLayout.LayoutParams(d(42), d(42)).apply {
                    bottomMargin = d(12)
                }
            }
            card.addView(iconView)

            val titleTv = TextView(context).apply {
                text = pluginTitle
                textSize = 17f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(onSurface)
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = d(18) }
            }
            card.addView(titleTv)

            val bar = ThickOutlinedProgressView(context, primary, onPrimary).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    d(28)
                ).apply { bottomMargin = d(14) }
            }
            card.addView(bar)

            val actionTv = TextView(context).apply {
                text = actionLabel
                textSize = 15.5f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(primary)
                gravity = Gravity.CENTER
            }
            card.addView(actionTv)

            val detailTv = TextView(context).apply {
                text = initialDetail
                textSize = 12.5f
                setTextColor(onSurfaceVar)
                gravity = Gravity.CENTER
                setPadding(0, d(5), 0, 0)
            }
            card.addView(detailTv)

            val dlg = Dialog(context).apply {
                requestWindowFeature(Window.FEATURE_NO_TITLE)
                setCancelable(false)
                setCanceledOnTouchOutside(false)
                setContentView(card)
                window?.apply {
                    setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
                    setDimAmount(0.58f)
                    val maxWidthPx = d(328)
                    val screenWidthPx = context.resources.displayMetrics.widthPixels
                    val targetWidth = (screenWidthPx * 0.86f).toInt().coerceAtMost(maxWidthPx)
                    setLayout(targetWidth, WindowManager.LayoutParams.WRAP_CONTENT)
                    setGravity(Gravity.CENTER)
                }
            }
            runCatching { dlg.show() }
            return PluginInstallOverlay(dlg, bar, actionTv, detailTv)
        }
    }

    /**
     * Custom thick-outlined theme-matching pill progress bar:
     * - Crisp 3.5dp outer outline in the active theme's primary color
     * - Clean inner gap so the outline stands out unmistakably
     * - Smoothly animated inner progress fill bar
     */
    private class ThickOutlinedProgressView(
        context: Context,
        private val primaryColor: Int,
        private val onPrimaryColor: Int
    ) : View(context) {

        private val dp = resources.displayMetrics.density
        private val strokeWidthPx = 3.5f * dp
        private val innerGapPx = 3.2f * dp

        private var displayedProgress = 0f
        private var animator: ValueAnimator? = null

        private val trackBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = ColorUtils.setAlphaComponent(onPrimaryColor, 26)
        }

        private val outlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = strokeWidthPx
            color = primaryColor
        }

        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = primaryColor
        }

        private val outerRect = RectF()
        private val fillRect = RectF()

        fun setProgressAnimated(targetPercent: Int) {
            val target = targetPercent.coerceIn(0, 100).toFloat()
            animator?.cancel()
            animator = ValueAnimator.ofFloat(displayedProgress, target).apply {
                duration = 260L
                interpolator = DecelerateInterpolator()
                addUpdateListener {
                    displayedProgress = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
        }

        override fun onDetachedFromWindow() {
            animator?.cancel()
            super.onDetachedFromWindow()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return

            val halfStroke = strokeWidthPx / 2f
            outerRect.set(halfStroke, halfStroke, w - halfStroke, h - halfStroke)
            val outerRadius = outerRect.height() / 2f

            // Subtle track backdrop + thick theme outline
            canvas.drawRoundRect(outerRect, outerRadius, outerRadius, trackBgPaint)
            canvas.drawRoundRect(outerRect, outerRadius, outerRadius, outlinePaint)

            // Inset animated fill bar
            val inset = strokeWidthPx + innerGapPx
            val maxFillW = (w - inset * 2f).coerceAtLeast(0f)
            val fillH = (h - inset * 2f).coerceAtLeast(0f)
            val fraction = (displayedProgress / 100f).coerceIn(0f, 1f)
            if (fraction > 0.005f && fillH > 0f && maxFillW > 0f) {
                val curW = (maxFillW * fraction).coerceAtLeast(fillH.coerceAtMost(maxFillW))
                fillRect.set(inset, inset, inset + curW, h - inset)
                val fillRadius = fillH / 2f
                canvas.drawRoundRect(fillRect, fillRadius, fillRadius, fillPaint)
            }
        }
    }
}
