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
import androidx.compose.runtime.snapshotFlow
import com.muedsa.plugscape.core.logFailure
import com.muedsa.plugscape.core.runCatchingCancellable
import com.muedsa.plugscape.plugin.api.PageEvent
import com.muedsa.plugscape.plugin.api.PageField
import com.muedsa.plugscape.plugin.api.PageResult
import com.muedsa.plugscape.plugin.api.PageSpec
import com.muedsa.plugscape.plugin.api.PluginError
import com.muedsa.plugscape.plugin.api.PluginPageGateway
import com.muedsa.plugscape.plugin.api.PluginPageRef
import com.muedsa.plugscape.ui.navigation.AutoOpenPluginAuthentication
import com.muedsa.plugscape.ui.navigation.FocusRestoringScreen
import com.muedsa.plugscape.ui.navigation.PluginAuthenticationRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/** 每个导航实例持有自己的表单和页面数据，离开栈顶时停止轮询。 */
@Composable
internal fun PluginPageRoute(
    reference: PluginPageRef,
    gateway: PluginPageGateway,
    settingWrites: PluginSettingWrites,
    isTv: Boolean,
    active: Boolean,
    onAuthenticate: ((PluginPageRef, () -> Unit) -> Boolean)?,
    onResult: (PageResult) -> Unit,
    onOpenMedia: (String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val isActive by rememberUpdatedState(active)
    val handleResult by rememberUpdatedState(onResult)
    var page by remember { mutableStateOf<PageSpec?>(null) }
    var values by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var errors by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var error by remember { mutableStateOf<String?>(null) }
    var retry by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    var submitting by remember { mutableStateOf(false) }
    var authRequest by remember { mutableStateOf<PluginAuthenticationRequest?>(null) }

    fun applyPage(newPage: PageSpec, keepInput: Boolean) {
        val nextValues = newPage.inputValuesFor(page, values, keepInput)
        if (nextValues == null) {
            // 保持现有页面和输入不变，让插件返回有效页面后再替换。
            error = "插件页面包含重复字段，无法显示"
            return
        }
        values = nextValues
        errors = emptyMap()
        page = newPage
    }

    LaunchedEffect(reference, retry) {
        loading = true
        error = null
        authRequest = null
        try {
            runCatchingCancellable {
                settingWrites.awaitPending(reference.pluginId)
                gateway.getPage(reference)
            }
                .onSuccess { applyPage(it, keepInput = false) }
                .onFailure { failure ->
                    error = failure.message ?: "页面加载失败"
                    authRequest = (failure as? PluginError.AuthRequired)?.page?.let {
                        PluginAuthenticationRequest(it) { retry++ }
                    }
                }
        } finally {
            loading = false
        }
    }

    suspend fun submitEvent(target: PluginPageRef, event: PageEvent) {
        if (!isActive || submitting) return
        submitting = true
        error = null
        authRequest = null
        try {
            val result = runCatchingCancellable { gateway.onPageEvent(target, event) }
            currentCoroutineContext().ensureActive()
            if (isActive) {
                result.onSuccess { next ->
                    if (next is PageResult.Update) applyPage(next.page, keepInput = true) else handleResult(next)
                }.onFailure { failure ->
                    error = failure.message ?: "操作失败"
                    authRequest = (failure as? PluginError.AuthRequired)?.page?.let {
                        PluginAuthenticationRequest(it) {
                            scope.launch {
                                // 验证页关闭后等原页面重新成为栈顶，再提交之前的同一份表单或轮询事件。
                                snapshotFlow { isActive }.first { it }
                                submitEvent(target, event)
                            }
                        }
                    }
                }
            }
        } finally {
            submitting = false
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
        // 轮询只回传流程数据，用户填写的内容在点击动作时提交。
        val event = PageEvent(actionId, if (poll) emptyMap() else values, visible.state)
        submitEvent(reference.copy(pageId = visible.id), event)
    }

    fun updateField(field: PageField, value: String) {
        if (!isActive || submitting) return
        val key = field.key
        val changed = values[key] != value || key in errors
        values = values + (key to value)
        errors = errors - key
        if (page?.savesSettingsOnChange != true || !changed) return

        // 清单页只校验当前项。其他字段的必填提示不会拦住这次保存。
        val invalid = field.validationError(value)
        if (invalid != null) {
            errors = errors + (key to invalid)
            return
        }
        settingWrites.save(reference, key, value) { result ->
            // 后续编辑已替换输入时，较早的写入结果无需修改当前控件。
            if (values[key] == value) {
                errors = result.fold(
                    onSuccess = { errors - key },
                    onFailure = { errors + (key to "保存失败，请重试") },
                )
            }
        }
    }

    AutoOpenPluginAuthentication(authRequest, active, onAuthenticate)
    // 认证失败时暂停轮询，取消验证回到当前页后仍能阅读错误。
    val polling = page?.poll.takeIf { authRequest == null }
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
            onValueChanged = ::updateField,
            onAction = { action -> scope.launch { send(action, poll = false) } },
            onOpenMedia = onOpenMedia,
            onRetry = { retry++ },
        )
    }
}

/** 应用持有保存协程，退出设置页后，已提交的修改仍按插件分别顺序写入。 */
internal class PluginSettingWrites(
    private val scope: CoroutineScope,
    private val gateway: () -> PluginPageGateway?,
) {
    private val locks = mutableMapOf<String, Mutex>()

    suspend fun awaitPending(pluginId: String) {
        // 重进设置或打开读取同一插件设置的页面时，等之前提交的修改写入。
        locks[pluginId]?.withLock {}
    }

    fun save(reference: PluginPageRef, key: String, value: String, onResult: (Result<Unit>) -> Unit) {
        val lock = locks.getOrPut(reference.pluginId, ::Mutex)
        // 在当前输入事件中开始排队，避免调度器改变连续输入的提交顺序。
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            lock.withLock {
                val result = runCatchingCancellable {
                    checkNotNull(gateway()) { "插件设置不可用" }.updateSetting(reference, key, value)
                }.onFailure { failure ->
                    logFailure("Plugin/${reference.pluginId}", failure) { "自动保存插件设置失败" }
                }
                onResult(result)
            }
        }
    }
}

/** 隐藏字段也占用提交键；不能让重复键在构建输入映射时静默覆盖。 */
internal fun PageSpec.inputValuesFor(
    previous: PageSpec?,
    previousValues: Map<String, String>,
    keepInput: Boolean,
): Map<String, String>? {
    val seen = mutableSetOf<String>()
    if (fields.any { !seen.add(it.key) }) return null
    val previousFields = previous?.fields.orEmpty().associateBy(PageField::key)
    return fields.associate { field ->
        val oldValue = previousValues[field.key].takeIf {
            keepInput && previous?.id == id && previousFields[field.key] == field && field.type != "password"
        }
        field.key to (oldValue ?: field.initialValue())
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

/** 渲染和校验共用可见性规则。隐藏字段仍随按钮事件回传，用户无法编辑它来纠正错误。 */
internal val PageField.isVisible: Boolean
    get() = type != "hidden"

internal fun PageField.validationError(value: String): String? = when {
    !isVisible -> null
    required && type == "checkbox" && !value.toBoolean() -> "请勾选$label"
    required && type == "multiselect" && selectedValues(value).isEmpty() -> "请在${label}中至少选择一项"
    required && value.isBlank() -> "请填写$label"
    type == "number" && value.isNotBlank() && value.toDoubleOrNull()?.isFinite() != true -> "请输入有效数字"
    else -> null
}
