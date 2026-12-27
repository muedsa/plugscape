package com.muedsa.plugscape.plugin.runtime

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

class PluginRuntimeSmokeTest {

    @Test
    fun samplePluginRunsThroughSearchDetailAndPlay() = runTest {
        val result = PluginRuntimeSmoke().run()

        assertEquals("示例搜索结果：测试", result.searchTitle)
        assertEquals("示例作品", result.detailTitle)
        assertEquals("https://example.com/e1.m3u8", result.playUrl)
    }

    @Test
    fun plainExportSupportsInitStreamAndCleanupWithoutImportingSdk() = runTest {
        val session = PluginSession(
            pluginId = "com.test.plain",
            entrySource = """
                let starts = 0;
                let cleanups = 0;
                export default {
                  async init() { starts++; },
                  getDanmakuStream(episode, emit) {
                    emit([{ text: episode.title + ":" + starts }]);
                    return () => { cleanups++; };
                  },
                  status() { return [starts, cleanups]; },
                };
            """.trimIndent(),
        )
        try {
            session.initialize()
            // 订阅是首次业务调用，收到首批后取消。JS 清理在真实线程执行，订阅也使用真实时钟，
            // 防止 runTest 在等待引擎时直接跳到清理超时。
            val batch = flow {
                session.runDanmakuStream("""{"title":"直播"}""") { emit(it) }
            }.flowOn(Dispatchers.Default).first()
            assertEquals("""[{"text":"直播:1"}]""", batch)
            assertEquals("[1,1]", session.call("status"))
        } finally {
            session.close()
        }
    }
}
