package com.muedsa.plugscape.plugin.runtime.content

import kotlin.test.Test
import kotlin.test.assertEquals

class DanmakuParserTest {

    @Test
    fun parsesBilibiliXml() {
        val xml = """
            <i>
              <d p="1.5,1,25,16777215,0,0,0,0">滚动 &amp; 弹幕</d>
              <d p="3,5,25,16711680,0,0,0,0">顶部</d>
              <d p="4,4,25,255,0,0,0,0">底部</d>
            </i>
        """.trimIndent()

        val comments = DanmakuParser.parse(xml, "bilibili-xml")

        assertEquals(3, comments.size)
        assertEquals(1500L, comments[0].timeMs)
        assertEquals(25, comments[0].size)
        assertEquals("scroll", comments[0].mode)
        assertEquals("滚动 & 弹幕", comments[0].text)
        assertEquals("top", comments[1].mode)
        assertEquals("bottom", comments[2].mode)
    }

    @Test
    fun parsesDandanplayJson() {
        val json = """
            {
              "count": 2,
              "comments": [
                { "cid": 1, "time": 1.25, "mode": 1, "color": 16777215, "text": "danmaku" },
                { "cid": 2, "time": 2.5, "mode": 5, "color": 255, "text": "top" }
              ]
            }
        """.trimIndent()

        val comments = DanmakuParser.parse(json, "dandanplay-json")

        assertEquals(2, comments.size)
        assertEquals(1250L, comments[0].timeMs)
        assertEquals("danmaku", comments[0].text)
        assertEquals("top", comments[1].mode)
    }

    @Test
    fun parsesSimpleJson() {
        val json = """[{"timeMs":1000,"text":"hello","color":255,"size":20}]"""
        val comments = DanmakuParser.parse(json, "simple-json")
        assertEquals(1000L, comments.single().timeMs)
        assertEquals("hello", comments.single().text)
        assertEquals(20, comments.single().size)
    }
}
