package moe.shizuku.manager.cloner.container

import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.graphics.ColorUtils
import com.google.android.material.button.MaterialButton
import com.google.android.material.color.MaterialColors
import moe.shizuku.manager.cloner.AppSpaceActivity

/**
 * Base host Activity for isolated `:xtra_slot0..3` container processes.
 * Normally `XtraContainerInstrumentation` transparently substitutes the target app's real Activity;
 * if an app requires its own dedicated Linux UID (e.g. strict GMS / Play Integrity / Chromium isolatedProcess),
 * this fallback screen appears cleanly with a 1-tap option to switch it to Isolated Standalone Mode
 * (User 0 `.xtra` — still zero Android User Space!).
 */
open class BaseXtraContainerSlotActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_FAILURE_REASON = "extra_xtra_failure_reason"
        const val EXTRA_PROMOTE_STANDALONE_PKG = "extra_xtra_promote_standalone_pkg"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val pkg = intent?.getStringExtra(XtraContainerManager.EXTRA_CONTAINER_PKG).orEmpty()
        val label = intent?.getStringExtra(XtraContainerManager.EXTRA_APP_LABEL)
            ?.takeIf { it.isNotBlank() } ?: pkg.ifBlank { "Container App" }
        val reason = intent?.getStringExtra(EXTRA_FAILURE_REASON)
            ?: XtraContainerRuntime.lastLoadError
            ?: "This app requires its own dedicated Android UID (e.g. Play Services, WebView sandbox, or strict signature check)."

        val dp = resources.displayMetrics.density
        fun d(v: Int) = (v * dp).toInt()

        val primary = MaterialColors.getColor(this, androidx.appcompat.R.attr.colorPrimary, 0xFF6B7AE8.toInt())
        val onPrimary = MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnPrimary, Color.WHITE)
        val container = MaterialColors.getColor(this, com.google.android.material.R.attr.colorPrimaryContainer, 0xFF283052.toInt())
        val onContainer = MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnPrimaryContainer, Color.WHITE)
        val bg = MaterialColors.getColor(this, android.R.attr.colorBackground, 0xFF0E1016.toInt())
        val surface = MaterialColors.getColor(this, com.google.android.material.R.attr.colorSurfaceContainerHigh, 0xFF1D2230.toInt())
        val onSurface = MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurface, Color.WHITE)
        val onSurfaceVar = MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurfaceVariant, 0xFFAAB2C2.toInt())

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(bg)
            setPadding(d(24), d(24), d(24), d(24))
        }

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(d(24), d(24), d(24), d(22))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = d(30).toFloat()
                setColor(surface)
                setStroke(d(1), ColorUtils.setAlphaComponent(primary, 90))
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        card.addView(TextView(this).apply {
            text = "$label Needs Isolated Mode"
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(onSurface)
        })

        card.addView(TextView(this).apply {
            text = "Instant Container couldn't host $label in a shared process because of Android platform isolation rules.\n\nYou can switch $label to Isolated Standalone Mode (runs natively on User 0 with auto-freeze and zero Android User Space)."
            textSize = 13.5f
            setTextColor(onSurfaceVar)
            setPadding(0, d(10), 0, d(10))
        })

        card.addView(TextView(this).apply {
            text = reason.take(220)
            textSize = 11.5f
            setTextColor(primary)
            setPadding(d(12), d(8), d(12), d(8))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = d(14).toFloat()
                setColor(ColorUtils.setAlphaComponent(primary, 24))
            }
        })

        if (pkg.isNotBlank()) {
            card.addView(MaterialButton(this).apply {
                text = "Switch to Isolated Standalone"
                isAllCaps = false
                cornerRadius = d(999)
                backgroundTintList = ColorStateList.valueOf(primary)
                setTextColor(onPrimary)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    d(46)
                ).apply { topMargin = d(16) }
                setOnClickListener {
                    startActivity(
                        Intent(this@BaseXtraContainerSlotActivity, AppSpaceActivity::class.java).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                            putExtra(EXTRA_PROMOTE_STANDALONE_PKG, pkg)
                        }
                    )
                    finish()
                }
            })
        }

        card.addView(MaterialButton(this).apply {
            text = "Close Slot"
            isAllCaps = false
            cornerRadius = d(999)
            backgroundTintList = ColorStateList.valueOf(container)
            setTextColor(onContainer)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                d(44)
            ).apply { topMargin = d(8) }
            setOnClickListener { finish() }
        })

        root.addView(card)
        setContentView(root)
    }
}

class XtraContainerSlot0Activity : BaseXtraContainerSlotActivity()
class XtraContainerSlot1Activity : BaseXtraContainerSlotActivity()
class XtraContainerSlot2Activity : BaseXtraContainerSlotActivity()
class XtraContainerSlot3Activity : BaseXtraContainerSlotActivity()
