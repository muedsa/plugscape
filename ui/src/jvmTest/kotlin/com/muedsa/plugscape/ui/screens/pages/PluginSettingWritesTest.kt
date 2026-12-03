package com.muedsa.plugscape.ui.screens.pages

import com.muedsa.plugscape.plugin.api.PageEvent
import com.muedsa.plugscape.plugin.api.PluginPageGateway
import com.muedsa.plugscape.plugin.api.PluginPageRef
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class PluginSettingWritesTest {
    @Test
    fun pendingEditsCompleteInOrderAfterExitAndBeforeReopening() = runBlocking {
        withTimeout(5_000) {
            val reference = PluginPageRef("com.test.settings", "settings")
            val releaseFirst = CompletableDeferred<Unit>()
            val committed = mutableListOf<Pair<String, String>>()
            val gateway = object : PluginPageGateway {
                override suspend fun getPage(page: PluginPageRef) = error("本测试只写设置")
                override suspend fun onPageEvent(page: PluginPageRef, event: PageEvent) = error("未提交表单")

                override suspend fun updateSetting(page: PluginPageRef, key: String, value: String) {
                    if (value == "初稿") releaseFirst.await()
                    committed += key to value
                }
            }
            val writes = PluginSettingWrites(this) { gateway }
            // 模拟第一笔写入尚未落盘，用户连续修改多个字段后立即返回。
            val pageScope = launch(start = CoroutineStart.UNDISPATCHED) {
                writes.save(reference, "note", "初稿") { it.getOrThrow() }
                writes.save(reference, "enabled", "true") { it.getOrThrow() }
                writes.save(reference, "note", "最终稿") { it.getOrThrow() }
                awaitCancellation()
            }
            pageScope.cancelAndJoin()
            val reopened = async(start = CoroutineStart.UNDISPATCHED) {
                writes.awaitPending(reference.pluginId)
                committed.toList()
            }
            assertFalse(reopened.isCompleted)
            releaseFirst.complete(Unit)
            assertEquals(
                listOf("note" to "初稿", "enabled" to "true", "note" to "最终稿"),
                reopened.await(),
            )
        }
    }
}
