package moe.shizuku.manager.tiles

import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.lab.GhostModeEngine
import moe.shizuku.manager.utils.ShizukuShell

/**
 * 1-tap Quick Settings tile for Ghost Mode:
 * Keep 5G/LTE data and Wi-Fi online while silently blocking incoming calls.
 */
class GhostModeTileService : TileService() {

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
        unlockAndRun {
            if (ShizukuSettings.isEmergencyKillSwitchActive()) {
                refreshTile()
                Toast.makeText(
                    applicationContext,
                    "Kill Switch active — open Revival Options first",
                    Toast.LENGTH_LONG
                ).show()
                return@unlockAndRun
            }
            if (!ShizukuShell.isAvailable()) {
                refreshTile()
                Toast.makeText(applicationContext, "Start Shizuku first for Ghost Mode", Toast.LENGTH_SHORT).show()
                return@unlockAndRun
            }
            val next = !GhostModeEngine.isGhostModeEnabled()
            scope?.launch {
                val (_, msg) = GhostModeEngine.setGhostMode(applicationContext, next)
                refreshTile()
                Toast.makeText(applicationContext, msg, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun refreshTile() {
        val tile = qsTile ?: return
        if (ShizukuSettings.isEmergencyKillSwitchActive()) {
            tile.state = Tile.STATE_UNAVAILABLE
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                tile.subtitle = "Halted"
            }
            tile.updateTile()
            return
        }
        val active = GhostModeEngine.isGhostModeEnabled()
        tile.state = if (active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val blocked = GhostModeEngine.getBlockedCount()
            tile.subtitle = if (active) "Data ON · $blocked blocked" else "Calls Allowed"
        }
        tile.updateTile()
    }
}
