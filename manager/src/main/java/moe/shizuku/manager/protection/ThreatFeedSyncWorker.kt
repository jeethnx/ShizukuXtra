package moe.shizuku.manager.protection

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.utils.DiagnosticsLogStore
import java.util.concurrent.TimeUnit

/**
 * Routine background Threat-Intel & Blocklist Auto-Monitor.
 * Periodically pulls the latest malware, spyware, tracker, adware, stalkerware,
 * phishing, and malicious/viral domain lists into ThreatIntelRepository.
 */
class ThreatFeedSyncWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        if (ShizukuSettings.isEmergencyKillSwitchActive()) return Result.success()
        if (!ShizukuSettings.getAutoSyncThreatLists()) return Result.success()

        return try {
            val (okCount, totalRules) = ThreatIntelRepository.syncEnabledRepositories(applicationContext)
            DiagnosticsLogStore.record(
                "ThreatFeedSync",
                "Routine auto-sync refreshed $okCount blocklist(s) ($totalRules total rules)"
            )
            Result.success()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Throwable) {
            Result.retry()
        }
    }

    companion object {
        private const val WORK_NAME = "shizuku_threat_feed_routine_sync"

        fun syncSchedule(context: Context) {
            val wm = WorkManager.getInstance(context.applicationContext)
            if (ShizukuSettings.isEmergencyKillSwitchActive() || !ShizukuSettings.getAutoSyncThreatLists()) {
                wm.cancelUniqueWork(WORK_NAME)
                return
            }
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()
            val req = PeriodicWorkRequestBuilder<ThreatFeedSyncWorker>(12, TimeUnit.HOURS)
                .setConstraints(constraints)
                .build()
            wm.enqueueUniquePeriodicWork(
                WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                req
            )
        }
    }
}
