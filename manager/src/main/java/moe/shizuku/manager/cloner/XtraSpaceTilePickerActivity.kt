package moe.shizuku.manager.cloner

import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.graphics.ColorUtils
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import kotlinx.coroutines.launch
import moe.shizuku.manager.app.AppFontHelper

/**
 * Translucent quick-launch picker opened from the XtraSpace Quick Settings tile.
 * Displays full-color custom Icon Studio icons & badges for every cloned app so users can
 * launch straight from Quick Settings with zero app-drawer clutter.
 */
class XtraSpaceTilePickerActivity : AppCompatActivity() {

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val scrim = FrameLayout(this).apply {
            setBackgroundColor(ColorUtils.setAlphaComponent(Color.BLACK, 130))
            setOnClickListener { finish() }
        }

        val card = MaterialCardView(this).apply {
            radius = dp(28).toFloat()
            cardElevation = dp(8).toFloat()
            setCardBackgroundColor(ColorUtils.setAlphaComponent(Color.parseColor("#1D2233"), 244))
            strokeWidth = dp(1)
            strokeColor = ColorUtils.setAlphaComponent(Color.WHITE, 45)
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            ).apply {
                setMargins(dp(20), dp(48), dp(20), dp(48))
            }
            setOnClickListener { /* consume tap */ }
        }

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(20), dp(20), dp(16))
        }

        content.addView(TextView(this).apply {
            text = "XtraSpace Quick Launch"
            textSize = 17f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
        })

        val containerApps = moe.shizuku.manager.cloner.container.XtraContainerManager.listContainerApps(this)
        val containerPkgs = containerApps.map { it.packageName }.toSet()
        val standaloneMap = AppSpaceEngine.getStandaloneClones()
        val allPkgs = (containerPkgs + standaloneMap.keys).sorted()

        if (allPkgs.isEmpty()) {
            content.addView(TextView(this).apply {
                text = "No apps in XtraSpace yet. Open XtraSpace to add your first app."
                textSize = 13f
                setTextColor(Color.parseColor("#BFC7E0"))
                setPadding(0, dp(14), 0, dp(8))
            })
        } else {
            val cols = if (resources.configuration.screenWidthDp >= 560) 5 else 4
            val grid = GridLayout(this).apply {
                columnCount = cols
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(14) }
            }
            allPkgs.forEach { pkg ->
                val isStandalone = pkg in standaloneMap && pkg !in containerPkgs
                val label = AppSpaceEngine.getCustomLabel(pkg)
                    ?: containerApps.firstOrNull { it.packageName == pkg }?.label
                    ?: runCatching {
                        packageManager.getApplicationInfo(pkg, 0).loadLabel(packageManager).toString()
                    }.getOrDefault(pkg)
                val bmp = ShortcutIconStudio.loadCrispCloneDisplayBitmap(
                    context = this,
                    packageName = pkg,
                    sizePx = 192
                )

                val item = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER_HORIZONTAL
                    setPadding(dp(6), dp(8), dp(6), dp(10))
                    layoutParams = GridLayout.LayoutParams().apply {
                        width = 0
                        columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f)
                    }
                    background = GradientDrawable().apply {
                        cornerRadius = dp(16).toFloat()
                        setColor(Color.TRANSPARENT)
                    }
                    setOnClickListener {
                        launchAndClose(pkg, 0, isStandalone)
                    }
                }
                item.addView(ImageView(this).apply {
                    layoutParams = LinearLayout.LayoutParams(dp(52), dp(52))
                    setImageBitmap(bmp)
                })
                item.addView(TextView(this).apply {
                    text = label
                    textSize = 11.5f
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    gravity = Gravity.CENTER
                    setTextColor(Color.WHITE)
                    setPadding(0, dp(4), 0, 0)
                })
                grid.addView(item)
            }
            val scroll = ScrollView(this).apply {
                addView(grid)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { weight = 1f }
            }
            content.addView(scroll)
        }

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(0, dp(10), 0, 0)
        }
        btnRow.addView(MaterialButton(this, null, androidx.appcompat.R.attr.borderlessButtonStyle).apply {
            text = "Close"
            setTextColor(Color.parseColor("#CBD3F0"))
            setOnClickListener { finish() }
        })
        btnRow.addView(MaterialButton(this, null, com.google.android.material.R.attr.materialButtonTonalStyle).apply {
            text = "Open XtraSpace"
            setOnClickListener {
                startActivity(Intent(this@XtraSpaceTilePickerActivity, AppSpaceActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                })
                finish()
            }
        })
        content.addView(btnRow)

        card.addView(content)
        scrim.addView(card)
        AppFontHelper.applyToView(this, scrim)
        setContentView(scrim)
    }

    private fun launchAndClose(pkg: String, uid: Int, isStandalone: Boolean) {
        lifecycleScope.launch {
            val (ok, msg) = AppSpaceEngine.launchClonedApp(
                context = applicationContext,
                packageName = pkg,
                userId = uid,
                autoUnhide = true,
                isStandalone = isStandalone,
                asDocumentCard = true
            )
            if (ok && AppSpaceEngine.isFloatingBubbleEnabled()) {
                XtraSpaceBubbleService.start(applicationContext)
            }
            if (!ok) {
                Toast.makeText(applicationContext, msg, Toast.LENGTH_LONG).show()
            }
            finish()
        }
    }
}
