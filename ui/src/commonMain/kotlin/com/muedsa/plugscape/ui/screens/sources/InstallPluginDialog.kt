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
import androidx.compose.material3.OutlinedTextField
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

/** 收集插件安装参数。入口取决于宿主提供的能力，实际的来源解析、下载和包校验由安装服务完成。 */
@Composable
internal fun InstallPluginDialog(
    canPickFile: Boolean,
    npmRegistry: String,
    onPickFile: () -> Unit,
    onInstallUrl: (String) -> Unit,
    onInstallGit: ((String, String, String?) -> Unit)?,
    onInstallNpm: ((String, String?) -> Unit)?,
    onDismiss: () -> Unit,
) {
    var url by remember { mutableStateOf("") }
    var repoUrl by remember { mutableStateOf("") }
    var ref by remember { mutableStateOf("main") }
    var subdir by remember { mutableStateOf("") }
    var packageName by remember { mutableStateOf("") }
    var version by remember { mutableStateOf("") }

    val modes = buildList {
        add("URL")
        if (onInstallGit != null) add("Git")
        if (onInstallNpm != null) add("NPM")
    }
    var mode by remember { mutableStateOf(0) }
    val current = modes.getOrElse(mode) { "URL" }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("安装插件") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                PrimaryTabRow(selectedTabIndex = mode) {
                    modes.forEachIndexed { index, label ->
                        Tab(
                            selected = mode == index,
                            onClick = { mode = index },
                            text = { Text(label) },
                        )
                    }
                }

                when (current) {
                    "Git" -> {
                        OutlinedTextField(
                            value = repoUrl,
                            onValueChange = { repoUrl = it },
                            label = { Text("Git 仓库 URL") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = ref,
                            onValueChange = { ref = it },
                            label = { Text("ref（tag / commit / 分支）") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = subdir,
                            onValueChange = { subdir = it },
                            label = { Text("子目录（可选）") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }

                    "NPM" -> {
                        OutlinedTextField(
                            value = packageName,
                            onValueChange = { packageName = it },
                            label = { Text("NPM 包名") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = version,
                            onValueChange = { version = it },
                            label = { Text("版本（可选，默认 latest）") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Text(
                            text = "registry：$npmRegistry",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    else -> {
                        if (canPickFile) {
                            OutlinedButton(
                                onClick = onPickFile,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text("选择 zip 文件")
                            }
                            Text(
                                text = "或从 URL 安装：",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        OutlinedTextField(
                            value = url,
                            onValueChange = { url = it },
                            label = { Text("插件 zip 的 URL") },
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
        },
        confirmButton = {
            val enabled = when (current) {
                "Git" -> repoUrl.isNotBlank() && ref.isNotBlank()
                "NPM" -> packageName.isNotBlank()
                else -> url.isNotBlank()
            }
            TextButton(
                enabled = enabled,
                onClick = {
                    when (current) {
                        "Git" -> onInstallGit?.invoke(
                            repoUrl.trim(),
                            ref.trim(),
                            subdir.trim().takeIf { it.isNotEmpty() },
                        )

                        "NPM" -> onInstallNpm?.invoke(
                            packageName.trim(),
                            version.trim().takeIf { it.isNotEmpty() },
                        )

                        else -> onInstallUrl(url.trim())
                    }
                },
            ) {
                Text(if (current == "URL") "从 URL 安装" else "安装")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("取消")
            }
        },
    )
}
