package moe.shizuku.manager.cloner

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

/**
 * Battery-friendly Auto-Sleep timer for XtraSpace.
 * Scheduled via WorkManager whenever the user leaves XtraSpace or launches a cloned app,
 * and cancelled as soon as XtraSpace returns to the foreground.
 */
class XtraSpaceAutoSleepWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        if (!AppSpaceEngine.isAutoSleepEnabled()) return Result.success()
        val space = AppSpaceEngine.resolveSpaceUser()
        AppSpaceEngine.closeAllOpenSessions(rehideIfPrivate = true)
        if (space != null && space.id > 0 && !space.isSleeping) {
            AppSpaceEngine.setSpaceSleep(space.id, sleep = true)
        }
        runCatching { XtraSpaceBubbleService.stop(applicationContext) }
        return Result.success()
    }

    companion object {
        private const val UNIQUE_WORK_NAME = "xtra_space_auto_sleep"

        fun schedule(context: Context) {
            val wm = WorkManager.getInstance(context.applicationContext)
            if (!AppSpaceEngine.isAutoSleepEnabled()) {
                wm.cancelUniqueWork(UNIQUE_WORK_NAME)
                return
            }
            val delayMins = AppSpaceEngine.getAutoSleepMinutes().toLong().coerceIn(5L, 60L)
            val req = OneTimeWorkRequestBuilder<XtraSpaceAutoSleepWorker>()
                .setInitialDelay(delayMins, TimeUnit.MINUTES)
                .build()
            wm.enqueueUniqueWork(UNIQUE_WORK_NAME, ExistingWorkPolicy.REPLACE, req)
        }

        fun cancel(context: Context) {
            runCatching {
                WorkManager.getInstance(context.applicationContext).cancelUniqueWork(UNIQUE_WORK_NAME)
            }
        }
    }
}
