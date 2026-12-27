package moe.shizuku.manager.cloner

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Handles action buttons ("Silence") on masked/custom XtraSpace notifications.
 */
class XtraSpaceNotifActionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_SILENCE_CLONE) return
        val pkg = intent.getStringExtra(EXTRA_PKG) ?: return
        val uid = intent.getIntExtra(EXTRA_USER_ID, 0)
        val isStandalone = intent.getBooleanExtra(EXTRA_STANDALONE, false)
        val notifId = intent.getIntExtra(EXTRA_NOTIF_ID, -1)

        if (notifId >= 0) {
            context.getSystemService(NotificationManager::class.java)?.cancel(notifId)
        }

        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                AppSpaceEngine.applyNotificationSilenceViaShell(
                    originalPkg = pkg,
                    userId = uid,
                    isStandalone = isStandalone,
                    silence = true
                )
                CoroutineScope(Dispatchers.Main).launch {
                    val label = AppSpaceEngine.getCustomLabel(pkg) ?: pkg
                    Toast.makeText(context, "Silenced notifications for $label", Toast.LENGTH_SHORT).show()
                }
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val ACTION_SILENCE_CLONE = "moe.shizuku.manager.cloner.ACTION_SILENCE_CLONE_NOTIF"
        const val EXTRA_PKG = "extra_pkg"
        const val EXTRA_USER_ID = "extra_uid"
        const val EXTRA_STANDALONE = "extra_standalone"
        const val EXTRA_NOTIF_ID = "extra_notif_id"
    }
}
