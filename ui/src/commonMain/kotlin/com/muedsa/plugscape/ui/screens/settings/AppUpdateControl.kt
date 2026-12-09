package com.muedsa.plugscape.ui.screens.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.muedsa.plugscape.core.AppUpdateGateway
import com.muedsa.plugscape.core.AppUpdatePhase
import com.muedsa.plugscape.core.logFailure
import com.muedsa.plugscape.ui.components.InstallProgressIndicator
import com.muedsa.plugscape.ui.components.rememberTvFocus
import com.muedsa.plugscape.ui.components.requestFocusOnPlacement
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** 启动检查只更新设置页状态。用户打开弹窗后才选择下载或交接安装。 */
@Composable
internal fun AppUpdateControl(updater: AppUpdateGateway, isTv: Boolean) {
    val state by updater.state.collectAsState()
    val scope = rememberCoroutineScope()
    val uriHandler = LocalUriHandler.current
    var dialogOpen by remember(updater) { mutableStateOf(false) }
    var downloadJob by remember(updater) { mutableStateOf<Job?>(null) }
    var browserError by remember(updater) { mutableStateOf(false) }
    val release = state.release
    val newerVersion = state.newerVersion

    Text("当前版本 ${updater.currentVersion}", style = MaterialTheme.typography.bodyMedium)
    OutlinedButton(
        onClick = {
            browserError = false
            dialogOpen = true
            if (release == null && !state.busy) scope.launch { updater.check() }
        },
        modifier = Modifier.rememberTvFocus(isTv),
    ) {
        Text(when {
            newerVersion != null -> "发现新版 $newerVersion"
            release != null -> "查看更新 ${release.version}"
            else -> "检查应用更新"
        })
    }

    if (!dialogOpen) return
    val phase = state.phase
    val downloading = phase == AppUpdatePhase.DOWNLOADING || phase == AppUpdatePhase.VERIFYING
    val opening = phase == AppUpdatePhase.OPENING_INSTALLER
    val canDismiss = !downloading && !opening
    val canDownload = phase == AppUpdatePhase.AVAILABLE && release?.packageSize != null
    val canInstall = phase == AppUpdatePhase.READY || phase == AppUpdatePhase.PERMISSION_REQUIRED ||
        phase == AppUpdatePhase.INSTALLER_OPENED
    val pageUrl = release?.pageUrl ?: updater.releasesUrl
    val focusRequester = remember { FocusRequester() }
    var focusAction by remember(isTv, phase) { mutableStateOf(isTv) }
    val primaryFocus = if (focusAction) {
        Modifier.requestFocusOnPlacement(focusRequester) { focusAction = false }
    } else Modifier

    AlertDialog(
        onDismissRequest = { if (canDismiss) dialogOpen = false },
        properties = DialogProperties(dismissOnBackPress = canDismiss, dismissOnClickOutside = false),
        title = { Text(release?.let { "应用更新 ${it.version}" } ?: "应用更新") },
        text = {
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                when (phase) {
                    AppUpdatePhase.CHECKING -> InstallProgressIndicator("正在检查应用更新…")
                    AppUpdatePhase.DOWNLOADING -> InstallProgressIndicator("正在下载安装包…", state.percent)
                    AppUpdatePhase.VERIFYING -> InstallProgressIndicator("正在校验安装包…")
                    AppUpdatePhase.OPENING_INSTALLER -> InstallProgressIndicator("正在打开系统安装器…")
                    AppUpdatePhase.CURRENT -> if (state.error == null) Text("未发现比当前版本更新的正式版。")
                    AppUpdatePhase.AVAILABLE -> {
                        val bytes = release?.packageSize
                        if (bytes == null) {
                            Text("此平台暂无可验证的安装包，可查看官方发布页。")
                        } else {
                            val mib = (bytes + 1024 * 1024 - 1) / (1024 * 1024)
                            Text("安装包约 $mib MiB")
                        }
                    }
                    AppUpdatePhase.READY -> Text("安装包已校验。请在系统安装器中确认，完成后重新打开 Plugscape。")
                    AppUpdatePhase.PERMISSION_REQUIRED -> Text("请在系统设置中允许 Plugscape 安装应用，返回后继续安装。")
                    AppUpdatePhase.INSTALLER_OPENED -> Text("已打开系统安装器，升级结果以重新启动后的版本为准。")
                    AppUpdatePhase.IDLE -> Unit
                }
                state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if (!state.busy) {
                    if (newerVersion != null) {
                        TextButton(onClick = {
                            browserError = false
                            scope.launch { updater.selectNewer(newerVersion) }
                        }, modifier = Modifier.rememberTvFocus(isTv)) { Text("切换到新版 $newerVersion") }
                    }
                    if (canDownload || canInstall) {
                        TextButton(
                            onClick = { scope.launch { updater.check() } },
                            modifier = Modifier.rememberTvFocus(isTv),
                        ) { Text("重新检查") }
                    }
                    release?.notes?.takeIf(String::isNotBlank)?.let { notes ->
                        Text(notes, style = MaterialTheme.typography.bodyMedium)
                    }
                    TextButton(onClick = {
                        browserError = false
                        try {
                            uriHandler.openUri(pageUrl)
                        } catch (failure: Exception) {
                            logFailure("AppUpdate", failure) { "无法打开官方应用发布页" }
                            browserError = true
                        }
                    }, modifier = Modifier.rememberTvFocus(isTv)) { Text("查看发布页") }
                    if (browserError) Text("无法打开浏览器。发布页 $pageUrl", color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            if (!state.busy) {
                Button(
                    onClick = {
                        when {
                            canDownload -> if (downloadJob?.isActive != true) downloadJob = scope.launch { updater.download() }
                            canInstall -> scope.launch { updater.install() }
                            else -> scope.launch { updater.check() }
                        }
                    },
                    modifier = primaryFocus.rememberTvFocus(isTv),
                ) {
                    Text(when {
                        canDownload -> "下载更新"
                        phase == AppUpdatePhase.PERMISSION_REQUIRED -> "继续安装"
                        phase == AppUpdatePhase.INSTALLER_OPENED -> "重新打开安装器"
                        canInstall -> "安装更新"
                        else -> "重新检查"
                    })
                }
            }
        },
        dismissButton = {
            if (!opening) {
                TextButton(
                    onClick = { if (downloading) downloadJob?.cancel() else dialogOpen = false },
                    modifier = (if (state.busy) primaryFocus else Modifier).rememberTvFocus(isTv),
                ) { Text(if (downloading) "取消下载" else "关闭") }
            }
        },
    )
}
