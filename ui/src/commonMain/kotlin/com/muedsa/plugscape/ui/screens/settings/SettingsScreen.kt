package com.muedsa.plugscape.ui.screens.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.muedsa.plugscape.core.AppSettings
import com.muedsa.plugscape.core.AppUpdateGateway
import com.muedsa.plugscape.core.DanmakuSettings
import com.muedsa.plugscape.core.DesktopPlaybackSettings
import com.muedsa.plugscape.core.PluginExecutionSettings
import com.muedsa.plugscape.core.logFailure
import com.muedsa.plugscape.core.runCatchingCancellable
import com.muedsa.plugscape.player.DesktopPlaybackConfig
import com.muedsa.plugscape.player.LocalDesktopPlaybackConfig
import com.muedsa.plugscape.ui.components.PlugscapeTextField
import com.muedsa.plugscape.ui.components.rememberTvFocus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/** 由宿主绑定实际使用的数据目录，只有提供日志管理能力的平台才显示清理入口。 */
class AppDataDirectory(val path: String, val logs: AppLogHistory? = null, val open: suspend () -> Unit)

/** 保留上限和清理操作由同一宿主提供，界面不自行拼接路径或决定哪些文件可以删除。 */
class AppLogHistory(val days: Int, val maxMiB: Int, val clear: suspend () -> LogCleanupResult)

/** 运行中的实例不计入历史日志。仅统计本次实际删除的文件和无法处理的文件。 */
data class LogCleanupResult(val removed: Int = 0, val bytes: Long = 0, val failures: Int = 0)

/** 每次交互只修改对应字段，由宿主在最新快照上合并并持久化。 */
@Composable
internal fun ColumnScope.SettingsScreen(
    settings: AppSettings,
    isTv: Boolean,
    appUpdater: AppUpdateGateway?,
    dataDirectory: AppDataDirectory?,
    onUpdateSettings: (AppSettings.() -> AppSettings) -> Unit,
) {
    var saveError by remember { mutableStateOf<String?>(null) }

    fun update(transform: AppSettings.() -> AppSettings) {
        try {
            onUpdateSettings(transform)
            saveError = null
        } catch (failure: Exception) {
            logFailure("Settings", failure) { "自动保存应用设置失败" }
            saveError = "设置保存失败，请重试"
        }
    }

    Column(
        modifier = Modifier
            .weight(1f)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        appUpdater?.let { updater ->
            Text("应用更新", style = MaterialTheme.typography.titleMedium)
            AppUpdateControl(updater, isTv)
            SettingSwitch("启动后自动检查应用更新", settings.autoCheckAppUpdates, isTv) {
                update { copy(autoCheckAppUpdates = it) }
            }
            Spacer(Modifier.height(4.dp))
        }

        dataDirectory?.let {
            DataDirectoryControl(it)
            Spacer(Modifier.height(4.dp))
        }

        Text("播放", style = MaterialTheme.typography.titleMedium)
        SettingSwitch("自动跳过片段", settings.skipSegmentsEnabled, isTv) {
            update { copy(skipSegmentsEnabled = it) }
        }
        LocalDesktopPlaybackConfig.current?.let { config ->
            DesktopPlaybackControls(config, ::update)
        }

        Spacer(Modifier.height(4.dp))
        Text("弹幕", style = MaterialTheme.typography.titleMedium)
        IntegerSetting("弹幕缩放", settings.danmaku.scalePercent, DanmakuSettings.ScaleRange, "%", isTv) {
            update { copy(danmaku = danmaku.copy(scalePercent = it)) }
        }
        IntegerSetting("弹幕屏占比", settings.danmaku.screenPercent, DanmakuSettings.PercentRange, "%", isTv) {
            update { copy(danmaku = danmaku.copy(screenPercent = it)) }
        }
        IntegerSetting("弹幕透明度", settings.danmaku.opacityPercent, DanmakuSettings.PercentRange, "%", isTv) {
            update { copy(danmaku = danmaku.copy(opacityPercent = it)) }
        }
        Text(
            "上下留白按播放画面的高度计算，合计达到 100% 时隐藏弹幕。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        IntegerSetting("弹幕顶部留白", settings.danmaku.insetTopPercent, DanmakuSettings.PercentRange, "%", isTv) {
            update { copy(danmaku = danmaku.copy(insetTopPercent = it)) }
        }
        IntegerSetting("弹幕底部留白", settings.danmaku.insetBottomPercent, DanmakuSettings.PercentRange, "%", isTv) {
            update { copy(danmaku = danmaku.copy(insetBottomPercent = it)) }
        }

        Spacer(Modifier.height(4.dp))
        Text("插件执行", style = MaterialTheme.typography.titleMedium)
        IntegerSetting(
            label = "单次执行时限",
            value = settings.pluginExecution.timeoutSeconds,
            range = PluginExecutionSettings.TimeoutRange,
            unitSuffix = " 秒",
            isTv = isTv,
            steps = PluginExecutionSettings.TimeoutRange.last / PluginExecutionSettings.TimeoutStepSeconds - 1,
            zeroLabel = "无限制",
        ) {
            update { copy(pluginExecution = pluginExecution.copy(timeoutSeconds = it)) }
        }
        IntegerSetting(
            label = "脚本步数上限",
            value = settings.pluginExecution.maxStepsMillions,
            range = PluginExecutionSettings.StepLimitRange,
            unitSuffix = " 百万步",
            isTv = isTv,
            steps = PluginExecutionSettings.StepLimitRange.count() - 2,
            zeroLabel = "无限制",
        ) {
            update { copy(pluginExecution = pluginExecution.copy(maxStepsMillions = it)) }
        }

        Spacer(Modifier.height(4.dp))
        Text("插件更新", style = MaterialTheme.typography.titleMedium)
        SettingSwitch("启动后自动检查插件更新", settings.autoCheckUpdates, isTv) {
            update { copy(autoCheckUpdates = it) }
        }
        SettingSwitch("接收 NPM 测试版（beta）", settings.allowBetaUpdates, isTv) {
            update { copy(allowBetaUpdates = it) }
        }

        Spacer(Modifier.height(4.dp))
        Text("网络", style = MaterialTheme.typography.titleMedium)
        SettingSwitch("HTTP 调试日志", settings.httpDebugLogging, isTv) {
            update { copy(httpDebugLogging = it) }
        }
        SettingSwitch("GitHub 查询与下载加速", settings.githubAcceleratorEnabled, isTv) {
            update { copy(githubAcceleratorEnabled = it) }
        }
        PlugscapeTextField(
            value = settings.githubAcceleratorPrefix,
            onValueChange = { update { copy(githubAcceleratorPrefix = it.trim()) } },
            label = "代理前缀",
            singleLine = true,
            enabled = settings.githubAcceleratorEnabled,
            modifier = Modifier.fillMaxWidth(),
            fieldModifier = Modifier.rememberTvFocus(isTv),
        )
        SettingSwitch("NPM 镜像", settings.npmMirrorEnabled, isTv) {
            update { copy(npmMirrorEnabled = it) }
        }
        PlugscapeTextField(
            value = settings.npmRegistry,
            onValueChange = { update { copy(npmRegistry = it.trim()) } },
            label = "NPM registry",
            singleLine = true,
            enabled = settings.npmMirrorEnabled,
            modifier = Modifier.fillMaxWidth(),
            fieldModifier = Modifier.rememberTvFocus(isTv),
        )
    }
    saveError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
}

@Composable
private fun DataDirectoryControl(directory: AppDataDirectory) {
    val scope = rememberCoroutineScope()
    var opening by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("应用数据", style = MaterialTheme.typography.titleMedium)
            SelectionContainer {
                Text(
                    directory.path,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (failed) {
                Text("无法打开文件管理器，请复制上方路径手动打开。", color = MaterialTheme.colorScheme.error)
            }
        }
        OutlinedButton(
            enabled = !opening,
            onClick = {
                scope.launch {
                    if (opening) return@launch
                    opening = true
                    failed = false
                    try {
                        runCatchingCancellable { directory.open() }.onFailure { failure ->
                            logFailure("Settings", failure) { "打开应用数据目录失败" }
                            failed = true
                        }
                    } finally {
                        opening = false
                    }
                }
            },
        ) {
            Text("打开数据目录")
        }
    }
    directory.logs?.let { LogHistoryControl(it) }
}

@Composable
private fun LogHistoryControl(history: AppLogHistory) {
    val scope = rememberCoroutineScope()
    var confirming by remember(history) { mutableStateOf(false) }
    var clearing by remember(history) { mutableStateOf(false) }
    var message by remember(history) { mutableStateOf<String?>(null) }
    var failed by remember(history) { mutableStateOf(false) }

    fun clearHistory() {
        if (!confirming || clearing) return
        confirming = false
        clearing = true
        message = null
        scope.launch {
            try {
                runCatchingCancellable { history.clear() }
                    .onSuccess { result ->
                        failed = result.failures > 0
                        message = result.summary()
                    }
                    .onFailure { failure ->
                        logFailure("Settings", failure) { "手动清理历史日志失败" }
                        failed = true
                        message = "清理失败，请检查日志目录权限后重试。"
                    }
            } finally {
                clearing = false
            }
        }
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("历史日志", style = MaterialTheme.typography.titleSmall)
            Text(
                "每次启动时保留最近 ${history.days} 天的历史日志，最多 ${history.maxMiB} MiB。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            message?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                )
            }
        }
        OutlinedButton(enabled = !clearing, onClick = { confirming = true }) {
            Text(if (clearing) "正在清理…" else "清理历史日志")
        }
    }

    if (!confirming) return
    AlertDialog(
        onDismissRequest = { confirming = false },
        title = { Text("清理全部历史日志？") },
        text = { Text("将永久删除以往启动时生成的日志，包括最近 ${history.days} 天的记录。正在运行的应用日志会保留。") },
        dismissButton = { TextButton(onClick = { confirming = false }) { Text("取消") } },
        confirmButton = {
            TextButton(onClick = ::clearHistory) { Text("确认清理", color = MaterialTheme.colorScheme.error) }
        },
    )
}

private fun LogCleanupResult.summary(): String {
    if (removed == 0 && failures == 0) return "没有可清理的历史日志。"
    fun amount(unit: Int) = ((bytes * 10.0 / unit).roundToInt() / 10.0).toString().removeSuffix(".0")
    val size = when {
        bytes >= 1024 * 1024 -> "${amount(1024 * 1024)} MiB"
        bytes >= 1024 -> "${amount(1024)} KiB"
        else -> "$bytes B"
    }
    return buildString {
        if (removed > 0) append("已清理 $removed 个日志文件，释放 $size。")
        if (failures > 0) append("有 $failures 个文件被占用或无法访问，请稍后重试。")
    }
}

/** 文件名正在编辑时留在文本框内，整组校验成功才保存到桌面设置。 */
@Composable
private fun DesktopPlaybackControls(
    config: DesktopPlaybackConfig,
    update: (AppSettings.() -> AppSettings) -> Unit,
) {
    val playback = config.settings
    val save by rememberUpdatedState(update)
    var shaderText by remember(config.shaderDirectory) { mutableStateOf(playback.shaderFiles.joinToString(";")) }
    var shaderError by remember { mutableStateOf<String?>(null) }

    SettingSwitch("优先硬件解码", playback.hardwareDecoding, isTv = false) { enabled ->
        update { copy(desktopPlayback = desktopPlayback.copy(hardwareDecoding = enabled)) }
    }
    LaunchedEffect(shaderText, playback.hardwareDecoding, config.shaderDirectory) {
        shaderError = null
        if (!playback.hardwareDecoding) return@LaunchedEffect
        delay(250)
        val files = DesktopPlaybackSettings.parseShaderFiles(shaderText)
        runCatchingCancellable { withContext(Dispatchers.IO) { config.resolveShaderFiles(files) } }
            .onSuccess {
                if (files != playback.shaderFiles) {
                    save {
                        // 校验返回前用户可能已经关闭硬解，此时保留最后一次有效设置。
                        if (desktopPlayback.hardwareDecoding) copy(desktopPlayback = desktopPlayback.copy(shaderFiles = files))
                        else this
                    }
                }
            }
            .onFailure { shaderError = it.message ?: "无法读取着色器文件" }
    }
    PlugscapeTextField(
        value = if (playback.hardwareDecoding) shaderText else playback.shaderFiles.joinToString(";"),
        onValueChange = { shaderText = it },
        label = "GLSL 着色器",
        placeholder = "1.glsl;2.glsl",
        singleLine = true,
        enabled = playback.hardwareDecoding,
        isError = shaderError != null,
        supportingText = {
            Text(shaderError ?: "${config.shaderDirectory} 下的文件名，用分号分隔。下次播放时生效。")
        },
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun IntegerSetting(
    label: String,
    value: Int,
    range: IntRange,
    unitSuffix: String,
    isTv: Boolean,
    steps: Int = 0,
    zeroLabel: String? = null,
    onValueChange: (Int) -> Unit,
) {
    // 拖动和长按方向键时先更新预览，在手势结束或按键释放时写入一次。
    var preview by remember(value) { mutableIntStateOf(value) }
    val formattedValue = zeroLabel?.takeIf { preview == 0 } ?: "$preview$unitSuffix"
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, modifier = Modifier.weight(1f))
            Text(formattedValue, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Slider(
            value = preview.toFloat(),
            onValueChange = { preview = it.roundToInt() },
            onValueChangeFinished = {
                if (preview != value) onValueChange(preview)
            },
            valueRange = range.first.toFloat()..range.last.toFloat(),
            steps = steps,
            modifier = Modifier
                .fillMaxWidth()
                .rememberTvFocus(isTv)
                .semantics {
                    contentDescription = label
                    stateDescription = formattedValue
                },
        )
    }
}

@Composable
private fun SettingSwitch(label: String, checked: Boolean, isTv: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, modifier = Modifier.weight(1f))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.rememberTvFocus(isTv),
        )
    }
}
