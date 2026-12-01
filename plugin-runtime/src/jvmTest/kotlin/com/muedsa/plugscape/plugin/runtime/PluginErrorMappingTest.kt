package com.muedsa.plugscape.plugin.runtime

import com.muedsa.js.runtime.exception.ExecutionLimitException
import com.muedsa.plugscape.plugin.api.PluginError
import com.muedsa.plugscape.plugin.api.PluginPageRef
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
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
            val error = assertFailsWith<PluginError.Timeout> { session.hasMethod("search") }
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
