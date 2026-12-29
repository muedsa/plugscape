package com.muedsa.plugscape.ui.screens.sources

import com.muedsa.plugscape.core.InstalledPlugin
import com.muedsa.plugscape.core.PluginInstallProgress
import com.muedsa.plugscape.core.PluginReplacement
import com.muedsa.plugscape.core.ReleaseAssetRef
import com.muedsa.plugscape.core.ReleaseRef
import com.muedsa.plugscape.core.ReleaseRepositoryRef
import com.muedsa.plugscape.core.ReleaseTrustReason
import com.muedsa.plugscape.core.ReleaseTrustWarning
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
            val initialPrompt = assertNotNull(first.prompt.first { it?.warning == change })
            assertEquals(PluginInstallProgress.PreparingPackage, first.progress.value)
            initialPrompt.decide(false)
            initialPrompt.decide(true)
            cancelled.join()
            assertTrue(cancelled.isCancelled)
            assertNull(first.prompt.value)
            assertNull(first.result)

            val accepted = launch { retry.run() }
            val retryPrompt = assertNotNull(retry.prompt.first { it?.warning == change })
            initialPrompt.decide(true)
            assertNull(retry.result)
            retryPrompt.decide(true)
            accepted.join()
            assertNull(retry.prompt.value)
            assertEquals(installed, retry.result?.getOrThrow())
            assertEquals(PluginInstallProgress.ActivatingPlugin, retry.progress.value)
        }
        Unit
    }

    @Test
    fun trustingTheDownloadCannotApproveReplacingAnInstalledSource() = runBlocking {
        val repo = ReleaseRepositoryRef("github", "example/source", change.incomingSource)
        val warning = ReleaseTrustWarning(
            ReleaseAssetRef(ReleaseRef(repo, "1", "v1.1.0"), "4", "plugin.zip"),
            ReleaseTrustReason.PROXY_DIGEST, "https://proxy.example:443",
        )
        val attempt = PluginInstallAttempt(PluginInstallProgress.ResolvingPackage) { progress ->
            assertTrue(assertNotNull(progress.confirmReleaseTrust)(warning))
            progress(PluginInstallProgress.PreparingPackage)
            if (!assertNotNull(progress.confirmReplacement)(change)) throw CancellationException("取消替换")
            error("仅同意下载，不能替换插件")
        }
        withTimeout(5_000) {
            val task = launch { attempt.run() }
            val download = assertNotNull(attempt.prompt.first { it?.warning == warning })
            download.decide(true)
            val replacement = assertNotNull(attempt.prompt.first { it?.warning == change })
            download.decide(true)
            replacement.decide(false)
            task.join()
            assertTrue(task.isCancelled)
        }
        assertNull(attempt.prompt.value)
        assertNull(attempt.result)
    }

    @Test
    fun leavingDuringConfirmationClearsThePrompt() = runBlocking {
        val attempt = PluginInstallAttempt(PluginInstallProgress.PreparingPackage) { progress ->
            assertNotNull(progress.confirmReplacement)(change)
            error("界面已退出，不能继续安装")
        }
        withTimeout(5_000) {
            val task = launch { attempt.run() }
            attempt.prompt.first { it?.warning == change }
            task.cancelAndJoin()
        }
        assertNull(attempt.prompt.value)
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
