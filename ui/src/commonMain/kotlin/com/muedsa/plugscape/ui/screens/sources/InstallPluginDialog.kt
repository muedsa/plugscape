package com.muedsa.plugscape.ui.screens.sources

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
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
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.muedsa.plugscape.core.PluginReleaseCatalog
import com.muedsa.plugscape.core.ReleaseAssetRef
import com.muedsa.plugscape.core.ReleaseRef
import com.muedsa.plugscape.core.ReleaseRepositoryRef
import com.muedsa.plugscape.ui.components.PlugscapeTextField
import com.muedsa.plugscape.ui.components.rememberTvFocus
import com.muedsa.plugscape.ui.theme.PlugscapeTheme

/** 收集插件安装参数。入口取决于宿主提供的能力，实际的来源解析、下载和包校验由安装服务完成。 */
@Composable
internal fun InstallPluginDialog(
    canPickFile: Boolean,
    npmRegistry: String,
    isTv: Boolean,
    onPickFile: () -> Unit,
    onInstallUrl: ((String) -> Unit)?,
    releaseCatalog: PluginReleaseCatalog?,
    onInstallRelease: ((ReleaseAssetRef) -> Unit)?,
    onInstallNpm: ((String, String?) -> Unit)?,
    initialRepository: ReleaseRepositoryRef? = null,
    lockedRelease: ReleaseRef? = null,
    onDismiss: () -> Unit,
) {
    var url by remember { mutableStateOf("") }
    var releaseAsset by remember { mutableStateOf<ReleaseAssetRef?>(null) }
    var packageName by remember { mutableStateOf("") }
    var version by remember { mutableStateOf("") }

    val modes = buildList {
        if (canPickFile || onInstallUrl != null) add(InstallMode.URL)
        if (releaseCatalog != null && onInstallRelease != null) add(InstallMode.RELEASE)
        if (onInstallNpm != null) add(InstallMode.NPM)
    }
    var selectedMode by remember { mutableStateOf<InstallMode?>(null) }
    val current = selectedMode?.takeIf { it in modes } ?: modes.firstOrNull() ?: return

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                when {
                    lockedRelease != null -> "为更新选择附件"
                    initialRepository != null -> "绑定发布来源"
                    else -> "安装插件"
                },
            )
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (modes.size > 1) {
                    PrimaryTabRow(selectedTabIndex = modes.indexOf(current)) {
                        modes.forEach { option ->
                            Tab(
                                selected = current == option,
                                onClick = {
                                    if (current != option) {
                                        selectedMode = option
                                        releaseAsset = null
                                    }
                                },
                                text = { Text(option.label) },
                            )
                        }
                    }
                }

                when (current) {
                    InstallMode.RELEASE -> if (releaseCatalog != null) {
                        ReleaseAttachmentPicker(
                            catalog = releaseCatalog,
                            initialRepository = initialRepository,
                            lockedRelease = lockedRelease,
                            selectedAsset = releaseAsset,
                            isTv = isTv,
                            onAssetChange = {
                                val active = selectedMode?.takeIf(modes::contains) ?: current
                                if (active == InstallMode.RELEASE) releaseAsset = it
                            },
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
                        Text(
                            text = "registry：$npmRegistry",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    InstallMode.URL -> {
                        if (canPickFile) {
                            OutlinedButton(
                                onClick = onPickFile,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text("选择 zip 文件")
                            }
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
        confirmButton = {
            val enabled = when (current) {
                InstallMode.RELEASE -> releaseAsset != null
                InstallMode.NPM -> packageName.isNotBlank()
                InstallMode.URL -> onInstallUrl != null && url.isNotBlank()
            }
            TextButton(
                enabled = enabled,
                onClick = {
                    when (current) {
                        InstallMode.RELEASE -> releaseAsset?.let { onInstallRelease?.invoke(it) }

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
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("取消")
            }
        },
    )
}

/** 外部应用可以提供 ZIP。确认之后才交给安装器，避免外部 Intent 直接触发插件代码执行。 */
@Composable
fun OpenedPluginZipDialog(
    isTv: Boolean,
    onDismiss: () -> Unit,
    onInstall: () -> Unit,
) {
    PlugscapeTheme(isTv = isTv) {
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text("安装 ZIP 插件") },
            text = { PluginSourceNotice() },
            confirmButton = {
                TextButton(onClick = onInstall, modifier = Modifier.rememberTvFocus(isTv)) {
                    Text("安装")
                }
            },
            dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
        )
    }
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
    URL("URL"),
    RELEASE("发布附件"),
    NPM("NPM"),
}
