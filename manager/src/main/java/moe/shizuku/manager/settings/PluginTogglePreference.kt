package moe.shizuku.manager.settings

import android.content.Context
import android.util.AttributeSet
import androidx.preference.Preference
import androidx.preference.PreferenceViewHolder
import com.google.android.material.materialswitch.MaterialSwitch
import moe.shizuku.manager.R

/**
 * Dual-action Plugin preference:
 * - Tapping the row opens the plugin's popup dialog (via [setOnPreferenceClickListener]).
 * - Flipping the MaterialSwitch on the right independently toggles activation without opening the popup.
 */
class PluginTogglePreference @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = androidx.preference.R.attr.preferenceStyle
) : Preference(context, attrs, defStyleAttr) {

    var isToggleChecked: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                notifyChanged()
            }
        }

    var onToggleChanged: ((Boolean) -> Unit)? = null

    init {
        widgetLayoutResource = R.layout.pref_widget_plugin_switch
    }

    override fun onBindViewHolder(holder: PreferenceViewHolder) {
        super.onBindViewHolder(holder)
        val sw = holder.findViewById(R.id.plugin_switch_widget) as? MaterialSwitch ?: return
        sw.setOnCheckedChangeListener(null)
        sw.isChecked = isToggleChecked
        sw.setOnCheckedChangeListener { _, checked ->
            if (isToggleChecked != checked) {
                isToggleChecked = checked
                onToggleChanged?.invoke(checked)
            }
        }
    }
}
