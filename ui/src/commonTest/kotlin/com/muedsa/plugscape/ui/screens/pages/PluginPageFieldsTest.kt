package com.muedsa.plugscape.ui.screens.pages

import com.muedsa.plugscape.plugin.api.PageAction
import com.muedsa.plugscape.plugin.api.PageField
import com.muedsa.plugscape.plugin.api.PageSpec
import com.muedsa.plugscape.plugin.api.SettingOption
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class PluginPageFieldsTest {
    @Test
    fun requiredHiddenFieldDoesNotBlockSubmissionButVisibleFieldStillDoes() {
        val hidden = PageField("origin", "表单来源", "hidden", required = true)
        val account = PageField("account", "账号", required = true)
        val page = PageSpec("login", "form", fields = listOf(hidden, account))
        val values = assertNotNull(page.inputValuesFor(null, emptyMap(), keepInput = false))

        assertEquals("", values.getValue(hidden.key))
        assertNull(hidden.validationError(values.getValue(hidden.key)))
        assertEquals("请填写账号", account.validationError(values.getValue(account.key)))
        assertNull(account.validationError("typed"))
    }

    @Test
    fun pageUpdateReplacesHiddenValueAndPreservesUserInput() {
        val hidden = PageField("origin", "表单版本", "hidden", required = true, default = "v1")
        val account = PageField("account", "账号")
        val page = PageSpec("login", "form", fields = listOf(hidden, account))
        val values = assertNotNull(page.inputValuesFor(null, emptyMap(), keepInput = false))
        assertEquals("v1", values.getValue(hidden.key))

        val updated = page.copy(fields = listOf(hidden.copy(default = "v2"), account))
        assertEquals(
            mapOf("origin" to "v2", "account" to "typed"),
            updated.inputValuesFor(page, values + ("account" to "typed"), keepInput = true),
        )
    }

    @Test
    fun duplicateHiddenAndVisibleFieldsRejectAnInitialPageOrAnUpdate() {
        val visible = PageField("account", "Account")
        val page = PageSpec("login", "form", fields = listOf(visible))
        val input = mapOf("account" to "typed")
        for (duplicate in listOf(visible, visible.copy(type = "hidden"))) {
            val invalid = page.copy(fields = listOf(visible, duplicate))
            assertNull(invalid.inputValuesFor(null, emptyMap(), keepInput = false))
            assertNull(invalid.inputValuesFor(page, input, keepInput = true))
        }
        assertEquals(input, page.inputValuesFor(page, input, keepInput = true))
    }

    @Test
    fun sameActionIdDoesNotInvalidatePageInputs() {
        val page = PageSpec(
            "settings", "form",
            fields = listOf(PageField("value", "Value", default = "initial")),
            actions = listOf(PageAction("save", "Save 1"), PageAction("save", "Save 2")),
        )
        assertEquals(mapOf("value" to "initial"), page.inputValuesFor(null, emptyMap(), keepInput = false))
    }

    @Test
    fun requiredCheckboxMustBeChecked() {
        val field = PageField("agree", "同意协议", "checkbox", required = true)

        assertEquals("false", field.initialValue())
        assertNotNull(field.validationError("false"))
        assertNull(field.validationError("true"))
        assertNull(field.copy(required = false).validationError("false"))
    }

    @Test
    fun multiselectPreservesOptionValuesAndDropsUnavailableOnes() {
        val optionWithPunctuation = "线路, \"备用\""
        val field = PageField(
            key = "sources",
            label = "线路",
            type = "multiselect",
            required = true,
            default = Json.encodeToString(listOf("removed", optionWithPunctuation, "hls", "hls")),
            options = listOf(SettingOption("HLS", "hls"), SettingOption("备用", optionWithPunctuation)),
        )

        assertEquals(listOf("hls", optionWithPunctuation), Json.decodeFromString<List<String>>(field.initialValue()))
        assertNull(field.validationError(field.initialValue()))
        assertNotNull(field.validationError("[]"))
        assertNotNull(field.validationError("""["removed"]"""))
        assertEquals("[]", field.copy(default = "旧值").initialValue())
        assertNull(field.copy(required = false).validationError("[]"))
    }
}
