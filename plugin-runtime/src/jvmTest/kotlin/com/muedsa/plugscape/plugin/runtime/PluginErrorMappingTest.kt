package com.muedsa.plugscape.plugin.runtime

import com.muedsa.js.runtime.exception.ExecutionLimitException
import com.muedsa.plugscape.core.PluginExecutionSettings
import com.muedsa.plugscape.plugin.api.PluginError
import com.muedsa.plugscape.plugin.api.PluginPageRef
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class PluginErrorMappingTest {

    @Test
    fun mapsSourceErrorsToPluginErrors() {
        runBlocking {
            assertMapped("AUTH_REQUIRED", PluginError.AuthRequired::class)
            assertMapped("RATE_LIMITED", PluginError.RateLimited::class)
            assertMapped("NOT_FOUND", PluginError.NotFound::class)
            assertMapped("PARSE", PluginError.Parse::class)
            assertMapped("NETWORK", PluginError.Network::class)
            assertMapped("TIMEOUT", PluginError.Timeout::class)
            assertMapped("PERMISSION_DENIED", PluginError.PermissionDenied::class)
        }
    }

    @Test
    fun preservesAuthenticationMessageAndOpensOnlyAnExplicitPage() = runBlocking {
        val session = PluginSession(
            pluginId = "com.example.catalog",
            entrySource = """
                import { defineSource, SourceError } from "@plugscape/sdk";

                export default defineSource({
                  catalog(selection, cursor) {
                    if (cursor === "next") {
                      throw new SourceError("AUTH_REQUIRED", "目录需要验证码", {
                        pageId: "catalog-captcha",
                        args: { challengeId: "challenge-42" },
                      });
                    }
                    if (cursor === "blank") {
                      throw new SourceError("AUTH_REQUIRED", "请检查账户", { pageId: " " });
                    }
                    throw new SourceError("AUTH_REQUIRED");
                  },
                });
            """.trimIndent(),
        )
        try {
            session.initialize()
            val next = assertFailsWith<PluginError.AuthRequired> { session.call("catalog", """[{}, "next"]""") }
            assertEquals("目录需要验证码", next.message)
            assertEquals(
                PluginPageRef("com.example.catalog", "catalog-captcha", mapOf("challengeId" to "challenge-42")),
                next.page,
            )

            val blank = assertFailsWith<PluginError.AuthRequired> { session.call("catalog", """[{}, "blank"]""") }
            assertEquals("请检查账户", blank.message)
            assertNull(blank.page)

            val missing = assertFailsWith<PluginError.AuthRequired> { session.call("catalog", "[{}]") }
            assertEquals("需要登录或验证", missing.message)
            assertNull(missing.page)
        } finally {
            session.close()
        }
    }

    @Test
    fun preservesCallerTimeoutAndMapsOnlyTheMethodTimeout() = runTest {
        val session = PluginSession(
            pluginId = "com.example.timeout",
            entrySource = """
                import { defineSource } from "@plugscape/sdk";

                export default defineSource({
                  search() {
                    return new Promise(() => {});
                  },
                });
            """.trimIndent(),
            callTimeout = 1.seconds,
        )
        try {
            session.initialize()
            assertNull(withTimeoutOrNull(10.milliseconds) { session.call("search") })
            assertFailsWith<PluginError.Timeout> { session.call("search") }
        } finally {
            session.close()
        }
    }

    @Test
    fun boundsDanmakuCleanupWhenExecutionIsUnlimited() = assertDanmakuCleanupTimesOut(
        executionTimeout = PluginExecutionSettings(timeoutSeconds = 0).timeout,
        cleanupTimeout = PluginExecutionSettings.Default.timeout,
    )

    @Test
    fun usesConfiguredExecutionTimeoutForDanmakuCleanup() = assertDanmakuCleanupTimesOut(
        executionTimeout = PluginExecutionSettings(timeoutSeconds = 60).timeout,
        cleanupTimeout = 60.seconds,
    )

    @Test
    fun appliesTimeoutWhileEvaluatingEntryModule() = runBlocking {
        val session = PluginSession(
            pluginId = "com.example.entry-timeout",
            entrySource = """
                await new Promise(() => {});
                export default {};
            """.trimIndent(),
            callTimeout = 500.milliseconds,
        )
        try {
            val error = assertFailsWith<PluginError.Timeout> { session.initialize() }
            assertEquals("插件入口", error.method)
        } finally {
            session.close()
        }
    }

    @Test
    fun appliesStepBudgetWhenReadingAnExport(): Unit = runBlocking {
        val session = PluginSession(
            pluginId = "com.example.export-budget",
            entrySource = """
                export default {
                  get search() {
                    let total = 0;
                    for (let index = 0; index < 20000; index++) total += index;
                    return () => total;
                  },
                };
            """.trimIndent(),
            maxExecutionSteps = 10_000,
        )
        try {
            session.initialize()
            val error = assertFailsWith<PluginError.Timeout> { session.missingMethods(listOf("search")) }
            assertIs<ExecutionLimitException>(error.cause)
        } finally {
            session.close()
        }
    }

    @Test
    fun appliesStepBudgetAfterAwaitingInsideBusinessCallback(): Unit = runBlocking {
        val session = PluginSession(
            pluginId = "com.example.callback-budget",
            entrySource = """
                import { defineSource } from "@plugscape/sdk";

                export default defineSource({
                  async search() {
                    await Promise.resolve();
                    let total = 0;
                    for (let index = 0; index < 20000; index++) total += index;
                    return { items: [], total };
                  },
                });
            """.trimIndent(),
            maxExecutionSteps = 10_000,
        )
        try {
            session.initialize()
            val error = assertFailsWith<PluginError.Timeout> { session.call("search") }
            assertEquals("search", error.method)
            assertIs<ExecutionLimitException>(error.cause)
        } finally {
            session.close()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun assertDanmakuCleanupTimesOut(executionTimeout: Duration, cleanupTimeout: Duration) = runBlocking {
        // 手动推进清理的时限。JS 引擎在真实线程执行，用宿主调用确认清理函数已进入等待。
        val dispatcher = UnconfinedTestDispatcher()
        val scheduler = dispatcher.scheduler
        val receiving = CompletableDeferred<Unit>()
        val cleanupStarted = CompletableDeferred<Unit>()
        val releaseAssetRead = CompletableDeferred<Unit>()
        val session = PluginSession(
            pluginId = "com.example.danmaku-cleanup",
            entrySource = """
                import { assets, defineSource } from "@plugscape/sdk";

                export default defineSource({
                  getDanmakuStream(episode, emit) {
                    emit([{ text: "订阅已就绪" }]);
                    return () => assets.readBytes("cleanup.bin");
                  },
                });
            """.trimIndent(),
            callTimeout = executionTimeout,
            readAsset = {
                cleanupStarted.complete(Unit)
                releaseAssetRead.await()
                byteArrayOf()
            },
        )
        try {
            session.initialize()
            val subscription = launch(dispatcher) {
                session.runDanmakuStream("""{"id":"episode","title":"直播"}""") { receiving.complete(Unit) }
            }
            withTimeout(5.seconds) { receiving.await() }
            subscription.cancel()
            withTimeout(5.seconds) { cleanupStarted.await() }

            scheduler.advanceTimeBy(cleanupTimeout.inWholeMilliseconds - 1)
            scheduler.runCurrent()
            assertFalse(subscription.isCompleted)
            scheduler.advanceTimeBy(1)
            scheduler.runCurrent()
            withTimeout(5.seconds) { subscription.join() }
            assertTrue(subscription.isCancelled)
        } finally {
            // 回归失败时也允许模拟读资源结束，避免测试自身卡在插件清理中。
            releaseAssetRead.complete(Unit)
            session.close()
        }
    }

    private suspend fun assertMapped(code: String, expected: kotlin.reflect.KClass<out PluginError>) {
        val plugin = """
            import { defineSource, SourceError } from "@plugscape/sdk";

            export default defineSource({
              async search() {
                throw new SourceError("$code", "boom");
              },
            });
        """.trimIndent()
        val session = PluginSession(
            pluginId = "com.example.error",
            entrySource = plugin,
        )
        try {
            session.initialize()
            assertFailsWith(expected, "unexpected error for $code") { session.call("search", "[]") }
        } finally {
            session.close()
        }
    }
}
