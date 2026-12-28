package com.muedsa.plugscape.ui.screens.sources

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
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
import com.muedsa.plugscape.core.PluginReplacement
import com.muedsa.plugscape.core.runCatchingCancellable
import com.muedsa.plugscape.plugin.api.PluginPermission
import com.muedsa.plugscape.ui.components.InstallProgressIndicator
import com.muedsa.plugscape.ui.components.isDesktopPlatform
import com.muedsa.plugscape.ui.components.rememberTvFocus
import com.muedsa.plugscape.ui.components.requestFocusOnPlacement
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

typealias PluginInstallOperation = suspend (PluginInstallProgressListener) -> InstalledPlugin

/** 宿主选出的本地 ZIP。外部应用打开的 ZIP 需要在界面中确认，消费后仍可用同一操作重试。 */
class PluginZipImport(
    val install: suspend (expectedPluginId: String?, onProgress: PluginInstallProgressListener) -> InstalledPlugin,
    val onHandled: () -> Unit,
    val requiresConfirmation: Boolean = false,
)

/** 每次执行都有独立的进度，重试时保留原安装参数并重新开始计数。 */
internal class PluginInstallAttempt(
    val initialProgress: PluginInstallProgress,
    val install: PluginInstallOperation,
) : PluginInstallProgressListener {
    // 安装阶段可由 I/O 协程报告，结果在主线程更新 Compose 状态。
    private val currentProgress = MutableStateFlow(initialProgress)
    val progress = currentProgress.asStateFlow()
    // 每次重试都创建新的安装任务和一次性决定。旧弹窗的重复点击不能确认另一份安装包。
    private val decision = CompletableDeferred<Boolean>()
    private val pending = MutableStateFlow<PluginReplacement?>(null)
    val replacement = pending.asStateFlow()
    var job: Job? = null
    var result by mutableStateOf<Result<InstalledPlugin>?>(null)
        private set

    val isRunning: Boolean get() = result == null

    fun cancelZipRead() {
        val running = job ?: return
        if (!isRunning) return
        // 和切换到解包阶段竞争同一个状态，只在还未交给安装器时接受取消。
        if (currentProgress.compareAndSet(PluginInstallProgress.ReadingZip, PluginInstallProgress.CancellingZipRead)) {
            running.cancel()
        }
    }

    override fun invoke(progress: PluginInstallProgress) {
        currentProgress.update { stage ->
            if (stage == PluginInstallProgress.CancellingZipRead) throw CancellationException("已取消 ZIP 导入")
            progress
        }
    }

    override val confirmReplacement: suspend (PluginReplacement) -> Boolean = { warning ->
        pending.value = warning
        try {
            decision.await()
        } finally {
            pending.value = null
        }
    }

    fun decideReplacement(accept: Boolean) {
        if (pending.value != null) decision.complete(accept)
    }

    suspend fun run() {
        result = runCatchingCancellable { install(this) }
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
    val progress = attempt?.progress?.collectAsState()?.value
    val replacement = attempt?.replacement?.collectAsState()?.value
    val installed = result?.getOrNull()
    val failure = result?.exceptionOrNull()
    val canOpen = installed?.enabled == true && onOpenPlugin != null
    val canCancelZipRead = !isDesktopPlatform && result == null && progress == PluginInstallProgress.ReadingZip
    val action = if (updating) "更新" else "安装"
    val requester = remember(attempt) { FocusRequester() }
    var focusPrimary by remember(attempt, isTv, canCancelZipRead, replacement) { mutableStateOf(isTv) }
    val primaryFocus = if (focusPrimary) {
        Modifier.requestFocusOnPlacement(requester) { focusPrimary = false }
    } else Modifier

    AlertDialog(
        onDismissRequest = {
            when {
                replacement != null -> attempt.decideReplacement(false)
                failure != null && onEdit != null -> onEdit()
                else -> onDismiss()
            }
        },
        properties = DialogProperties(
            dismissOnBackPress = attempt == null || result != null || replacement != null,
            dismissOnClickOutside = attempt == null,
        ),
        title = {
            Text(
                when {
                    attempt == null -> formTitle
                    replacement != null -> if (replacement.samePackage) "更换插件更新来源？" else "替换已安装的插件？"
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
                        replacement != null -> ReplacementNotice(replacement)
                        installed != null -> {
                            Text(installed.manifest.name, style = MaterialTheme.typography.titleMedium)
                            Text("版本 ${installed.version}", color = MaterialTheme.colorScheme.onSurfaceVariant)
                            if (!installed.enabled) Text("插件当前已禁用，可在插件源中启用。")
                        }

                        failure != null -> Text(
                            text = failure.message?.takeIf { it.isNotBlank() } ?: "${action}过程中发生错误，请重试。",
                            color = MaterialTheme.colorScheme.error,
                        )

                        else -> progress?.let { PluginInstallProgressIndicator(it) }
                    }
                }
            }
        },
        confirmButton = {
            if (attempt == null) {
                formConfirmButton()
            } else if (replacement != null) {
                TextButton(
                    onClick = { attempt.decideReplacement(true) },
                    modifier = Modifier.rememberTvFocus(isTv),
                ) { Text(if (replacement.samePackage) "继续绑定" else "继续安装") }
            } else if (result != null) {
                Button(
                    onClick = {
                        when {
                            failure != null -> onRetry()
                            installed?.enabled == true && onOpenPlugin != null -> onOpenPlugin(installed.manifest.id)
                            else -> onDismiss()
                        }
                    },
                    modifier = primaryFocus.rememberTvFocus(isTv),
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
                // 遥控器连续按确认键时先落到取消，不能直接接受来源变更。
                replacement != null -> Button(
                    onClick = { attempt.decideReplacement(false) },
                    modifier = primaryFocus.rememberTvFocus(isTv),
                ) { Text("取消") }
                canCancelZipRead -> TextButton(
                    onClick = attempt::cancelZipRead,
                    modifier = primaryFocus.rememberTvFocus(isTv),
                ) { Text("取消") }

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
private fun ReplacementNotice(change: PluginReplacement) {
    val previous = change.currentPermissions
    val permissions = if (previous == null) change.incomingPermissions else change.incomingPermissions - previous
    Text(
        text = if (change.samePackage) {
            "安装包内容相同，但今后将从新的来源检查更新。请确认你信任该来源。"
        } else {
            "插件 ID 相同，但来源已更改或无法确认。请核对来源后再安装。"
        },
        color = MaterialTheme.colorScheme.error,
        style = MaterialTheme.typography.titleSmall,
    )
    val subject = if (change.samePackage) "今后从该来源安装的版本" else "替换后的插件"
    Text(
        "原有数据会保留。${subject}可能读取或外传已有的登录凭据、Cookie、设置和本地数据。",
        style = MaterialTheme.typography.bodyMedium,
    )
    Text("插件 ID  ${change.pluginId}", style = MaterialTheme.typography.bodySmall)
    val currentName = (change.currentName ?: change.pluginId).displayField()
    val incomingLabel = if (change.samePackage) "待绑定" else "待安装"
    Text("已安装  $currentName  ${change.currentVersion.displayField()}\n${change.currentSource}")
    Text("$incomingLabel  ${change.incomingName.displayField()}  ${change.incomingVersion.displayField()}\n${change.incomingSource}")
    val label = if (previous == null) "原清单不可读，新包权限" else "新增权限"
    Text(
        text = "$label  " + permissions.joinToString("、") { it.displayName() }.ifEmpty { "无" },
        style = MaterialTheme.typography.bodySmall,
        color = if (permissions.isEmpty()) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
    )
}

/** 名称、版本来自待核对的清单，不能让换行或双向控制符伪造下一行的来源和权限信息。 */
private fun String.displayField(): String = take(80).filterNot {
    it.isISOControl() || it in '\u2028'..'\u202e' || it in '\u2066'..'\u2069'
}

private fun PluginPermission.displayName(): String = when (this) {
    PluginPermission.NETWORK -> "网络访问"
    PluginPermission.STORAGE -> "本地存储"
    PluginPermission.SECRETS -> "登录凭据"
    PluginPermission.PAGES -> "自定义页面"
    PluginPermission.WEBVIEW -> "网页视图"
}

@Composable
private fun PluginInstallProgressIndicator(progress: PluginInstallProgress) {
    InstallProgressIndicator(
        label = when (progress) {
            PluginInstallProgress.ReadingZip -> "正在读取 ZIP 文件…"
            PluginInstallProgress.CancellingZipRead -> "正在取消 ZIP 导入…"
            PluginInstallProgress.ResolvingPackage -> "正在查询安装包…"
            is PluginInstallProgress.Downloading -> "正在下载安装包…"
            PluginInstallProgress.PreparingPackage -> "正在解包并校验…"
            PluginInstallProgress.ActivatingPlugin -> "正在校验入口并激活版本…"
        },
        percent = (progress as? PluginInstallProgress.Downloading)?.percent,
    )
}
