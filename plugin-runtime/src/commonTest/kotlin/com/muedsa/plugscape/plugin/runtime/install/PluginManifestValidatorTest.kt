package com.muedsa.plugscape.plugin.runtime.install

import com.muedsa.plugscape.plugin.api.SettingField
import com.muedsa.plugscape.plugin.api.SettingOption
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class PluginManifestValidatorTest {
    private val options = listOf(SettingOption("自动", ""), SettingOption("备用", "线路, \"二\""))
    private val select = SettingField("quality", "select", "清晰度", options = options)
    private val multiple = select.copy(key = "formats", type = "multiselect")

    @Test
    fun acceptsAllSupportedTypesAndExplicitEmptyChoice() {
        val fields = listOf(
            SettingField("name", "text", "名称", required = true),
            SettingField("note", "textarea", "备注", "第一行\n第二行"),
            SettingField("token", "password", "令牌"),
            SettingField("id", "hidden", "", "123"),
            SettingField("ratio", "number", "倍率", "-1.25e+2"),
            SettingField("enabled", "switch", "启用", "true"),
            SettingField("confirm", "checkbox", "确认", "false", required = true),
            select.copy(default = ""),
            multiple.copy(default = Json.encodeToString(options.map { it.value })),
        )
        PluginManifestValidator.validateSettings(fields)
        PluginManifestValidator.validateSettings(fields.map { it.copy(default = null) })
        PluginManifestValidator.validateSettings(listOf(multiple.copy(default = "[]")))
    }

    @Test
    fun validatesKeysAndChoicesWithinTheirOwnScope() {
        reject("settings[0].key", select.copy(key = " \t"))
        reject("settings[1].key", select, SettingField("quality", "hidden", "隐藏字段"))
        reject("settings[0].type", select.copy(type = "dropdown"))
        for (field in listOf(select, multiple)) {
            reject("settings[0].options", field.copy(options = emptyList()))
            reject("settings[0].options[0].label", field.copy(options = listOf(SettingOption(" ", "x"))))
            reject("settings[0].options[2].value", field.copy(options = options + SettingOption("重复", "")))
        }
    }

    @Test
    fun rejectsInvalidDefaultsWithoutEchoingTheirContents() {
        for (type in listOf("switch", "checkbox")) {
            reject("settings[0].default", SettingField("flag", type, "启用", "1"))
        }
        for (value in listOf("", "NaN", "Infinity", "1e999", "0x1.0p2", "2f")) {
            reject("settings[0].default", SettingField("ratio", "number", "倍率", value))
        }
        reject("settings[0].default", select.copy(default = "private-value"))
        for (value in listOf("bad", "{}", "[1]", "[null]", """["private-value"]""", """["",""]""")) {
            reject("settings[0].default", multiple.copy(default = value))
        }
    }

    private fun reject(path: String, vararg fields: SettingField) {
        val error = assertFailsWith<InstallException> { PluginManifestValidator.validateSettings(fields.toList()) }
        assertEquals(InstallErrorCode.INVALID_PACKAGE, error.code)
        assertTrue(path in error.message.orEmpty(), error.message)
        assertTrue("private-value" !in error.message.orEmpty())
    }
}
