package com.muedsa.plugscape.ui

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import com.muedsa.plugscape.core.SourceSearchGateway
import com.muedsa.plugscape.core.SourceSearchResult
import com.muedsa.plugscape.core.SourceSearchStatus
import com.muedsa.plugscape.plugin.api.PageAction
import com.muedsa.plugscape.plugin.api.PageEvent
import com.muedsa.plugscape.plugin.api.PageResult
import com.muedsa.plugscape.plugin.api.PageSpec
import com.muedsa.plugscape.plugin.api.PluginPageGateway
import com.muedsa.plugscape.plugin.api.PluginPageRef
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOf
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** 通过应用的实际导航栈区分普通子页关闭、用户返回和插件确认完成。 */
@OptIn(ExperimentalComposeUiApi::class)
class PluginPageNavigationTest {
    @Test
    fun onlyClosingTheAuthenticationPageRetriesTheOriginalSearch() {
        val login = PluginPageRef("demo", "login")
        val searches = mutableListOf<Pair<String, String?>>()
        val opened = mutableListOf<String>()
        val events = mutableListOf<String>()
        val search = object : SourceSearchGateway {
            override fun search(query: String, page: Int, sourceId: String?) = flowOf(
                if ("login.ok" in events) {
                    SourceSearchResult("demo", "示例", SourceSearchStatus.SUCCESS)
                } else {
                    SourceSearchResult("demo", "示例", SourceSearchStatus.NEEDS_AUTH, authPage = login)
                },
            ).also { searches.add(query to sourceId) }

            override fun searchSource(sourceId: String, query: String, page: Int) = error("不应切换到插件内搜索")
        }
        val pages = object : PluginPageGateway {
            override suspend fun getPage(page: PluginPageRef): PageSpec {
                opened.add(page.pageId)
                val actions = when (page) {
                    login -> listOf(PageAction("help", "说明"), PageAction("ok", "验证成功"))
                    PluginPageRef("demo", "help") -> listOf(PageAction("done", "关闭说明"))
                    else -> error("未知页面 $page")
                }
                return PageSpec(page.pageId, "message", actions = actions)
            }

            override suspend fun onPageEvent(page: PluginPageRef, event: PageEvent): PageResult {
                events.add("${page.pageId}.${event.actionId}")
                return if (event.actionId == "help") PageResult.OpenPage("help") else PageResult.Close
            }

            override suspend fun updateSetting(page: PluginPageRef, key: String, value: String) = error("不应写入设置")
        }
        val scene = ImageComposeScene(900, 600, coroutineContext = Dispatchers.Unconfined) {
            App(searchGateway = search, pageGateway = pages)
        }
        var nanos = 0L
        fun render() = repeat(12) {
            nanos += 16_666_667L
            scene.render(nanos).close()
        }
        fun SemanticsNode.find(match: (SemanticsNode) -> Boolean): SemanticsNode? =
            if (match(this)) this else children.firstNotNullOfOrNull { it.find(match) }

        fun node(label: String, match: (SemanticsNode) -> Boolean) =
            scene.semanticsOwners.firstNotNullOfOrNull { it.rootSemanticsNode.find(match) }
                ?: error("找不到控件 $label，已打开页面 $opened，已提交事件 $events")

        fun click(label: String, role: Role = Role.Button) {
            val target = node(label) {
                it.config.getOrNull(SemanticsProperties.Role) == role &&
                    it.config.getOrNull(SemanticsProperties.Text)?.any { text -> text.text == label } == true
            }
            assertTrue(target.config[SemanticsActions.OnClick].action!!.invoke(), label)
            render()
        }

        try {
            render()
            click("搜索", Role.Tab)
            val input = node("搜索框") { SemanticsActions.SetText in it.config }
            assertTrue(input.config[SemanticsActions.SetText].action!!.invoke(AnnotatedString("测试")))
            render()
            click("搜索")
            // 验证页打开的说明页没有重试回调，关闭后仍停留在原验证页。
            click("说明")
            click("关闭说明")
            assertEquals(listOf("login", "help"), opened)
            assertEquals(1, searches.size)
            click("← 返回")
            assertEquals(listOf("login", "help"), opened)
            assertEquals(1, searches.size)
            // 取消后可以手动再次进入，成功后只重试原关键词对应的单个来源。
            click("登录此来源")
            click("验证成功")
            assertEquals(listOf("login", "help", "login"), opened)
            assertEquals(listOf("测试" to null, "测试" to "demo"), searches)
            assertEquals(listOf("login.help", "help.done", "login.ok"), events)
        } finally {
            scene.close()
        }
    }
}
