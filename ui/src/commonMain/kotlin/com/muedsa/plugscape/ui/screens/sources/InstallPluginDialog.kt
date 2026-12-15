package com.muedsa.plugscape.ui.screens.sources

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.muedsa.plugscape.core.PluginReleaseCatalog
import com.muedsa.plugscape.core.ReleaseAssetRef
import com.muedsa.plugscape.core.ReleaseRef
import com.muedsa.plugscape.core.ReleaseRepositoryRef
import com.muedsa.plugscape.core.logFailure
import com.muedsa.plugscape.ui.components.PlugscapeTextField
import com.muedsa.plugscape.ui.components.rememberTvFocus
import com.muedsa.plugscape.ui.components.tvVerticalEntry

/** 保留当前安装表单，失败返回编辑时继续使用原来填入的参数与选中的附件。 */
@Composable
internal fun InstallPluginDialog(
    canPickFile: Boolean,
    repairId: String?,
    npmRegistry: String?,
    isTv: Boolean,
    onPickFile: () -> Unit,
    onInstallUrl: ((String) -> Unit)?,
    releaseCatalog: PluginReleaseCatalog?,
    onInstallRelease: ((ReleaseAssetRef) -> Unit)?,
    onInstallNpm: ((String, String?) -> Unit)?,
    initialRepository: ReleaseRepositoryRef? = null,
    lockedRelease: ReleaseRef? = null,
    attempt: PluginInstallAttempt?,
    onRetry: () -> Unit,
    onEdit: () -> Unit,
    onOpenPlugin: ((String) -> Unit)?,
    onDismiss: () -> Unit,
) {
    var url by remember { mutableStateOf("") }
    var packageName by remember { mutableStateOf("") }
    var version by remember { mutableStateOf("") }
    var filePickerError by remember { mutableStateOf<String?>(null) }
    val releasePicker = remember(releaseCatalog, initialRepository, lockedRelease) {
        releaseCatalog?.providers?.firstOrNull()?.id?.let { providerId ->
            ReleaseAttachmentPickerState(providerId, initialRepository, lockedRelease)
        }
    }

    // 按标签展示顺序加入可用的安装方式，首次打开时默认选中第一项。
    val modes = buildList {
        if (releasePicker != null && onInstallRelease != null) add(InstallMode.RELEASE)
        if (onInstallNpm != null) add(InstallMode.NPM)
        if (canPickFile || onInstallUrl != null) add(InstallMode.URL)
    }
    var selectedMode by remember { mutableStateOf<InstallMode?>(null) }
    val current = selectedMode?.takeIf { it in modes } ?: modes.firstOrNull() ?: return

    PluginInstallAlertDialog(
        attempt = attempt,
        isTv = isTv,
        updating = lockedRelease != null,
        onOpenPlugin = onOpenPlugin,
        onRetry = onRetry,
        onEdit = onEdit,
        onDismiss = onDismiss,
        formTitle = when {
            repairId != null -> "重新安装插件"
            lockedRelease != null -> "为更新选择附件"
            initialRepository != null -> "绑定发布来源"
            else -> "安装插件"
        },
        formContent = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (repairId != null) {
                    Text("请选择 $repairId 的安装包。重新安装会保留插件数据、收藏和观看记录。")
                }
                if (modes.size > 1) {
                    val selectedTab = remember { FocusRequester() }
                    PrimaryTabRow(
                        selectedTabIndex = modes.indexOf(current),
                        modifier = Modifier.tvVerticalEntry(isTv, selectedTab),
                    ) {
                        modes.forEach { option ->
                            Tab(
                                selected = current == option,
                                modifier = if (isTv && current == option) Modifier.focusRequester(selectedTab) else Modifier,
                                onClick = { selectedMode = option },
                                text = { Text(option.label) },
                            )
                        }
                    }
                }

                when (current) {
                    InstallMode.RELEASE -> if (releaseCatalog != null && releasePicker != null) {
                        ReleaseAttachmentPicker(
                            catalog = releaseCatalog,
                            state = releasePicker,
                            isTv = isTv,
                        )
                    } else Unit

                    InstallMode.NPM -> {
                        PlugscapeTextField(
                            value = packageName,
                            onValueChange = { packageName = it },
                            label = "NPM 包名",
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        PlugscapeTextField(
                            value = version,
                            onValueChange = { version = it },
                            label = "版本（可选，默认 latest）",
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        npmRegistry?.let { registry ->
                            Text(
                                text = "registry：$registry",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }

                    InstallMode.URL -> {
                        if (canPickFile) {
                            OutlinedButton(
                                onClick = {
                                    filePickerError = null
                                    try {
                                        onPickFile()
                                    } catch (failure: IllegalStateException) {
                                        logFailure("PluginInstall", failure) { "打开插件文件选择器失败" }
                                        filePickerError = failure.message ?: "无法打开文件选择器，请重试。"
                                    }
                                },
                                modifier = Modifier.fillMaxWidth().rememberTvFocus(isTv),
                            ) {
                                Text("选择 zip 文件")
                            }
                            filePickerError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                        }
                        if (onInstallUrl != null) PlugscapeTextField(
                            value = url,
                            onValueChange = { url = it },
                            label = "插件 zip 的 URL",
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Uri,
                                imeAction = ImeAction.Done,
                            ),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }

                // 本地 ZIP 和各网络来源共用提示，切换安装方式时仍能看到。
                PluginSourceNotice()
            }
        },
        formConfirmButton = {
            val keyboard = LocalSoftwareKeyboardController.current
            val enabled = when (current) {
                InstallMode.RELEASE -> releasePicker?.selectedAsset != null
                InstallMode.NPM -> packageName.isNotBlank()
                InstallMode.URL -> onInstallUrl != null && url.isNotBlank()
            }
            TextButton(
                enabled = enabled,
                onClick = {
                    keyboard?.hide()
                    when (current) {
                        InstallMode.RELEASE -> releasePicker?.selectedAsset?.let { onInstallRelease?.invoke(it) }

                        InstallMode.NPM -> onInstallNpm?.invoke(
                            packageName.trim(),
                            version.trim().takeIf { it.isNotEmpty() },
                        )

                        InstallMode.URL -> onInstallUrl?.invoke(url.trim())
                    }
                },
                modifier = Modifier.rememberTvFocus(isTv),
            ) {
                Text(
                    when {
                        current == InstallMode.URL -> "从 URL 安装"
                        lockedRelease != null -> "更新"
                        initialRepository != null -> "安装并绑定"
                        else -> "安装"
                    },
                )
            }
        },
        formDismissButton = {
            TextButton(onClick = onDismiss) {
                Text("取消")
            }
        },
    )
}

/** 外部应用可以提供 ZIP。确认之后才交给安装器，避免外部 Intent 直接触发插件代码执行。 */
@Composable
internal fun OpenedPluginZipDialog(
    isTv: Boolean,
    attempt: PluginInstallAttempt?,
    onRetry: () -> Unit,
    onOpenPlugin: ((String) -> Unit)?,
    onDismiss: () -> Unit,
    onInstall: () -> Unit,
) {
    PluginInstallAlertDialog(
        attempt = attempt,
        isTv = isTv,
        updating = false,
        onOpenPlugin = onOpenPlugin,
        onRetry = onRetry,
        onEdit = null,
        onDismiss = onDismiss,
        formTitle = "安装 ZIP 插件",
        formContent = { PluginSourceNotice() },
        formConfirmButton = {
            TextButton(onClick = onInstall, modifier = Modifier.rememberTvFocus(isTv)) {
                Text("安装")
            }
        },
        formDismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

@Composable
private fun PluginSourceNotice() {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.tertiaryContainer,
        contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text("请确认插件来源可信", style = MaterialTheme.typography.titleSmall)
            Text(
                text = "不安全的插件可能泄露你提供的账号、验证码或其他登录凭据，也可能发起额外的网络请求，导致流量消耗或应用卡顿。",
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

private enum class InstallMode(val label: String) {
    RELEASE("发布附件"),
    NPM("NPM"),
    URL("URL"),
}
