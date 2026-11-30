package com.muedsa.plugscape.ui.screens.pages

import com.muedsa.plugscape.plugin.api.PageField
import com.muedsa.plugscape.plugin.api.SettingOption
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class PluginPageFieldsTest {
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
