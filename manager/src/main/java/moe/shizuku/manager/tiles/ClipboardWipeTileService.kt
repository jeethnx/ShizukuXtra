package moe.shizuku.manager.tiles

import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast
import moe.shizuku.manager.plugins.clipboard.ClipboardGuardianEngine
import moe.shizuku.manager.plugins.clipboard.ClipboardGuardianService

/**
 * 1-tap Quick Settings tile to wipe the system clipboard cleanly from anywhere.
 */
class ClipboardWipeTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        refreshTile()
    }

    override fun onClick() {
        super.onClick()
        val ok = ClipboardGuardianEngine.wipeClipboardNow(applicationContext)
        if (ok) {
            ClipboardGuardianEngine.recordWipe(wasSensitive = false)
            Toast.makeText(applicationContext, "Clipboard wiped cleanly", Toast.LENGTH_SHORT).show()
        } else {
            Toast.makeText(applicationContext, "Clipboard already empty or unavailable", Toast.LENGTH_SHORT).show()
        }
        refreshTile()
    }

    private fun refreshTile() {
        val tile = qsTile ?: return
        val active = ClipboardGuardianService.isRunning || ClipboardGuardianEngine.isGuardianEnabled()
        tile.state = if (active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val wiped = ClipboardGuardianEngine.getWipedCount()
            tile.subtitle = if (wiped > 0) "$wiped wiped · Tap to clear" else "Tap to clear"
        }
        tile.updateTile()
    }
}
