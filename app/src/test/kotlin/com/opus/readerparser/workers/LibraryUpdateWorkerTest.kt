package com.opus.readerparser.workers

import androidx.work.BackoffPolicy
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ListenableWorker
import androidx.work.NetworkType
import com.opus.readerparser.data.repository.WorkManagerHelper
import com.opus.readerparser.domain.ChapterRepository
import com.opus.readerparser.domain.model.ContentType
import com.opus.readerparser.domain.model.Series
import com.opus.readerparser.fakes.FakeChapterRepository
import com.opus.readerparser.fakes.FakeSeriesRepository
import com.opus.readerparser.fakes.FakeWorkManagerHelper
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.TimeUnit

class LibraryUpdateWorkerTest {

    @Test
    fun constantsIntegrity() {
        assertEquals("library-update", LibraryUpdateWorker.TAG)
        assertEquals("library-update-startup", LibraryUpdateWorker.STARTUP_WORK_NAME)
        assertEquals("library-update-periodic", LibraryUpdateWorker.PERIODIC_WORK_NAME)
        assertEquals(6L, LibraryUpdateWorker.REPEAT_INTERVAL_HOURS)
        assertEquals(30L, LibraryUpdateWorker.BACKOFF_DELAY_SECONDS)
    }

    @Test
    fun constraintsIntegrity() {
        val constraints = LibraryUpdateWorker.CONSTRAINTS
        assertEquals(NetworkType.CONNECTED, constraints.requiredNetworkType)
    }

    @Test
    fun buildImmediateRequest_hasCorrectConstraintsAndWorkSpec() {
        val request = LibraryUpdateWorker.buildImmediateRequest()
        val workSpec = request.workSpec

        assertEquals(NetworkType.CONNECTED, workSpec.constraints.requiredNetworkType)
        assertTrue(request.tags.contains(LibraryUpdateWorker.TAG))
        assertEquals(BackoffPolicy.EXPONENTIAL, workSpec.backoffPolicy)
        assertEquals(
            TimeUnit.SECONDS.toMillis(LibraryUpdateWorker.BACKOFF_DELAY_SECONDS),
            workSpec.backoffDelayDuration,
        )
    }

    @Test
    fun buildPeriodicRequest_hasCorrectConstraintsAndWorkSpec() {
        val request = LibraryUpdateWorker.buildPeriodicRequest()
        val workSpec = request.workSpec

        assertEquals(NetworkType.CONNECTED, workSpec.constraints.requiredNetworkType)
        assertTrue(request.tags.contains(LibraryUpdateWorker.TAG))
        assertEquals(
            TimeUnit.HOURS.toMillis(LibraryUpdateWorker.REPEAT_INTERVAL_HOURS),
            workSpec.intervalDuration,
        )
        assertEquals(BackoffPolicy.EXPONENTIAL, workSpec.backoffPolicy)
        assertEquals(
            TimeUnit.SECONDS.toMillis(LibraryUpdateWorker.BACKOFF_DELAY_SECONDS),
            workSpec.backoffDelayDuration,
        )
    }

    @Test
    fun schedule_enqueuesStartupAndPeriodicWork() {
        val workManagerHelper = FakeWorkManagerHelper()

        LibraryUpdateWorker.schedule(workManagerHelper)

        assertEquals(1, workManagerHelper.enqueueCalls.size)
        val startupCall = workManagerHelper.enqueueCalls.single()
        assertEquals(LibraryUpdateWorker.STARTUP_WORK_NAME, startupCall.workName)
        assertEquals(ExistingWorkPolicy.KEEP, startupCall.policy)
        assertEquals(
            NetworkType.CONNECTED,
            startupCall.request.workSpec.constraints.requiredNetworkType,
        )
        assertTrue(startupCall.request.tags.contains(LibraryUpdateWorker.TAG))

        assertEquals(1, workManagerHelper.enqueuePeriodicCalls.size)
        val periodicCall = workManagerHelper.enqueuePeriodicCalls.single()
        assertEquals(LibraryUpdateWorker.PERIODIC_WORK_NAME, periodicCall.workName)
        assertEquals(ExistingPeriodicWorkPolicy.KEEP, periodicCall.policy)
        assertEquals(
            NetworkType.CONNECTED,
            periodicCall.request.workSpec.constraints.requiredNetworkType,
        )
        assertTrue(periodicCall.request.tags.contains(LibraryUpdateWorker.TAG))
    }

    @Test
    fun refreshLibrary_allSeriesSucceed_returnsSuccessAndRefreshesAll() = runTest {
        val seriesRepository = FakeSeriesRepository()
        val series1 = testSeries("https://example.com/series-1", "Series 1")
        val series2 = testSeries("https://example.com/series-2", "Series 2")
        seriesRepository.addToLibrary(series1)
        seriesRepository.addToLibrary(series2)
        val chapterRepository = FakeChapterRepository()

        val result = LibraryUpdateWorker.refreshLibrary(
            seriesRepository = seriesRepository,
            chapterRepository = chapterRepository,
            runAttemptCount = 0,
        )

        assertEquals(ListenableWorker.Result.success(), result)
        assertEquals(listOf(series1, series2), chapterRepository.refreshChaptersCalls)
    }

    @Test
    fun refreshLibrary_oneSeriesFails_refreshesRemainingSeriesAndRetriesOrFailsByAttempt() = runTest {
        val seriesRepository = FakeSeriesRepository()
        val series1 = testSeries("https://example.com/series-1", "Series 1")
        val series2 = testSeries("https://example.com/series-2", "Series 2")
        val series3 = testSeries("https://example.com/series-3", "Series 3")
        seriesRepository.addToLibrary(series1)
        seriesRepository.addToLibrary(series2)
        seriesRepository.addToLibrary(series3)

        val chapterRepository = FailingChapterRepository(
            failingSeriesUrls = setOf(series2.url),
        )

        val retryResult0 = LibraryUpdateWorker.refreshLibrary(
            seriesRepository = seriesRepository,
            chapterRepository = chapterRepository,
            runAttemptCount = 0,
        )
        assertEquals(ListenableWorker.Result.retry(), retryResult0)
        assertEquals(listOf(series1, series2, series3), chapterRepository.refreshedSeries)

        chapterRepository.refreshedSeries.clear()
        val retryResult1 = LibraryUpdateWorker.refreshLibrary(
            seriesRepository = seriesRepository,
            chapterRepository = chapterRepository,
            runAttemptCount = 1,
        )
        assertEquals(ListenableWorker.Result.retry(), retryResult1)
        assertEquals(listOf(series1, series2, series3), chapterRepository.refreshedSeries)

        chapterRepository.refreshedSeries.clear()
        val failureResult = LibraryUpdateWorker.refreshLibrary(
            seriesRepository = seriesRepository,
            chapterRepository = chapterRepository,
            runAttemptCount = 2,
        )
        assertEquals(ListenableWorker.Result.failure(), failureResult)
        assertEquals(listOf(series1, series2, series3), chapterRepository.refreshedSeries)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun scheduleOnScope_enqueuesStartupAndPeriodicWork() = runTest {
        val workManagerHelper = FakeWorkManagerHelper()
        var recordedError: Exception? = null

        LibraryUpdateWorker.scheduleOnScope(
            scope = this,
            workManagerHelper = workManagerHelper,
            dispatcher = StandardTestDispatcher(testScheduler),
            onError = { recordedError = it },
        )
        advanceUntilIdle()

        assertEquals(null, recordedError)
        assertEquals(1, workManagerHelper.enqueueCalls.size)
        assertEquals(LibraryUpdateWorker.STARTUP_WORK_NAME, workManagerHelper.enqueueCalls.single().workName)
        assertEquals(1, workManagerHelper.enqueuePeriodicCalls.size)
        assertEquals(LibraryUpdateWorker.PERIODIC_WORK_NAME, workManagerHelper.enqueuePeriodicCalls.single().workName)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun scheduleOnScope_whenSchedulingThrows_invokesOnErrorWithoutCrashing() = runTest {
        val expectedException = IllegalStateException("WorkManager not initialized")
        val failingHelper = object : WorkManagerHelper by FakeWorkManagerHelper() {
            override fun enqueueUniqueWork(
                workName: String,
                policy: ExistingWorkPolicy,
                request: androidx.work.OneTimeWorkRequest,
            ) {
                throw expectedException
            }
        }
        var recordedError: Exception? = null

        LibraryUpdateWorker.scheduleOnScope(
            scope = this,
            workManagerHelper = failingHelper,
            dispatcher = StandardTestDispatcher(testScheduler),
            onError = { recordedError = it },
        )
        advanceUntilIdle()

        assertEquals(expectedException, recordedError)
    }

    private fun testSeries(url: String, title: String) = Series(
        sourceId = 1L,
        url = url,
        title = title,
        type = ContentType.NOVEL,
    )

    private class FailingChapterRepository(
        private val delegate: FakeChapterRepository = FakeChapterRepository(),
        private val failingSeriesUrls: Set<String> = emptySet(),
    ) : ChapterRepository by delegate {
        val refreshedSeries: MutableList<Series> get() = delegate.refreshChaptersCalls

        override suspend fun refreshChapters(series: Series) {
            delegate.refreshChapters(series)
            if (series.url in failingSeriesUrls) {
                throw RuntimeException("Simulated refresh failure for ${series.url}")
            }
        }
    }
}
