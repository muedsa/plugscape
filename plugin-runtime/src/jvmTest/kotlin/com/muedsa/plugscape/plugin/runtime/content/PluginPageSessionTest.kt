package com.muedsa.plugscape.plugin.runtime.content

import com.muedsa.plugscape.core.InstalledPlugin
import com.muedsa.plugscape.core.PluginManager
import com.muedsa.plugscape.core.SourceSearchStatus
import com.muedsa.plugscape.plugin.api.PageAction
import com.muedsa.plugscape.plugin.api.PageEvent
import com.muedsa.plugscape.plugin.api.PageResult
import com.muedsa.plugscape.plugin.api.PluginManifest
import com.muedsa.plugscape.plugin.api.PluginPageRef
import com.muedsa.plugscape.plugin.api.PluginPermission
import com.muedsa.plugscape.plugin.runtime.storage.PluginDataStores
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.flow.single
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

class PluginPageSessionTest {
    @Test
    fun closeOnlyCarriesItsType() {
        // 即使启用默认字段编码，关闭指令也不应附带业务数据。
        val json = Json { encodeDefaults = true }
        val command = """{"type":"close"}"""
        assertEquals(command, json.encodeToString<PageResult>(PageResult.Close))
        assertSame(PageResult.Close, json.decodeFromString<PageResult>(command))
    }

    @Test
    fun detailActionsShareThePageEventBridge() = runBlocking {
        val plugin = InstalledPlugin(PluginManifest("com.test.detail", "详情操作测试", "1.0.0", "1.0", entry = "main.js"))
        val source = """
            import { defineSource } from "@plugscape/sdk";

            export default defineSource({
              getDetail(id) {
                return {
                  id, title: "测试作品",
                  actions: [{ id: "saved", label: "站点收藏", style: "secondary" }, { id: "silent", label: "记录" }],
                };
              },
              onPageEvent(pageId, event) {
                if (Object.keys(event.values).length !== 0) throw new Error("unexpected form values");
                if (pageId === "detail") {
                  if (event.state.mediaId !== "video-1" || event.state.lineId !== "main") {
                    throw new Error("incorrect detail context");
                  }
                  if (event.actionId === "saved") return { type: "toast", message: "已收藏" };
                  if (event.actionId === "silent") return { type: "none" };
                }
                if (pageId === "settings-info" && Object.keys(event.state).length === 0) {
                  return { type: "toast", message: "设置已保存" };
                }
                throw new Error("unexpected event");
              },
            });
        """.trimIndent()
        val manager = object : PluginManager {
            override fun installed() = listOf(plugin)
            override fun entrySource(pluginId: String) = source
            override suspend fun setEnabled(pluginId: String, enabled: Boolean) = Unit
            override suspend fun setGlobalSearch(pluginId: String, enabled: Boolean) = Unit
            override suspend fun reload(pluginId: String) = Unit
        }
        val service = PluginContentService(manager)
        try {
            val pluginId = plugin.manifest.id
            val detail = service.getDetail(pluginId, "video-1")
            assertEquals(listOf(PageAction("saved", "站点收藏", "secondary"), PageAction("silent", "记录")), detail.actions)
            val reference = PluginPageRef(pluginId, "detail")
            val state = mapOf("mediaId" to "video-1", "lineId" to "main")
            assertEquals(PageResult.Toast("已收藏"), service.onPageEvent(reference, PageEvent("saved", state = state)))
            assertEquals(PageResult.None, service.onPageEvent(reference, PageEvent("silent", state = state)))
            assertEquals(
                PageResult.Toast("设置已保存"),
                service.onPageEvent(PluginPageRef(pluginId, "settings-info"), PageEvent("save")),
            )
        } finally {
            service.close()
        }
    }

    @Test
    fun manifestSettingsAutosaveIndividualFieldsAndRestoreSelections() = runBlocking {
        val plugin = InstalledPlugin(
            Json.decodeFromString<PluginManifest>(
                """
                {
                  "id": "com.test.form", "name": "表单测试", "version": "1.0.0", "apiVersion": "1.0",
                  "entry": "main.js",
                  "settings": [
                    {"key": "note", "type": "textarea", "label": "备注", "required": true, "placeholder": "填写备注"},
                    {"key": "flag", "type": "checkbox", "label": "启用"},
                    {"key": "formats", "type": "multiselect", "label": "格式",
                     "options": [{"label": "HLS", "value": "hls"}, {"label": "MP4", "value": "mp4"}]},
                    {"key": "preview", "type": "switch", "label": "预览"}
                  ]
                }
                """.trimIndent(),
            ),
        )
        val manager = object : PluginManager {
            override fun installed() = listOf(plugin)
            override fun entrySource(pluginId: String) = error("清单设置由宿主生成")
            override suspend fun setEnabled(pluginId: String, enabled: Boolean) = Unit
            override suspend fun setGlobalSearch(pluginId: String, enabled: Boolean) = Unit
            override suspend fun reload(pluginId: String) = Unit
        }
        val data = PluginDataStores()
        val service = PluginContentService(manager, data = data)
        val settings = PluginPageRef(plugin.manifest.id, "settings")
        val form = service.getPage(settings)
        assertTrue(form.savesSettingsOnChange)
        assertTrue(form.actions.isEmpty())
        val fields = form.fields
        assertEquals(listOf("textarea", "checkbox", "multiselect", "switch"), fields.map { it.type })
        assertEquals(true, fields[0].required)
        assertEquals("填写备注", fields[0].placeholder)
        assertEquals(listOf("", "false", "[]", "false"), fields.map { it.default })
        assertEquals(listOf("hls", "mp4"), fields[2].options.map { it.value })

        val values = mapOf("note" to "第一行\n第二行", "flag" to "true", "formats" to """["hls","mp4"]""")
        // 必填备注仍为空时也可以保存其他字段。随后更新备注，已写入的选择应该保留。
        service.updateSetting(settings, "flag", "true")
        service.updateSetting(settings, "note", "第一行")
        service.updateSetting(settings, "formats", """["hls","mp4"]""")
        service.updateSetting(settings, "note", "第一行\n第二行")
        assertFailsWith<IllegalArgumentException> { service.updateSetting(settings, "unknown", "value") }
        assertEquals(values, data.settings.read(settings.pluginId))
        val reopened = PluginContentService(manager, data = data).getPage(settings)
        // 未修改的开关仍取清单缺省值，不把它写入用户存储。
        assertEquals(values + ("preview" to "false"), reopened.fields.associate { it.key to it.default })
    }

    @Test
    fun loginPageSharesCookiesAcrossCallsForThatSourceOnly() = runBlocking {
        val permissions = setOf(PluginPermission.NETWORK)
        val first = InstalledPlugin(
            PluginManifest("com.test.first", "第一个源", "1.0.0", "1.0", entry = "main.js", permissions = permissions),
        )
        val other = InstalledPlugin(
            PluginManifest("com.test.other", "第二个源", "1.0.0", "1.0", entry = "main.js", permissions = permissions),
        )
        val source = """
            import { defineSource, http, SourceError } from "@plugscape/sdk";

            export default defineSource({
              async search() {
                const response = await http.fetch("https://example.test/search");
                if (response.status === 401) throw new SourceError("AUTH_REQUIRED", "请登录");
                return { items: [{ id: "1", title: "已登录" }] };
              },
              getPage(pageId) {
                if (pageId !== "login") throw new SourceError("NOT_FOUND", "测试页面不存在");
                return {
                  id: "login", type: "form", title: "测试登录",
                  actions: [{ id: "submit", label: "登录" }],
                };
              },
              async onPageEvent(pageId, event) {
                if (pageId !== "login" || event.actionId !== "submit") throw new Error("unexpected event");
                await http.fetch("https://example.test/login", { method: "POST" });
                return { type: "close" };
              },
            });
        """.trimIndent()
        val manager = object : PluginManager {
            override fun installed() = listOf(first, other)
            override fun entrySource(pluginId: String) = source
            override suspend fun setEnabled(pluginId: String, enabled: Boolean) = Unit
            override suspend fun setGlobalSearch(pluginId: String, enabled: Boolean) = Unit
            override suspend fun reload(pluginId: String) = Unit
        }
        val engine = MockEngine { request ->
            when {
                request.url.encodedPath == "/login" -> respond(
                    content = "",
                    headers = headersOf(HttpHeaders.SetCookie, "session=demo; Path=/"),
                )
                request.headers[HttpHeaders.Cookie]?.contains("session=demo") == true -> respond("")
                else -> respond("", HttpStatusCode.Unauthorized)
            }
        }
        val service = PluginContentService(manager, httpClientFactory = { HttpClient(engine) })
        try {
            val search = SearchCoordinator(manager, service)
            val page = PluginPageRef(first.manifest.id, "login")
            assertEquals(SourceSearchStatus.NEEDS_AUTH, search.search("测试", sourceId = page.pluginId).single().status)
            val login = service.getPage(page)
            assertEquals("测试登录", login.title)
            assertFalse(login.savesSettingsOnChange)
            assertEquals("submit", login.actions.single().id)
            assertSame(PageResult.Close, service.onPageEvent(page, PageEvent("submit")))
            assertEquals("已登录", search.search("测试", sourceId = page.pluginId).single().items.single().title)
            assertEquals(
                SourceSearchStatus.NEEDS_AUTH,
                search.search("测试", sourceId = other.manifest.id).single().status,
            )
        } finally {
            service.close()
            engine.close()
        }
    }
}
