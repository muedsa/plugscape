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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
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

/** 由宿主绑定当前使用的目录，界面只展示路径并请求打开，不自行推算平台路径。 */
class AppDataDirectory(val path: String, val open: suspend () -> Unit)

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
