package com.lofiq.data.download

import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.lofiq.core.common.LofiQLogger
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.delay

/**
 * Bounded WorkManager coordinator ensuring queued/active track downloads survive process
 * backgrounding safely without creating duplicate concurrent workers or interferring with Media3 playback.
 */
class TrackDownloadWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface DownloadWorkerEntryPoint {
        fun trackDownloadManager(): TrackDownloadManager
    }

    override suspend fun doWork(): Result {
        return try {
            val entryPoint = EntryPointAccessors.fromApplication(
                applicationContext,
                DownloadWorkerEntryPoint::class.java
            )
            val manager = entryPoint.trackDownloadManager()

            var lastReportedCount = manager.activeAndQueuedCount().coerceAtLeast(1)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                runCatching {
                    setForeground(buildForegroundInfo(manager, lastReportedCount))
                }
            }

            manager.drainQueueFromWorker()

            // Wait cleanly with bounded check while scheduled downloads run without busy polling
            var waitIterations = 0
            while (!isStopped && manager.hasActiveDownloads() && waitIterations < 3600) {
                delay(1_000L)
                waitIterations++
                val currentCount = manager.activeAndQueuedCount()
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                    currentCount > 0 &&
                    currentCount != lastReportedCount &&
                    waitIterations % 3 == 0
                ) {
                    lastReportedCount = currentCount
                    runCatching { setForeground(buildForegroundInfo(manager, currentCount)) }
                }
                if (waitIterations % 5 == 0 && manager.hasUnscheduledQueuedDownloads()) {
                    manager.drainQueueFromWorker()
                }
            }
            Result.success()
        } catch (e: Exception) {
            LofiQLogger.w(LofiQLogger.Category.PLAYBACK, "[DOWNLOAD_WORKER] Background worker interrupted: ${e.message}")
            Result.retry()
        }
    }

    private fun buildForegroundInfo(manager: TrackDownloadManager, activeCount: Int): ForegroundInfo {
        val notification = manager.notificationHelper.buildForegroundSummaryNotification(
            activeCount = activeCount.coerceAtLeast(1)
        )
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ForegroundInfo(
                FOREGROUND_NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            ForegroundInfo(FOREGROUND_NOTIFICATION_ID, notification)
        }
    }

    companion object {
        const val UNIQUE_WORK_NAME = "lofiq_download_queue_drain"
        private const val FOREGROUND_NOTIFICATION_ID = 29999

        fun enqueueDrain(context: Context) {
            runCatching {
                val req = OneTimeWorkRequestBuilder<TrackDownloadWorker>().build()
                WorkManager.getInstance(context).enqueueUniqueWork(
                    UNIQUE_WORK_NAME,
                    ExistingWorkPolicy.KEEP,
                    req
                )
            }
        }
    }
}
