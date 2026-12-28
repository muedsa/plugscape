package com.muedsa.plugscape.ui.screens.sources

import com.muedsa.plugscape.core.InstalledPlugin
import com.muedsa.plugscape.core.PluginInstallProgress
import com.muedsa.plugscape.core.PluginReplacement
import com.muedsa.plugscape.plugin.api.PluginManifest
import com.muedsa.plugscape.plugin.api.PluginPermission
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

class PluginInstallAttemptTest {
    private val change = PluginReplacement(
        pluginId = "com.test.source",
        currentName = "原插件",
        incomingName = "新插件",
        currentVersion = "1.0.0",
        incomingVersion = "1.1.0",
        currentSource = "本地 ZIP",
        incomingSource = "https://github.com/example/source",
        currentPermissions = emptySet(),
        incomingPermissions = setOf(PluginPermission.NETWORK),
        samePackage = false,
    )

    @Test
    fun eachAttemptWaitsForItsOwnDecisionAndRejectingIsNotAFailure() = runBlocking {
        val installed = InstalledPlugin(PluginManifest(change.pluginId, "测试", "1.1.0", "1.0", "main.js"))
        val install: PluginInstallOperation = { progress ->
            progress(PluginInstallProgress.PreparingPackage)
            val confirm = assertNotNull(progress.confirmReplacement)
            if (!confirm(change)) throw CancellationException("用户取消")
            progress(PluginInstallProgress.ActivatingPlugin)
            installed
        }
        val first = PluginInstallAttempt(PluginInstallProgress.ReadingZip, install)
        val retry = PluginInstallAttempt(PluginInstallProgress.ReadingZip, install)
        withTimeout(5_000) {
            val cancelled = launch { first.run() }
            first.replacement.first { it == change }
            assertEquals(PluginInstallProgress.PreparingPackage, first.progress.value)
            first.decideReplacement(false)
            first.decideReplacement(true)
            cancelled.join()
            assertTrue(cancelled.isCancelled)
            assertNull(first.replacement.value)
            assertNull(first.result)

            val accepted = launch { retry.run() }
            retry.replacement.first { it == change }
            first.decideReplacement(true)
            assertNull(retry.result)
            retry.decideReplacement(true)
            accepted.join()
            assertNull(retry.replacement.value)
            assertEquals(installed, retry.result?.getOrThrow())
            assertEquals(PluginInstallProgress.ActivatingPlugin, retry.progress.value)
        }
        Unit
    }

    @Test
    fun leavingDuringConfirmationClearsThePrompt() = runBlocking {
        val attempt = PluginInstallAttempt(PluginInstallProgress.PreparingPackage) { progress ->
            assertNotNull(progress.confirmReplacement)(change)
            error("界面已退出，不能继续安装")
        }
        withTimeout(5_000) {
            val task = launch { attempt.run() }
            attempt.replacement.first { it != null }
            task.cancelAndJoin()
        }
        assertNull(attempt.replacement.value)
        assertNull(attempt.result)
    }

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
