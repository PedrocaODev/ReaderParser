package com.opus.readerparser.workers

import androidx.work.BackoffPolicy
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import com.opus.readerparser.fakes.FakeWorkManagerHelper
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
}
