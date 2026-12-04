package com.muedsa.plugscape.ui.components

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull

class PhoneInputFocusTest {
    @Test
    fun ignoresEditsFromAnEarlierFocusEvenWhenTheSameFieldIsFocusedAgain() {
        val focus = PhoneInputFocus()
        val search = Any()
        val notes = Any()
        val edits = mutableListOf<String>()
        focus.update(search, "搜索", "", true, "text", password = false, onChange = edits::add)
        val searchId = requireNotNull(focus.fields.value).id
        focus.receive(searchId, "第一行\n第二行")

        focus.update(notes, "备注", "", false, "text", password = false, onChange = edits::add)
        val notesId = requireNotNull(focus.fields.value).id
        focus.clear(search)
        focus.receive(searchId, "旧输入")
        focus.receive(notesId, "多行\n文本")
        focus.clear(notes)
        focus.receive(notesId, "失焦后输入")
        assertNull(focus.fields.value)

        focus.update(search, "搜索", "", true, "text", password = false, onChange = edits::add)
        val newSearchId = requireNotNull(focus.fields.value).id
        assertNotEquals(searchId, newSearchId)
        focus.receive(searchId, "重新聚焦前的输入")
        focus.receive(newSearchId, "")
        assertEquals(listOf("第一行第二行", "多行\n文本", ""), edits)
    }

    @Test
    fun keepsTheSameFocusIdOnRecompositionAndDoesNotPublishPasswords() {
        val focus = PhoneInputFocus()
        val password = Any()
        val edits = mutableListOf<String>()
        focus.update(password, "密码", "已保存密码", true, "text", password = true, onChange = edits::add)
        val id = requireNotNull(focus.fields.value).id
        focus.update(password, "密码", "已修改密码", true, "text", password = true, onChange = edits::add)
        assertEquals(id, focus.fields.value?.id)
        assertNull(focus.fields.value?.value)
        focus.receive(id, "从手机输入")
        assertEquals(listOf("从手机输入"), edits)
    }
}
