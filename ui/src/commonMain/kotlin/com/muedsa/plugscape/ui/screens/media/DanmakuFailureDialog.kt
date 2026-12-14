package com.muedsa.plugscape.ui.screens.media

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.unit.dp
import com.muedsa.plugscape.ui.components.rememberTvFocus
import com.muedsa.plugscape.ui.components.requestFocusOnPlacement

/** 只由控制层的异常按钮打开，单独重试某一路不会中断另一条弹幕来源。 */
@Composable
internal fun DanmakuFailureDialog(
    failures: List<DanmakuFailure>,
    isTv: Boolean,
    onDismiss: () -> Unit,
    onDisable: () -> Unit,
    onRetry: (DanmakuFailure) -> Unit,
    onLogin: ((DanmakuFailure) -> Unit)?,
) {
    val requester = remember { FocusRequester() }
    var focusFirst by remember { mutableStateOf(isTv) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("弹幕详情") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                failures.forEachIndexed { index, failure ->
                    Text("${failure.source} · ${failure.message}")
                    Row {
                        val focus = if (focusFirst && index == 0) {
                            Modifier.requestFocusOnPlacement(requester) { focusFirst = false }
                        } else Modifier
                        TextButton(
                            onClick = { onRetry(failure) },
                            modifier = Modifier.rememberTvFocus(isTv).then(focus),
                        ) { Text("重试") }
                        if (failure.page != null && onLogin != null) {
                            TextButton(onClick = { onLogin(failure) }, modifier = Modifier.rememberTvFocus(isTv)) {
                                Text("登录或验证")
                            }
                        }
                    }
                }
            }
        },
        dismissButton = { TextButton(onClick = onDisable) { Text("关闭弹幕") } },
        confirmButton = { TextButton(onClick = onDismiss) { Text("返回") } },
    )
}
