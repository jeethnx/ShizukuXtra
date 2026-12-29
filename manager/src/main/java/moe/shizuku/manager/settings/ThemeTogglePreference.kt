package moe.shizuku.manager.settings

import android.content.Context
import android.util.AttributeSet
import android.view.animation.DecelerateInterpolator
import android.widget.ImageView
import androidx.preference.Preference
import androidx.preference.PreferenceViewHolder
import com.google.android.material.materialswitch.MaterialSwitch
import moe.shizuku.manager.R

/**
 * Appearance Dark Mode / Light Mode preference with an animated Sun ↔ Moon icon
 * that smoothly spins 360° whenever switched between Light and Dark mode.
 */
class ThemeTogglePreference @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = androidx.preference.R.attr.preferenceStyle
) : Preference(context, attrs, defStyleAttr) {

    var isDarkMode: Boolean = true
        set(value) {
            field = value
            title = if (value) "Dark Mode" else "Light Mode"
            summary = if (value) "Dark theme active · Tap or toggle to switch to Light Mode"
            else "Light theme active · Tap or toggle to switch to Dark Mode"
            setIcon(if (value) R.drawable.ic_theme_moon_24 else R.drawable.ic_theme_sun_24)
            notifyChanged()
        }

    var onThemeToggled: ((darkMode: Boolean) -> Unit)? = null

    private var iconViewRef: ImageView? = null
    private var switchRef: MaterialSwitch? = null

    init {
        widgetLayoutResource = R.layout.pref_widget_plugin_switch
    }

    override fun onBindViewHolder(holder: PreferenceViewHolder) {
        super.onBindViewHolder(holder)
        val iconIv = holder.findViewById(android.R.id.icon) as? ImageView
        iconViewRef = iconIv
        iconIv?.setImageResource(if (isDarkMode) R.drawable.ic_theme_moon_24 else R.drawable.ic_theme_sun_24)

        val sw = holder.findViewById(R.id.plugin_switch_widget) as? MaterialSwitch
        switchRef = sw
        sw?.setOnCheckedChangeListener(null)
        sw?.isChecked = isDarkMode
        sw?.setOnCheckedChangeListener { _, checked ->
            if (checked != isDarkMode) {
                triggerSpinAndSwitch(checked)
            }
        }
    }

    override fun onClick() {
        val next = !isDarkMode
        switchRef?.isChecked = next
        triggerSpinAndSwitch(next)
    }

    private fun triggerSpinAndSwitch(nextDark: Boolean) {
        val iv = iconViewRef
        if (iv != null) {
            iv.animate().cancel()
            iv.animate()
                .rotationBy(180f)
                .scaleX(0.72f)
                .scaleY(0.72f)
                .setDuration(160L)
                .setInterpolator(DecelerateInterpolator())
                .withEndAction {
                    iv.setImageResource(if (nextDark) R.drawable.ic_theme_moon_24 else R.drawable.ic_theme_sun_24)
                    iv.animate()
                        .rotationBy(180f)
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(180L)
                        .setInterpolator(DecelerateInterpolator())
                        .withEndAction {
                            isDarkMode = nextDark
                            onThemeToggled?.invoke(nextDark)
                        }
                        .start()
                }
                .start()
        } else {
            isDarkMode = nextDark
            onThemeToggled?.invoke(nextDark)
        }
    }
}
