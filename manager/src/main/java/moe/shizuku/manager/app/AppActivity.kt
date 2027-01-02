package moe.shizuku.manager.app

import android.content.res.Resources.Theme
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuSettings
import rikka.core.res.isNight
import rikka.material.app.MaterialActivity

abstract class AppActivity : MaterialActivity() {

    override fun computeUserThemeKey(): String {
        return ThemeHelper.getTheme(this) +
            "|" + ThemeHelper.isUsingSystemColor() +
            "|" + ShizukuSettings.getAccentPalette() +
            "|" + ShizukuSettings.isCharcoalSurfaceEnabled() +
            "|" + ShizukuSettings.getUiFont()
    }

    override fun onApplyUserThemeResource(theme: Theme, isDecorView: Boolean) {
        if (ThemeHelper.isUsingSystemColor()) {
            if (resources.configuration.isNight()) {
                theme.applyStyle(R.style.ThemeOverlay_DynamicColors_Dark, true)
            } else {
                theme.applyStyle(R.style.ThemeOverlay_DynamicColors_Light, true)
            }
        }

        // Apply Charcoal / Pure Black surface first
        theme.applyStyle(ThemeHelper.getThemeStyleRes(this), true)

        // Apply selected Dark Pastel accent overlay on top (preserves charcoal surface!)
        val accentRes = ThemeHelper.getAccentStyleRes(this)
        if (accentRes != 0) {
            theme.applyStyle(accentRes, true)
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        AppFontHelper.applyToAllWindows(this)
    }

    override fun onPrepareOptionsMenu(menu: android.view.Menu?): Boolean {
        val result = super.onPrepareOptionsMenu(menu)
        AppFontHelper.applyMenuFont(this, menu)
        return result
    }

    override fun onMenuOpened(featureId: Int, menu: android.view.Menu): Boolean {
        AppFontHelper.applyMenuFont(this, menu)
        window?.decorView?.post { AppFontHelper.applyToAllWindows(this) }
        return super.onMenuOpened(featureId, menu)
    }

    override fun onSupportNavigateUp(): Boolean {
        if (!super.onSupportNavigateUp()) {
            finish()
        }
        return true
    }
}
