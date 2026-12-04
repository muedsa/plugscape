package com.muedsa.plugscape.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.muedsa.plugscape.core.logFailure
import com.muedsa.plugscape.core.runCatchingCancellable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

/** 手机网页可读取的当前输入框信息。密码框用 null 表示，已有密码只留在宿主内。 */
data class PhoneInputField(
    val id: Long,
    val label: String,
    val value: String?,
    val singleLine: Boolean,
    val inputMode: String,
)

/** 由 TV 宿主提供局域网接收服务，协程结束时关闭监听。 */
fun interface PhoneTextInput {
    suspend fun serve(
        fields: StateFlow<PhoneInputField?>,
        onInput: suspend (fieldId: Long, text: String) -> Unit,
        onReady: (String) -> Unit,
    )
}

class PhoneTextInputUnavailable(message: String) : Exception(message)

/** 在界面线程维护焦点和写入回调。每次重新获得焦点分配新编号，丢弃上一个输入框的延迟消息。 */
internal class PhoneInputFocus {
    private val focusedField = MutableStateFlow<PhoneInputField?>(null)
    val fields: StateFlow<PhoneInputField?> = focusedField.asStateFlow()
    private var owner: Any? = null
    private var nextId = 0L
    private var onChange: ((String) -> Unit)? = null

    fun update(
        owner: Any,
        label: String,
        value: String,
        singleLine: Boolean,
        inputMode: String,
        password: Boolean,
        onChange: (String) -> Unit,
    ) {
        val id = if (this.owner === owner) requireNotNull(focusedField.value).id else ++nextId
        this.owner = owner
        this.onChange = onChange
        focusedField.value = PhoneInputField(id, label, value.takeUnless { password }, singleLine, inputMode)
    }

    fun clear(owner: Any) {
        if (this.owner !== owner) return
        this.owner = null
        onChange = null
        focusedField.value = null
    }

    fun receive(fieldId: Long, text: String) {
        val field = focusedField.value?.takeIf { it.id == fieldId } ?: return
        onChange?.invoke(if (field.singleLine) text.replace("\r", "").replace("\n", "") else text)
    }
}

internal data class PhoneInputAccess(
    val focus: PhoneInputFocus,
    val pairing: Boolean,
    val openPairing: (restoreFieldFocus: () -> Unit) -> Unit,
)

internal val LocalPhoneInput = staticCompositionLocalOf<PhoneInputAccess?> { null }
internal val LocalPhoneInputPageActive = compositionLocalOf { true }

/** 二维码窗口与服务生命周期分离，切换输入框和关闭二维码窗口都沿用同一地址。 */
@Composable
internal fun PhoneInputHost(input: PhoneTextInput?, content: @Composable () -> Unit) {
    if (input == null) {
        content()
        return
    }
    val focus = remember(input) { PhoneInputFocus() }
    var listening by remember(input) { mutableStateOf(false) }
    var restoreFieldFocus by remember(input) { mutableStateOf<(() -> Unit)?>(null) }
    var address by remember(input) { mutableStateOf<String?>(null) }
    var error by remember(input) { mutableStateOf<String?>(null) }

    LaunchedEffect(input, listening) {
        if (!listening) return@LaunchedEffect
        runCatchingCancellable {
            input.serve(
                fields = focus.fields,
                onInput = { id, text -> withContext(Dispatchers.Main.immediate) { focus.receive(id, text) } },
                onReady = { address = it },
            )
        }.onFailure { failure ->
            address = null
            listening = false
            error = if (failure is PhoneTextInputUnavailable) failure.message else {
                logFailure("PhoneInput", failure) { "启动或接收 TV 手机输入失败" }
                "手机输入连接失败，请检查电视网络后重试。"
            }
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        listening = false
        restoreFieldFocus = null
        address = null
        error = null
    }

    fun closePairing() {
        val restore = restoreFieldFocus
        restoreFieldFocus = null
        restore?.invoke()
    }

    val access = PhoneInputAccess(focus, restoreFieldFocus != null) { restore ->
        error = null
        restoreFieldFocus = restore
        listening = true
    }
    CompositionLocalProvider(LocalPhoneInput provides access) { content() }

    if (restoreFieldFocus != null) {
        PhoneInputDialog(
            address = address,
            error = error,
            onDismiss = ::closePairing,
            onStop = {
                listening = false
                address = null
                closePairing()
            },
        )
    }
}

@Composable
private fun PhoneInputDialog(address: String?, error: String?, onDismiss: () -> Unit, onStop: () -> Unit) {
    val closeRequester = remember { FocusRequester() }
    var focusClose by remember { mutableStateOf(true) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("用手机输入") },
        text = {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                when {
                    error != null -> Text(error, color = MaterialTheme.colorScheme.error)
                    address == null -> Text("正在启动手机输入…")
                    else -> {
                        Text("用同一局域网中的手机扫码，关闭此窗口后，手机输入会实时送到电视当前聚焦的文本框。")
                        QrCode(address, description = "手机输入网址二维码")
                    }
                }
            }
        },
        dismissButton = {
            if (address != null) TextButton(onClick = onStop) { Text("断开") }
        },
        confirmButton = {
            TextButton(
                onClick = onDismiss,
                modifier = if (focusClose) {
                    Modifier.requestFocusOnPlacement(closeRequester) { focusClose = false }
                } else Modifier,
            ) { Text("关闭") }
        },
    )
}
