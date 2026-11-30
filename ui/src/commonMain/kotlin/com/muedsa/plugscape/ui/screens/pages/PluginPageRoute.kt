package com.muedsa.plugscape.ui.screens.pages

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import com.muedsa.plugscape.core.runCatchingCancellable
import com.muedsa.plugscape.plugin.api.PageEvent
import com.muedsa.plugscape.plugin.api.PageField
import com.muedsa.plugscape.plugin.api.PageResult
import com.muedsa.plugscape.plugin.api.PageSpec
import com.muedsa.plugscape.plugin.api.PluginPageGateway
import com.muedsa.plugscape.plugin.api.PluginPageRef
import com.muedsa.plugscape.ui.navigation.FocusRestoringScreen
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/** 每个导航实例持有自己的表单和页面数据，离开栈顶时停止轮询。 */
@Composable
internal fun PluginPageRoute(
    reference: PluginPageRef,
    initialPage: PageSpec?,
    gateway: PluginPageGateway,
    isTv: Boolean,
    active: Boolean,
    onResult: (PageResult) -> Unit,
    onOpenMedia: (String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val isActive by rememberUpdatedState(active)
    val handleResult by rememberUpdatedState(onResult)
    var page by remember { mutableStateOf(initialPage) }
    var values by remember { mutableStateOf(initialPage?.fields.orEmpty().associate { it.key to it.initialValue() }) }
    var errors by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var error by remember { mutableStateOf<String?>(null) }
    var retry by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(initialPage == null) }
    var submitting by remember { mutableStateOf(false) }

    fun applyPage(newPage: PageSpec, keepInput: Boolean) {
        val previous = page
        values = newPage.fields.associate { field ->
            val oldField = previous?.fields?.firstOrNull { it.key == field.key }
            val oldValue = values[field.key].takeIf {
                keepInput && previous?.id == newPage.id && oldField == field && field.type != "password"
            }
            field.key to (oldValue ?: field.initialValue())
        }
        errors = emptyMap()
        page = newPage
    }

    LaunchedEffect(reference, retry) {
        if (initialPage != null && retry == 0) return@LaunchedEffect
        loading = true
        error = null
        try {
            runCatchingCancellable { gateway.getPage(reference) }
                .onSuccess { applyPage(it, keepInput = false) }
                .onFailure { error = it.message ?: "页面加载失败" }
        } finally {
            loading = false
        }
    }

    suspend fun send(actionId: String, poll: Boolean) {
        val visible = page ?: return
        if (!isActive || submitting) return
        if (!poll && visible.actions.firstOrNull { it.id == actionId }?.validate != false) {
            errors = visible.fields.mapNotNull { field ->
                field.validationError(values[field.key].orEmpty())?.let { field.key to it }
            }.toMap()
            if (errors.isNotEmpty()) return
        }
        submitting = true
        error = null
        try {
            // 轮询只回传流程数据，用户填写的内容在点击动作时提交。
            val event = PageEvent(actionId, if (poll) emptyMap() else values, visible.state)
            val result = runCatchingCancellable {
                gateway.onPageEvent(reference.copy(pageId = visible.id), event)
            }
            currentCoroutineContext().ensureActive()
            if (isActive) {
                result.onSuccess { next ->
                    if (next is PageResult.Update) applyPage(next.page, keepInput = true) else handleResult(next)
                }.onFailure { error = it.message ?: "操作失败" }
            }
        } finally {
            submitting = false
        }
    }

    val polling = page?.poll
    LaunchedEffect(active, page?.id, polling) {
        if (!active || polling == null) return@LaunchedEffect
        while (true) {
            delay(polling.intervalMs.coerceAtLeast(1_000))
            send(polling.action, poll = true)
        }
    }

    FocusRestoringScreen(
        isTv = isTv,
        active = active && !loading && !submitting,
        contentKey = page,
    ) {
        PluginPageScreen(
            page = page,
            isTv = isTv,
            loading = loading,
            submitting = submitting,
            error = error,
            values = values,
            fieldErrors = errors,
            onValueChanged = { field, value ->
                if (isActive && !submitting) {
                    values = values + (field to value)
                    errors = errors - field
                }
            },
            onAction = { action -> scope.launch { send(action, poll = false) } },
            onOpenMedia = onOpenMedia,
            onRetry = { retry++ },
        )
    }
}

internal fun PageField.initialValue(): String = when (type) {
    "checkbox" -> default.toBoolean().toString()
    "multiselect" -> Json.encodeToString(selectedValues(default.orEmpty()))
    "switch" -> default ?: "false"
    else -> default.orEmpty()
}

/** 只保留当前字段提供的选项。配置变更后，已移除的选项不会继续提交。 */
internal fun PageField.selectedValues(value: String): Set<String> {
    if (value.isBlank()) return emptySet()
    val values = try {
        Json.decodeFromString<Set<String>>(value)
    } catch (_: SerializationException) {
        return emptySet()
    }
    return options.mapNotNull { option -> option.value.takeIf(values::contains) }.toSet()
}

internal fun PageField.validationError(value: String): String? = when {
    required && type == "checkbox" && !value.toBoolean() -> "请勾选$label"
    required && type == "multiselect" && selectedValues(value).isEmpty() -> "请在${label}中至少选择一项"
    required && value.isBlank() -> "请填写$label"
    type == "number" && value.isNotBlank() && value.toDoubleOrNull()?.isFinite() != true -> "请输入有效数字"
    else -> null
}
