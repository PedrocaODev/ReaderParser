package com.opus.readerparser.workers

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequest
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkerParameters
import com.opus.readerparser.data.repository.WorkManagerHelper
import com.opus.readerparser.domain.ChapterRepository
import com.opus.readerparser.domain.SeriesRepository
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit

/**
 * Periodically refreshes the chapter list for every series in the user's library.
 *
 * Runs every 6 hours when a network connection is available. Retries up to 2 times
 * (3 total attempts) with exponential backoff before returning [Result.failure].
 */
@HiltWorker
class LibraryUpdateWorker @AssistedInject constructor(
    @Assisted ctx: Context,
    @Assisted params: WorkerParameters,
    private val seriesRepository: SeriesRepository,
    private val chapterRepository: ChapterRepository,
) : CoroutineWorker(ctx, params) {

    override suspend fun doWork(): Result = refreshLibrary(
        seriesRepository = seriesRepository,
        chapterRepository = chapterRepository,
        runAttemptCount = runAttemptCount,
    )

    companion object {
        const val TAG = "library-update"
        const val STARTUP_WORK_NAME = "library-update-startup"
        const val PERIODIC_WORK_NAME = "library-update-periodic"
        const val REPEAT_INTERVAL_HOURS = 6L
        const val BACKOFF_DELAY_SECONDS = 30L

        val CONSTRAINTS: Constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()

        /** Builds a [OneTimeWorkRequest] that runs immediately on any network. */
        fun buildImmediateRequest(): OneTimeWorkRequest =
            OneTimeWorkRequestBuilder<LibraryUpdateWorker>()
                .setConstraints(CONSTRAINTS)
                .setBackoffCriteria(
                    BackoffPolicy.EXPONENTIAL,
                    BACKOFF_DELAY_SECONDS,
                    TimeUnit.SECONDS,
                )
                .addTag(TAG)
                .build()

        /** Builds a [PeriodicWorkRequest] that fires every 6 hours on any network. */
        fun buildPeriodicRequest(): PeriodicWorkRequest =
            PeriodicWorkRequestBuilder<LibraryUpdateWorker>(REPEAT_INTERVAL_HOURS, TimeUnit.HOURS)
                .setConstraints(CONSTRAINTS)
                .setBackoffCriteria(
                    BackoffPolicy.EXPONENTIAL,
                    BACKOFF_DELAY_SECONDS,
                    TimeUnit.SECONDS,
                )
                .addTag(TAG)
                .build()

        /**
         * Refreshes chapters for every series in the library, isolating per-series failures so a
         * single failing series does not abort refreshing the remaining series.
         */
        internal suspend fun refreshLibrary(
            seriesRepository: SeriesRepository,
            chapterRepository: ChapterRepository,
            runAttemptCount: Int,
        ): Result {
            val library = try {
                seriesRepository.observeLibrary().first()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // runAttemptCount is 0-based; retry on first two failures, fail on the third.
                return if (runAttemptCount < 2) Result.retry() else Result.failure()
            }

            var hasFailure = false
            library.forEach { series ->
                try {
                    chapterRepository.refreshChapters(series)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    hasFailure = true
                }
            }

            return if (hasFailure) {
                // runAttemptCount is 0-based; retry on first two failures, fail on the third.
                if (runAttemptCount < 2) Result.retry() else Result.failure()
            } else {
                Result.success()
            }
        }

        /** Schedules both an immediate startup check and periodic 6-hour updates. */
        fun schedule(
            workManagerHelper: WorkManagerHelper,
            startupPolicy: ExistingWorkPolicy = ExistingWorkPolicy.KEEP,
            periodicPolicy: ExistingPeriodicWorkPolicy = ExistingPeriodicWorkPolicy.KEEP,
        ) {
            workManagerHelper.enqueueUniqueWork(
                STARTUP_WORK_NAME,
                startupPolicy,
                buildImmediateRequest(),
            )
            workManagerHelper.enqueueUniquePeriodicWork(
                PERIODIC_WORK_NAME,
                periodicPolicy,
                buildPeriodicRequest(),
            )
        }

        /** Launches [schedule] on [scope] using [dispatcher], forwarding non-cancellation errors to [onError]. */
        internal fun scheduleOnScope(
            scope: CoroutineScope,
            workManagerHelper: WorkManagerHelper,
            dispatcher: CoroutineDispatcher = Dispatchers.IO,
            onError: (Exception) -> Unit = {},
        ) {
            scope.launch(dispatcher) {
                try {
                    schedule(workManagerHelper)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    onError(e)
                }
            }
        }
    }
}
