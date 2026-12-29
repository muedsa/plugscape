package com.muedsa.plugscape.ui.screens.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import com.muedsa.plugscape.core.AppSettings
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalComposeUiApi::class)
class DataDirectoryControlTest {
    private fun SemanticsNode.findText(text: String): SemanticsNode? =
        if (config.getOrNull(SemanticsProperties.Text)?.any { it.text == text } == true) this
        else children.firstNotNullOfOrNull { it.findText(text) }

    @Test
    fun onlyHostsProvidingADirectoryShowTheButtonAndCanRetryAfterFailure() {
        var directory by mutableStateOf<AppDataDirectory?>(null)
        val scene = ImageComposeScene(800, 600, coroutineContext = Dispatchers.Unconfined) {
            Column {
                SettingsScreen(AppSettings(), isTv = false, appUpdater = null, dataDirectory = directory) {
                    error("打开目录不应写入设置")
                }
            }
        }
        var nanos = 0L
        fun render() = repeat(3) {
            nanos += 16_666_667L
            scene.render(nanos).close()
        }
        fun find(text: String) = scene.semanticsOwners.firstNotNullOfOrNull { it.rootSemanticsNode.findText(text) }
        fun button() = assertNotNull(find("打开数据目录")).config

        try {
            render()
            assertNull(find("打开数据目录"))
            assertNull(find("清理历史日志"))

            // 用挂起的宿主回调模拟文件管理器启动，测试不打开真实目录。
            val firstAttempt = CompletableDeferred<Unit>()
            var calls = 0
            val path = "/home/测试 用户/.plugscape"
            directory = AppDataDirectory(path) {
                if (++calls == 1) firstAttempt.await()
            }
            render()
            assertNotNull(find(path))
            assertNull(find("清理历史日志"))
            assertTrue(button()[SemanticsActions.OnClick].action!!.invoke())
            render()
            assertTrue(SemanticsProperties.Disabled in button())
            assertEquals(1, calls)

            val message = "无法打开文件管理器，请复制上方路径手动打开。"
            firstAttempt.completeExceptionally(IllegalStateException("模拟打开失败"))
            render()
            assertNotNull(find(message))
            assertTrue(button()[SemanticsActions.OnClick].action!!.invoke())
            render()
            assertEquals(2, calls)
            assertNull(find(message))
        } finally {
            scene.close()
        }
    }

    @Test
    fun clearHistoryNeedsConfirmationAndReportsPartialFailureOrRetry() {
        val pending = CompletableDeferred<LogCleanupResult>()
        var calls = 0
        val directory = AppDataDirectory(
            path = "/home/demo/.plugscape",
            logs = AppLogHistory(3, 50) {
                when (++calls) {
                    1 -> pending.await()
                    2 -> error("模拟目录不可读")
                    else -> LogCleanupResult()
                }
            },
        ) { error("清理日志不应打开目录") }
        val scene = ImageComposeScene(840, 660, coroutineContext = Dispatchers.Unconfined) {
            Column {
                SettingsScreen(AppSettings(), isTv = false, appUpdater = null, dataDirectory = directory) {
                    error("清理日志不应写入设置")
                }
            }
        }
        var nanos = 0L
        fun render() = repeat(15) {
            nanos += 16_666_667L
            scene.render(nanos).close()
        }
        fun node(text: String) = assertNotNull(
            scene.semanticsOwners.firstNotNullOfOrNull { it.rootSemanticsNode.findText(text) },
            text,
        )
        fun click(text: String) {
            assertTrue(node(text).config[SemanticsActions.OnClick].action!!.invoke())
            render()
        }

        try {
            render()
            node("每次启动时保留最近 3 天的历史日志，最多 50 MiB。")
            click("清理历史日志")
            click("取消")
            assertEquals(0, calls)
            click("清理历史日志")
            click("确认清理")
            assertEquals(1, calls)
            assertTrue(SemanticsProperties.Disabled in node("正在清理…").config)
            pending.complete(LogCleanupResult(2, 1024 * 1024, 1))
            render()
            node("已清理 2 个日志文件，释放 1 MiB。有 1 个文件被占用或无法访问，请稍后重试。")
            click("清理历史日志")
            click("确认清理")
            node("清理失败，请检查日志目录权限后重试。")
            click("清理历史日志")
            click("确认清理")
            node("没有可清理的历史日志。")
            assertEquals(3, calls)
        } finally {
            scene.close()
        }
    }
}
