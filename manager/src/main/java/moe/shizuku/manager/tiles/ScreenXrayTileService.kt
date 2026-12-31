package moe.shizuku.manager.tiles

import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.lab.ShizukuSecretLabEngine
import moe.shizuku.manager.lab.XrayAccessibilityService
import moe.shizuku.manager.lab.XrayGestureTriggerService
import moe.shizuku.manager.lab.XrayResultOverlayActivity
import moe.shizuku.manager.utils.ShizukuShell

/**
 * 1-tap Quick Settings tile for Screen X-Ray:
 * Uses Web Fast-Fetch on browsers, fast Accessibility auto-scroll + return when enabled,
 * or Shizuku fallback straight from the notification shade.
 */
class ScreenXrayTileService : TileService() {

    private var scope: CoroutineScope? = null

    override fun onStartListening() {
        super.onStartListening()
        scope?.cancel()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        refreshTile()
    }

    override fun onStopListening() {
        scope?.cancel()
        scope = null
        super.onStopListening()
    }

    override fun onClick() {
        super.onClick()
        if (ShizukuSettings.isEmergencyKillSwitchActive()) {
            refreshTile()
            Toast.makeText(applicationContext, "Kill Switch active", Toast.LENGTH_SHORT).show()
            return
        }
        val canCapture = XrayAccessibilityService.isEnabled(applicationContext) || ShizukuShell.isAvailable()
        if (!canCapture) {
            refreshTile()
            Toast.makeText(applicationContext, "Enable Fast A11y X-Ray or start Shizuku first", Toast.LENGTH_SHORT).show()
            return
        }
        val mode = XrayGestureTriggerService.getCaptureMode()
        val intent = Intent(applicationContext, XrayResultOverlayActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            putExtra(XrayResultOverlayActivity.EXTRA_TRIGGER_LABEL, "Quick Tile · ${mode.shortLabel}")
        }
        Toast.makeText(applicationContext, "X-Ray (${mode.shortLabel}) capturing…", Toast.LENGTH_SHORT).show()
        val activeScope = scope ?: CoroutineScope(SupervisorJob() + Dispatchers.Main).also { scope = it }
        activeScope.launch {
            delay(650L)
            val result = ShizukuSecretLabEngine.captureScreenXrayWithMode(
                delaySeconds = 0,
                mode = mode
            )
            if (result.extractedTexts.isEmpty()) {
                Toast.makeText(applicationContext, result.rawTreeSummary, Toast.LENGTH_LONG).show()
            } else {
                runCatching {
                    val pi = PendingIntent.getActivity(
                        applicationContext,
                        0,
                        intent,
                        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                    )
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                        startActivityAndCollapse(pi)
                    } else {
                        pi.send()
                    }
                }.onFailure {
                    runCatching { startActivity(intent) }
                }
            }
        }
    }

    private fun refreshTile() {
        val tile = qsTile ?: return
        val mode = XrayGestureTriggerService.getCaptureMode()
        val ready = XrayAccessibilityService.isEnabled(applicationContext) || ShizukuShell.isAvailable()
        tile.state = if (ready) Tile.STATE_INACTIVE else Tile.STATE_UNAVAILABLE
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = if (XrayAccessibilityService.isConnected()) "Fast · ${mode.shortLabel}" else mode.shortLabel
        }
        tile.updateTile()
    }
}
