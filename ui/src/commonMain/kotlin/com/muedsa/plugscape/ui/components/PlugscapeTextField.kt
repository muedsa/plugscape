package com.muedsa.plugscape.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp

/** 文本框共用原有编辑回调，TV 聚焦后可同时接收手机网页输入。 */
@Composable
internal fun PlugscapeTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    fieldModifier: Modifier = Modifier,
    placeholder: String? = null,
    supportingText: (@Composable () -> Unit)? = null,
    enabled: Boolean = true,
    readOnly: Boolean = false,
    singleLine: Boolean = false,
    minLines: Int = 1,
    maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE,
    isError: Boolean = false,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
) {
    val phone = LocalPhoneInput.current
    val canPair = phone != null && LocalPhoneInputPageActive.current && enabled && !readOnly
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    val keyboard = LocalSoftwareKeyboardController.current
    val focusRequester = remember { FocusRequester() }
    val owner = remember { Any() }
    var focused by remember { mutableStateOf(false) }
    var restoreFocus by remember { mutableStateOf(false) }
    val onChange by rememberUpdatedState(onValueChange)

    if (phone != null) {
        val keyboardType = keyboardOptions.keyboardType
        val password = visualTransformation is PasswordVisualTransformation ||
            keyboardType == KeyboardType.Password || keyboardType == KeyboardType.NumberPassword
        val inputMode = when (keyboardType) {
            KeyboardType.Uri -> "url"
            KeyboardType.Email -> "email"
            KeyboardType.Phone -> "tel"
            KeyboardType.Number, KeyboardType.NumberPassword -> "numeric"
            KeyboardType.Decimal -> "decimal"
            else -> "text"
        }
        SideEffect {
            if (canPair && focused && windowFocused && !phone.pairing) {
                phone.focus.update(owner, label, value, singleLine, inputMode, password) { onChange(it) }
            } else {
                phone.focus.clear(owner)
            }
        }
        DisposableEffect(phone.focus, owner) {
            onDispose { phone.focus.clear(owner) }
        }
    }

    val focusBinding = if (phone == null) Modifier else {
        val requester = if (restoreFocus && windowFocused) {
            Modifier.requestFocusOnPlacement(focusRequester) {
                restoreFocus = false
                keyboard?.hide()
            }
        } else Modifier.focusRequester(focusRequester)
        requester.onFocusChanged { focus ->
            focused = focus.isFocused
            if (!focused) phone.focus.clear(owner)
        }
    }
    val field: @Composable (Modifier) -> Unit = { layout ->
        OutlinedTextField(
            value = value,
            onValueChange = onValueChange,
            label = { Text(label) },
            modifier = layout.then(fieldModifier).then(focusBinding),
            placeholder = if (placeholder == null) null else { { Text(placeholder) } },
            supportingText = supportingText,
            enabled = enabled,
            readOnly = readOnly,
            singleLine = singleLine,
            minLines = minLines,
            maxLines = maxLines,
            isError = isError,
            visualTransformation = visualTransformation,
            keyboardOptions = keyboardOptions,
            keyboardActions = keyboardActions,
        )
    }
    if (canPair) {
        Row(modifier, horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            // 手机输入入口在文本框外，遥控器可以先打开二维码，再把焦点交给文本框。
            OutlinedButton(
                onClick = {
                    keyboard?.hide()
                    phone.openPairing { restoreFocus = true }
                },
                modifier = Modifier.rememberTvFocus(true),
            ) { Text("手机输入") }
            field(Modifier.weight(1f))
        }
    } else {
        field(modifier)
    }
}
