package com.muedsa.plugscape.ui.screens.sources

import com.muedsa.plugscape.core.PluginInstallProgress
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

class PluginInstallAttemptTest {
    @Test
    fun cancelsTheZipReaderWithoutReportingInstallFailure() = runBlocking {
        val reading = CompletableDeferred<Unit>()
        val attempt = PluginInstallAttempt(PluginInstallProgress.ReadingZip) {
            reading.complete(Unit)
            awaitCancellation()
        }
        val task = launch { attempt.run() }
        attempt.job = task
        try {
            withTimeout(5_000) {
                reading.await()
                attempt.cancelZipRead()
                task.join()
            }
            assertTrue(task.isCancelled)
            assertNull(attempt.result)
            assertEquals(PluginInstallProgress.CancellingZipRead, attempt.progress.value)
        } finally {
            task.cancelAndJoin()
        }
    }

    @Test
    fun ignoresAReadCancellationAfterHandingOffToTheInstaller() = runBlocking {
        val preparing = CompletableDeferred<Unit>()
        val attempt = PluginInstallAttempt(PluginInstallProgress.ReadingZip) { progress ->
            progress(PluginInstallProgress.PreparingPackage)
            preparing.complete(Unit)
            awaitCancellation()
        }
        val task = launch { attempt.run() }
        attempt.job = task
        try {
            withTimeout(5_000) { preparing.await() }
            attempt.cancelZipRead()
            assertTrue(task.isActive)
            assertEquals(PluginInstallProgress.PreparingPackage, attempt.progress.value)
        } finally {
            task.cancelAndJoin()
        }
    }
}
