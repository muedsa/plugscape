package com.muedsa.plugscape.plugin.runtime

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.test.runTest

class PluginRuntimeSmokeTest {

    @Test
    fun samplePluginRunsThroughSearchDetailAndPlay() = runTest {
        val result = PluginRuntimeSmoke().run()

        assertEquals("示例搜索结果：测试", result.searchTitle)
        assertEquals("示例作品", result.detailTitle)
        assertEquals("https://example.com/e1.m3u8", result.playUrl)
    }
}
