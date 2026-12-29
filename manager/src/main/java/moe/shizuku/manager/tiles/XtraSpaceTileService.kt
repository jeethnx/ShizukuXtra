package moe.shizuku.manager.tiles

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import moe.shizuku.manager.R
import moe.shizuku.manager.cloner.AppSpaceActivity
import moe.shizuku.manager.cloner.AppSpaceEngine
import moe.shizuku.manager.cloner.ShortcutIconStudio
import moe.shizuku.manager.cloner.XtraSpaceBubbleService
import moe.shizuku.manager.cloner.XtraSpaceTilePickerActivity
import moe.shizuku.manager.utils.ShizukuShell

/**
 * Master XtraSpace Quick Settings tile:
 * Opens a frosted picker displaying every cloned app with its full-color custom Icon Studio artwork.
 */
class XtraSpaceTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        val tile = qsTile ?: return
        val count = (AppSpaceEngine.getClonedPackages() + AppSpaceEngine.getStandaloneClones().keys).size
        val running = ShizukuShell.isAvailable()
        tile.label = "XtraSpace"
        tile.state = if (running && count > 0) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = if (running) "$count cloned" else "Tap to open"
        }
        tile.icon = Icon.createWithResource(this, R.drawable.ic_app_space_24)
        tile.updateTile()
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    override fun onClick() {
        super.onClick()
        val target = if (AppSpaceEngine.isSpaceLockEnabled()) {
            Intent(this, AppSpaceActivity::class.java)
        } else {
            Intent(this, XtraSpaceTilePickerActivity::class.java)
        }.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        launchFromTile(this, 4101, target)
    }
}

/**
 * Direct 1-tap Quick Settings tile slots for pinned cloned apps (assignable via long-press inside XtraSpace).
 * Note: Android SystemUI requires static TileService declarations and renders QS tile icons as monochrome silhouettes.
 */
abstract class BaseXtraSpaceSlotTileService(private val slot: Int) : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        val tile = qsTile ?: return
        val pkg = AppSpaceEngine.getTileAssignedPackage(slot)
        if (pkg.isNullOrBlank()) {
            tile.label = "Xtra Slot $slot"
            tile.state = Tile.STATE_INACTIVE
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                tile.subtitle = "Unassigned"
            }
            tile.icon = Icon.createWithResource(this, R.drawable.ic_app_space_24)
            tile.updateTile()
            return
        }
        val label = AppSpaceEngine.getTileCustomLabel(slot)
            ?: AppSpaceEngine.getCustomLabel(pkg)
            ?: runCatching {
                packageManager.getApplicationInfo(pkg, 0).loadLabel(packageManager).toString()
            }.getOrDefault(pkg)
        tile.label = label
        tile.state = if (ShizukuShell.isAvailable()) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = if (ShizukuShell.isAvailable()) "Tap to launch" else "Shizuku offline"
        }
        val savedBadgeName = AppSpaceEngine.getTileCustomBadgeId(slot)
        val chosenBadge = savedBadgeName
            ?.let { name -> ShortcutIconStudio.BadgeType.entries.firstOrNull { it.name == name } }
            ?: runCatching { ShortcutIconStudio.loadConfigForPackage(pkg).badgeType }.getOrNull()
            ?: ShortcutIconStudio.BadgeType.PLAIN
        val tileBmp = runCatching {
            ShortcutIconStudio.renderTileIconBitmap(this, chosenBadge, 96)
        }.getOrNull()
        tile.icon = if (tileBmp != null) {
            Icon.createWithBitmap(tileBmp)
        } else {
            Icon.createWithResource(this, R.drawable.ic_app_space_24)
        }
        tile.updateTile()
    }

    override fun onClick() {
        super.onClick()
        val pkg = AppSpaceEngine.getTileAssignedPackage(slot)
        if (pkg.isNullOrBlank()) {
            val intent = Intent(this, AppSpaceActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            launchFromTile(this, 4110 + slot, intent)
            return
        }
        if (AppSpaceEngine.isSpaceLockEnabled()) {
            val intent = Intent(this, AppSpaceActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                putExtra(AppSpaceEngine.EXTRA_LAUNCH_PKG, pkg)
                putExtra(
                    AppSpaceEngine.EXTRA_LAUNCH_USER_ID,
                    if (AppSpaceEngine.isStandaloneClone(pkg)) AppSpaceEngine.getStandaloneCloneUserId(pkg)
                    else AppSpaceEngine.getSavedSpaceUserId().coerceAtLeast(0)
                )
            }
            launchFromTile(this, 4110 + slot, intent)
            return
        }
        val isStandalone = AppSpaceEngine.isStandaloneClone(pkg)
        val uid = if (isStandalone) AppSpaceEngine.getStandaloneCloneUserId(pkg) else AppSpaceEngine.getSavedSpaceUserId().coerceAtLeast(0)
        CoroutineScope(Dispatchers.Main).launch {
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
        }
    }
}

class XtraSpaceSlot1TileService : BaseXtraSpaceSlotTileService(1)
class XtraSpaceSlot2TileService : BaseXtraSpaceSlotTileService(2)

@SuppressLint("StartActivityAndCollapseDeprecated")
private fun launchFromTile(service: TileService, requestCode: Int, intent: Intent) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
        val pi = PendingIntent.getActivity(
            service,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        service.startActivityAndCollapse(pi)
    } else {
        @Suppress("DEPRECATION")
        service.startActivityAndCollapse(intent)
    }
}
