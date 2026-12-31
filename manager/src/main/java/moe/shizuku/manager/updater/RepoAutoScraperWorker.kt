package moe.shizuku.manager.updater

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
 * Background Repo & Blocklist Auto-Scraper Worker.
 * Runs periodically when connected to keep:
 * - Obtainium-compatible APK repositories & curated FOSS sources up to date
 * - Threat-Intel & danger-repository blocklists freshly synced
 */
class RepoAutoScraperWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        if (ShizukuSettings.isEmergencyKillSwitchActive()) return Result.success()
        if (!ObtainiumRepoImporter.isAutoScraperEnabled()) return Result.success()

        return try {
            val res = ObtainiumRepoImporter.runFullScrape(applicationContext)
            DiagnosticsLogStore.record("RepoAutoScraper", res.summary)
            Result.success()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Throwable) {
            Result.retry()
        }
    }

    companion object {
        private const val WORK_NAME = "shizuku_repo_auto_scraper"

        fun syncSchedule(context: Context) {
            val wm = WorkManager.getInstance(context.applicationContext)
            if (ShizukuSettings.isEmergencyKillSwitchActive() || !ObtainiumRepoImporter.isAutoScraperEnabled()) {
                wm.cancelUniqueWork(WORK_NAME)
                return
            }
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .setRequiresBatteryNotLow(true)
                .build()
            val req = PeriodicWorkRequestBuilder<RepoAutoScraperWorker>(12, TimeUnit.HOURS)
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
