package com.muedsa.plugscape.ui.screens.sources

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.muedsa.plugscape.core.InstalledPlugin
import com.muedsa.plugscape.core.PluginInstallProgress
import com.muedsa.plugscape.core.PluginInstallProgressListener
import com.muedsa.plugscape.core.runCatchingCancellable
import com.muedsa.plugscape.ui.components.rememberTvFocus
import com.muedsa.plugscape.ui.components.requestFocusOnPlacement
import kotlinx.coroutines.flow.MutableStateFlow

typealias PluginInstallOperation = suspend (PluginInstallProgressListener) -> InstalledPlugin

/** 宿主选出的本地 ZIP。外部应用打开的 ZIP 需要在界面中确认，消费后仍可用同一操作重试。 */
class PluginZipImport(
    val install: PluginInstallOperation,
    val onHandled: () -> Unit,
    val requiresConfirmation: Boolean = false,
)

/** 每次执行都有独立的进度，重试时保留原安装参数并重新开始计数。 */
internal class PluginInstallAttempt(
    val initialProgress: PluginInstallProgress,
    val install: PluginInstallOperation,
) {
    // 下载由 I/O 协程报告，只有结果在主线程更新 Compose 状态。
    val progress = MutableStateFlow(initialProgress)
    var result by mutableStateOf<Result<InstalledPlugin>?>(null)
        private set

    val isRunning: Boolean get() = result == null

    suspend fun run() {
        result = runCatchingCancellable { install { progress.value = it } }
    }
}

/** 安装表单、进度与结果复用同一个窗口，切换阶段时无需重新弹出对话框。 */
@Composable
internal fun PluginInstallAlertDialog(
    attempt: PluginInstallAttempt?,
    isTv: Boolean,
    updating: Boolean,
    onOpenPlugin: ((String) -> Unit)?,
    onRetry: () -> Unit,
    onEdit: (() -> Unit)?,
    onDismiss: () -> Unit,
    formTitle: String = "安装插件",
    formContent: @Composable () -> Unit = {},
    formConfirmButton: @Composable () -> Unit = {},
    formDismissButton: @Composable () -> Unit = {},
) {
    val result = attempt?.result
    val installed = result?.getOrNull()
    val failure = result?.exceptionOrNull()
    val canOpen = installed?.enabled == true && onOpenPlugin != null
    val action = if (updating) "更新" else "安装"
    val requester = remember(attempt) { FocusRequester() }
    var focusPrimary by remember(attempt, isTv) { mutableStateOf(isTv) }

    AlertDialog(
        onDismissRequest = { if (failure != null && onEdit != null) onEdit() else onDismiss() },
        properties = DialogProperties(
            dismissOnBackPress = attempt == null || result != null,
            dismissOnClickOutside = attempt == null,
        ),
        title = {
            Text(
                when {
                    attempt == null -> formTitle
                    installed != null -> "${action}成功"
                    failure != null -> "${action}失败"
                    else -> "正在${action}插件"
                },
            )
        },
        text = {
            if (attempt == null) {
                formContent()
            } else {
                Column(
                    modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    when {
                        installed != null -> {
                            Text(installed.manifest.name, style = MaterialTheme.typography.titleMedium)
                            Text("版本 ${installed.version}", color = MaterialTheme.colorScheme.onSurfaceVariant)
                            if (!installed.enabled) Text("插件当前已禁用，可在插件源中启用。")
                        }

                        failure != null -> Text(
                            text = failure.message?.takeIf { it.isNotBlank() } ?: "${action}过程中发生错误，请重试。",
                            color = MaterialTheme.colorScheme.error,
                        )

                        else -> {
                            val progress by attempt.progress.collectAsState()
                            PluginInstallProgressIndicator(progress)
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (attempt == null) {
                formConfirmButton()
            } else if (result != null) {
                val focus = if (focusPrimary) {
                    Modifier.requestFocusOnPlacement(requester) { focusPrimary = false }
                } else Modifier
                Button(
                    onClick = {
                        when {
                            failure != null -> onRetry()
                            installed?.enabled == true && onOpenPlugin != null -> onOpenPlugin(installed.manifest.id)
                            else -> onDismiss()
                        }
                    },
                    modifier = focus.rememberTvFocus(isTv),
                ) {
                    Text(
                        when {
                            failure != null -> "重试"
                            canOpen -> "进入插件"
                            else -> "完成"
                        },
                    )
                }
            }
        },
        dismissButton = {
            when {
                attempt == null -> formDismissButton()
                failure != null -> TextButton(
                    onClick = onEdit ?: onDismiss,
                    modifier = Modifier.rememberTvFocus(isTv),
                ) { Text(if (onEdit != null) "返回修改" else "关闭") }

                canOpen -> TextButton(onClick = onDismiss, modifier = Modifier.rememberTvFocus(isTv)) { Text("完成") }
            }
        },
    )
}

@Composable
private fun PluginInstallProgressIndicator(progress: PluginInstallProgress) {
    val percent = (progress as? PluginInstallProgress.Downloading)?.percent
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = when (progress) {
                PluginInstallProgress.ReadingZip -> "正在读取 ZIP 文件…"
                PluginInstallProgress.ResolvingPackage -> "正在查询安装包…"
                is PluginInstallProgress.Downloading -> "正在下载安装包…"
                PluginInstallProgress.PreparingPackage -> "正在解包并校验…"
                PluginInstallProgress.ActivatingPlugin -> "正在校验入口并激活版本…"
            },
            modifier = Modifier.weight(1f),
        )
        if (percent != null) Text("$percent%")
    }
    if (percent != null) {
        LinearProgressIndicator(progress = { percent / 100f }, modifier = Modifier.fillMaxWidth())
    } else {
        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
    }
}
