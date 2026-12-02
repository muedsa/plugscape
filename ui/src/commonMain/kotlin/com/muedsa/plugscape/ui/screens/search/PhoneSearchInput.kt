package com.muedsa.plugscape.ui.screens.search

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.muedsa.plugscape.core.logFailure
import com.muedsa.plugscape.core.runCatchingCancellable
import com.muedsa.plugscape.ui.components.QrCode
import com.muedsa.plugscape.ui.components.requestFocusOnPlacement

/** 宿主在当前协程公布可扫码的地址，等待一次提交，并在取消时关闭接收服务。 */
fun interface PhoneSearchInput {
    suspend fun awaitKeyword(onReady: (String) -> Unit): String
}

/** 允许宿主为权限或断网等状态提供面向用户的错误文案。 */
class PhoneSearchInputUnavailable(message: String) : Exception(message)

@Composable
internal fun PhoneSearchInputDialog(
    input: PhoneSearchInput,
    onKeyword: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var address by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val receiveKeyword by rememberUpdatedState(onKeyword)
    val closeRequester = remember { FocusRequester() }
    var focusClose by remember { mutableStateOf(true) }

    LaunchedEffect(input) {
        runCatchingCancellable { input.awaitKeyword { address = it } }
            .onSuccess { receiveKeyword(it) }
            .onFailure { failure ->
                address = null
                error = if (failure is PhoneSearchInputUnavailable) {
                    failure.message
                } else {
                    logFailure("PhoneSearch", failure) { "启动或接收 TV 手机输入失败" }
                    "手机输入连接失败，请检查电视网络后重试。"
                }
            }
    }
    // 从系统切走也会丢弃此次扫码链接。返回页面后可以重新打开手机输入。
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { onDismiss() }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("用手机输入") },
        text = {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                val url = address
                when {
                    error != null -> Text(error.orEmpty(), color = MaterialTheme.colorScheme.error)
                    url == null -> Text("正在启动手机输入…")
                    else -> {
                        Text("将手机和电视连接到同一局域网。用手机扫码，提交关键词后电视会开始搜索。")
                        QrCode(url, description = "手机输入网址二维码")
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = onDismiss,
                modifier = if (focusClose) {
                    Modifier.requestFocusOnPlacement(closeRequester) { focusClose = false }
                } else {
                    Modifier
                },
            ) { Text("关闭") }
        },
    )
}
