package moe.shizuku.manager.updater

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import moe.shizuku.manager.R

/**
 * Periodic background worker that checks trusted repositories for app updates and runs
 * App Update Diff Watcher checks across installed apps.
 */
class AppUpdaterWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    companion object {
        private const val CHANNEL_ID = "app_updater_alerts"
        private const val NOTIF_ID = 44019
    }

    override suspend fun doWork(): Result {
        val ctx = applicationContext
        val (_, diffs) = AppUpdateDiffWatcher.scanAndSeedAll(ctx, updateBaselinesOnChange = true)
        val highDiffs = diffs.filter { it.severity.rank >= AppUpdateDiffWatcher.Severity.HIGH.rank }
        val updates = runCatching { AppUpdaterEngine.checkAllInstalledApps(ctx) }
            .getOrDefault(emptyList())
            .filter { it.hasUpdate }

        if (updates.isNotEmpty() || highDiffs.isNotEmpty()) {
            postSummaryNotification(ctx, updates.size, highDiffs.size)
        }
        return Result.success()
    }

    private fun postSummaryNotification(context: Context, updateCount: Int, highDiffCount: Int) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                CHANNEL_ID,
                "App Updater Alerts",
                NotificationManager.IMPORTANCE_LOW
            )
            nm.createNotificationChannel(ch)
        }
        val title = buildList {
            if (updateCount > 0) add("$updateCount app update(s) ready")
            if (highDiffCount > 0) add("$highDiffCount sensitive update diff(s)")
        }.joinToString(" · ")

        val body = if (highDiffCount > 0) {
            "Tap to inspect permission or certificate changes and review updates."
        } else {
            "Verified updates found from your trusted repositories."
        }

        val intent = Intent(context, AppUpdaterActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pi = PendingIntent.getActivity(
            context,
            NOTIF_ID,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notif = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_system_icon)
            .setContentTitle(title)
            .setContentText(body)
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()
        runCatching { nm.notify(NOTIF_ID, notif) }
    }
}
