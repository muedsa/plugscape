package com.muedsa.plugscape.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedIconButton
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.AlignmentLine
import androidx.compose.ui.layout.HorizontalAlignmentLine
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.muedsa.plugscape.ui.resources.Res
import com.muedsa.plugscape.ui.resources.phone_input
import org.jetbrains.compose.resources.painterResource

private val SupportingAreaTop = HorizontalAlignmentLine(::minOf)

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
        // 在组合阶段读取焦点，遥控器只移动焦点时也会触发重组并同步到手机。
        val shouldPublishFocus = canPair && focused && windowFocused && !phone.pairing
        SideEffect {
            if (shouldPublishFocus) {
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
    val fieldSupportingText: (@Composable () -> Unit)? = if (canPair && supportingText != null) {
        {
            Box(Modifier.layout { measurable, constraints ->
                val text = measurable.measure(constraints)
                // Material 3 在边框下方为辅助文字留出 4.dp。从文字的顶部向上标出边框下沿。
                layout(text.width, text.height, mapOf(SupportingAreaTop to -4.dp.roundToPx())) {
                    text.placeRelative(0, 0)
                }
            }) { supportingText() }
        }
    } else supportingText
    val field: @Composable (Modifier) -> Unit = { layout ->
        OutlinedTextField(
            value = value,
            onValueChange = onValueChange,
            label = { Text(label) },
            modifier = layout.then(fieldModifier).then(focusBinding),
            placeholder = if (placeholder == null) null else { { Text(placeholder) } },
            supportingText = fieldSupportingText,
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
        // Material 3 为浮动标签在边框上方预留半行高度，和辅助文字一样从对齐区域中扣除。
        val labelLineHeight = MaterialTheme.typography.bodySmall.lineHeight.takeIf { it.isSp } ?: 16.sp
        val outlineTop = with(LocalDensity.current) { (labelLineHeight.toDp() / 2).roundToPx() }
        // 从相邻表单项上下进入时优先编辑文字，手机配对仍可通过左键打开。
        Row(modifier.tvVerticalEntry(true, focusRequester), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            // 入口独立于文本框，遥控器可以先打开二维码，关闭配对窗口后再把焦点交给文本框。
            OutlinedIconButton(
                onClick = {
                    keyboard?.hide()
                    phone.openPairing { restoreFocus = true }
                },
                modifier = Modifier.alignBy { it.measuredHeight / 2 }.rememberTvFocus(true),
            ) {
                Icon(painterResource(Res.drawable.phone_input), contentDescription = "手机输入")
            }
            field(Modifier.weight(1f).alignBy { measured ->
                val outlineBottom = measured[SupportingAreaTop].takeUnless { it == AlignmentLine.Unspecified }
                    ?: measured.measuredHeight
                (outlineTop + outlineBottom) / 2
            })
        }
    } else {
        field(modifier)
    }
}
