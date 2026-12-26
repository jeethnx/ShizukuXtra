package moe.shizuku.manager.settings

import android.content.Context
import android.graphics.Bitmap
import android.util.AttributeSet
import android.widget.ImageView
import android.widget.TextView
import androidx.annotation.DrawableRes
import androidx.preference.Preference
import androidx.preference.PreferenceViewHolder
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuSettings

/**
 * Frameless centered App Icon button for Settings: sits in clean empty space with ONLY
 * the crisp, shape-masked high-res icon and the picked theme/style name directly underneath.
 */
class AppIconPreviewPreference @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : Preference(context, attrs, defStyleAttr) {

    @DrawableRes
    private var iconResId: Int = R.drawable.ic_icon_preview_classic
    private var customBitmap: Bitmap? = null
    private var themeName: CharSequence = "Classic Indigo"

    init {
        layoutResource = R.layout.pref_app_icon_preview
    }

    fun updatePreview(@DrawableRes resId: Int, label: CharSequence, customBmp: Bitmap? = null) {
        iconResId = resId
        themeName = label
        customBitmap = customBmp
        notifyChanged()
    }

    override fun onBindViewHolder(holder: PreferenceViewHolder) {
        super.onBindViewHolder(holder)
        val img = holder.findViewById(R.id.pref_app_icon_image) as? ImageView
        val label = holder.findViewById(R.id.pref_app_icon_label) as? TextView
        val shape = AppIconManager.IconPreviewShape.fromId(ShizukuSettings.getIconPreviewShape())
        val customBmp = customBitmap
        if (customBmp != null) {
            // Custom Icon Studio bitmap is already shaped, anti-aliased, and styled — don't re-mask it
            img?.setImageBitmap(customBmp)
        } else {
            val shaped = AppIconManager.renderShapedPreviewBitmap(context, iconResId, shape, 384)
            if (shaped != null) {
                img?.setImageBitmap(shaped)
            } else {
                img?.setImageResource(iconResId)
            }
        }
        label?.text = themeName
    }
}
