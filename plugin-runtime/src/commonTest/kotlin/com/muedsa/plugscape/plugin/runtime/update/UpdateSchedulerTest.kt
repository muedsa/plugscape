@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.muedsa.plugscape.plugin.runtime.update

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds

class UpdateSchedulerTest {

    @Test
    fun checksAfterStartupDelayAndEveryInterval() = runTest {
        var checks = 0
        val scheduler = CoroutineUpdateScheduler(
            scope = backgroundScope,
            startupDelay = 60.seconds,
            interval = 12.hours,
            check = { checks += 1 },
        )

        scheduler.start()
        advanceTimeBy(59.seconds)
        runCurrent()
        assertEquals(0, checks)

        advanceTimeBy(2.seconds)
        runCurrent()
        assertEquals(1, checks)

        advanceTimeBy(12.hours)
        runCurrent()
        assertEquals(2, checks)

        scheduler.stop()
    }

    @Test
    fun requestCheckRunsImmediatelyAndSerializes() = runTest {
        var checks = 0
        val gate = CompletableDeferred<Unit>()
        val scheduler = CoroutineUpdateScheduler(
            scope = backgroundScope,
            startupDelay = 1.hours,
            interval = 12.hours,
            check = {
                checks += 1
                gate.await()
            },
        )

        scheduler.requestCheck()
        scheduler.requestCheck()
        runCurrent()
        assertEquals(1, checks)

        gate.complete(Unit)
        runCurrent()
        assertEquals(2, checks)
    }

    @Test
    fun stopCancelsLoop() = runTest {
        var checks = 0
        val scheduler = CoroutineUpdateScheduler(
            scope = backgroundScope,
            startupDelay = 1.seconds,
            interval = 1.seconds,
            check = { checks += 1 },
        )

        scheduler.start()
        advanceTimeBy(1.5.seconds)
        runCurrent()
        assertEquals(1, checks)

        scheduler.stop()
        advanceTimeBy(10.seconds)
        runCurrent()
        assertEquals(1, checks)
    }

    @Test
    fun stopDoesNotReportCancellationAsCheckFailure() = runTest {
        var started = false
        val failures = mutableListOf<Throwable>()
        val scheduler = CoroutineUpdateScheduler(
            scope = backgroundScope,
            startupDelay = Duration.ZERO,
            onError = { failures += it },
            check = {
                started = true
                awaitCancellation()
            },
        )

        scheduler.start()
        runCurrent()
        assertTrue(started)

        scheduler.stop()
        runCurrent()
        assertTrue(failures.isEmpty())
    }

    @Test
    fun errorsDoNotKillLoop() = runTest {
        var checks = 0
        var errors = 0
        val scheduler = CoroutineUpdateScheduler(
            scope = backgroundScope,
            startupDelay = 1.seconds,
            interval = 12.hours,
            onError = { errors += 1 },
            check = {
                checks += 1
                error("boom")
            },
        )

        scheduler.start()
        advanceTimeBy(1.seconds)
        runCurrent()
        assertEquals(1, checks)

        advanceTimeBy(12.hours)
        runCurrent()
        assertEquals(2, checks)
        assertEquals(2, errors)
        scheduler.stop()
    }
}
