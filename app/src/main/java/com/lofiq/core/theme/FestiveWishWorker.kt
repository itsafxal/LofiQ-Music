package com.lofiq.core.theme

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.lofiq.core.common.LofiQLogger
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import java.time.Duration
import java.time.LocalDate
import java.time.ZonedDateTime
import java.util.concurrent.TimeUnit

/**
 * Lightweight background worker that delivers New Year & seasonal festive wishes notifications
 * even when the app is not open (both offline via calendar fallback and online via Remote Config).
 */
class FestiveWishWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface FestiveWishWorkerEntryPoint {
        fun festiveThemeManager(): FestiveThemeManager
    }

    override suspend fun doWork(): Result {
        return try {
            val entryPoint = EntryPointAccessors.fromApplication(
                applicationContext,
                FestiveWishWorkerEntryPoint::class.java
            )
            val themeManager = entryPoint.festiveThemeManager()
            themeManager.fetchAndActivate(force = false)
            themeManager.notifyCurrentWishIfEligible()
            scheduleUpcomingHolidayWish(applicationContext)
            Result.success()
        } catch (e: Exception) {
            LofiQLogger.w(LofiQLogger.Category.APP, "FestiveWishWorker failed: ${e.message}")
            Result.retry()
        }
    }

    companion object {
        private const val PERIODIC_WORK_NAME = "LofiQFestiveWishPeriodic"
        private const val UPCOMING_WORK_PREFIX = "LofiQHolidayWish_"

        fun schedulePeriodicWishCheck(context: Context) {
            val request = PeriodicWorkRequestBuilder<FestiveWishWorker>(
                6, TimeUnit.HOURS,
                30, TimeUnit.MINUTES
            ).build()

            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                PERIODIC_WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request
            )
        }

        fun scheduleUpcomingHolidayWish(
            context: Context,
            now: ZonedDateTime = ZonedDateTime.now()
        ) {
            val targetDate = nextHolidayNotificationDate(now.toLocalDate()) ?: return
            val targetDateTime = targetDate.atTime(0, 5).atZone(now.zone)
            val delayMs = Duration.between(now, targetDateTime).toMillis()
            if (delayMs <= 0L || delayMs > TimeUnit.DAYS.toMillis(30)) return

            val oneTime = OneTimeWorkRequestBuilder<FestiveWishWorker>()
                .setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
                .build()

            WorkManager.getInstance(context).enqueueUniqueWork(
                "$UPCOMING_WORK_PREFIX$targetDate",
                ExistingWorkPolicy.KEEP,
                oneTime
            )
        }

        internal fun nextHolidayNotificationDate(today: LocalDate): LocalDate? {
            val candidates = listOf(
                LocalDate.of(today.year, 12, 25),
                LocalDate.of(today.year + 1, 1, 1)
            )
            return candidates
                .filter { it.isAfter(today) && !it.isAfter(today.plusDays(30)) }
                .minOrNull()
        }
    }
}
