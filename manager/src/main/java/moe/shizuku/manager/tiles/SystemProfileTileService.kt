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
import moe.shizuku.manager.profiles.SystemProfilesEngine
import moe.shizuku.manager.utils.ShizukuShell

/**
 * Quick Settings Tile that cycles One-Tap System Profiles (Stock -> Gaming -> Battery -> Privacy -> Focus -> Stock).
 */
class SystemProfileTileService : TileService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onStartListening() {
        super.onStartListening()
        refreshTile()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    override fun onClick() {
        super.onClick()
        unlockAndRun {
            if (ShizukuSettings.isEmergencyKillSwitchActive()) {
                refreshTile()
                Toast.makeText(applicationContext, "Kill Switch is active", Toast.LENGTH_SHORT).show()
                return@unlockAndRun
            }
            if (!ShizukuShell.isAvailable()) {
                refreshTile()
                Toast.makeText(applicationContext, "Shizuku is not running", Toast.LENGTH_SHORT).show()
                return@unlockAndRun
            }
            val order = SystemProfilesEngine.ProfileId.entries
            val current = SystemProfilesEngine.getActiveProfile()
            val next = order[(order.indexOf(current) + 1) % order.size]

            scope.launch {
                val res = SystemProfilesEngine.applyProfile(applicationContext, next)
                refreshTile()
                Toast.makeText(applicationContext, res.message, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun refreshTile() {
        val tile = qsTile ?: return
        if (ShizukuSettings.isEmergencyKillSwitchActive() || !ShizukuShell.isAvailable()) {
            tile.state = Tile.STATE_UNAVAILABLE
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                tile.subtitle = if (ShizukuSettings.isEmergencyKillSwitchActive()) "Halted" else "Shizuku off"
            }
            tile.updateTile()
            return
        }
        val active = SystemProfilesEngine.getActiveProfile()
        tile.state = if (active == SystemProfilesEngine.ProfileId.STOCK) Tile.STATE_INACTIVE else Tile.STATE_ACTIVE
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = active.shortLabel
        }
        tile.updateTile()
    }
}
