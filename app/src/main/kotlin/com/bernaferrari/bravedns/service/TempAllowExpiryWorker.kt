package com.bernaferrari.bravedns.service

import Logger
import Logger.LOG_TAG_FIREWALL
import android.content.Context
import androidx.sqlite.SQLiteException
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.bernaferrari.bravedns.database.AppInfoRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import java.util.concurrent.TimeUnit

/**
 * One-shot worker that clears expired temporary-allow entries and schedules the next run.
 *
 * Accurate across process death. No coroutine delay loops.
 */
class TempAllowExpiryWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params), KoinComponent {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        try {
            val cleared = FirewallManager.expireTemporaryAllows(now)
            if (cleared > 0) {
                Logger.i(LOG_TAG_FIREWALL, "TempAllowExpiryWorker cleared $cleared expired temp-allow entries")
            }

            // schedule the next nearest expiry
            scheduleNext(applicationContext)
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (e: SQLiteException) {
            Logger.e(LOG_TAG_FIREWALL, "TempAllowExpiryWorker failed: ${e.message}", e)
            Result.retry()
        } catch (e: IllegalStateException) {
            Logger.e(LOG_TAG_FIREWALL, "TempAllowExpiryWorker failed: ${e.message}", e)
            Result.retry()
        }
    }

    companion object : KoinComponent {
        private const val UNIQUE_WORK_NAME = "fw_temp_allow_expiry"

        private val db by inject<AppInfoRepository>()
        private val scheduling = Mutex()

        private suspend fun scheduleNext(context: Context) {
            scheduling.withLock {
                val next = db.getNearestTempAllowExpiry() ?: return
                enqueueAt(context, next)
            }
        }

        suspend fun scheduleFromService(context: Context) {
            try {
                scheduleNext(context)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: SQLiteException) {
                Logger.w(LOG_TAG_FIREWALL, "Unable to schedule temporary allowance expiry", e)
            } catch (e: IllegalStateException) {
                Logger.w(LOG_TAG_FIREWALL, "Unable to schedule temporary allowance expiry", e)
            }
        }

        fun enqueueAt(context: Context, runAtMs: Long) {
            val delayMs = (runAtMs - System.currentTimeMillis()).coerceAtLeast(1_000L)
            val req = OneTimeWorkRequestBuilder<TempAllowExpiryWorker>()
                .setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
                .addTag(UNIQUE_WORK_NAME)
                .build()

            WorkManager.getInstance(context)
                .enqueueUniqueWork(UNIQUE_WORK_NAME, ExistingWorkPolicy.REPLACE, req)

            Logger.d(LOG_TAG_FIREWALL, "TempAllowExpiryWorker scheduled in ${delayMs}ms")
        }
    }
}
