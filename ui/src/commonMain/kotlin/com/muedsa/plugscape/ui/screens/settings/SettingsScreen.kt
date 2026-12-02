package com.muedsa.plugscape.ui.screens.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.muedsa.plugscape.core.AppSettings
import com.muedsa.plugscape.core.DanmakuSettings
import com.muedsa.plugscape.core.PluginExecutionSettings
import com.muedsa.plugscape.ui.components.rememberTvFocus
import kotlin.math.roundToInt

/** 编辑宿主提供的设置快照。表单修改保留在当前组合中，点击保存时才提交给宿主持久化。 */
@Composable
internal fun ColumnScope.SettingsScreen(
    settings: AppSettings,
    isTv: Boolean,
    onSaveSettings: (AppSettings) -> Unit,
) {
    var danmaku by remember(settings) { mutableStateOf(settings.danmaku) }
    var pluginExecution by remember(settings) { mutableStateOf(settings.pluginExecution) }
    var autoCheck by remember(settings) { mutableStateOf(settings.autoCheckUpdates) }
    var allowBeta by remember(settings) { mutableStateOf(settings.allowBetaUpdates) }
    var httpDebugLogging by remember(settings) { mutableStateOf(settings.httpDebugLogging) }
    var githubEnabled by remember(settings) { mutableStateOf(settings.githubAcceleratorEnabled) }
    var githubPrefix by remember(settings) { mutableStateOf(settings.githubAcceleratorPrefix) }
    var npmEnabled by remember(settings) { mutableStateOf(settings.npmMirrorEnabled) }
    var npmRegistry by remember(settings) { mutableStateOf(settings.npmRegistry) }

    Column(
        modifier = Modifier
            .weight(1f)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("弹幕", style = MaterialTheme.typography.titleMedium)
        IntegerSetting("弹幕缩放", danmaku.scalePercent, DanmakuSettings.ScaleRange, "%", isTv) {
            danmaku = danmaku.copy(scalePercent = it)
        }
        IntegerSetting("弹幕屏占比", danmaku.screenPercent, DanmakuSettings.PercentRange, "%", isTv) {
            danmaku = danmaku.copy(screenPercent = it)
        }
        IntegerSetting("弹幕透明度", danmaku.opacityPercent, DanmakuSettings.PercentRange, "%", isTv) {
            danmaku = danmaku.copy(opacityPercent = it)
        }

        Spacer(Modifier.height(4.dp))
        Text("插件执行", style = MaterialTheme.typography.titleMedium)
        IntegerSetting(
            label = "单次执行时限",
            value = pluginExecution.timeoutSeconds,
            range = PluginExecutionSettings.TimeoutRange,
            unitSuffix = " 秒",
            isTv = isTv,
            steps = PluginExecutionSettings.TimeoutRange.last / PluginExecutionSettings.TimeoutStepSeconds - 1,
            zeroLabel = "无限制",
        ) {
            pluginExecution = pluginExecution.copy(timeoutSeconds = it)
        }
        IntegerSetting(
            label = "脚本步数上限",
            value = pluginExecution.maxStepsMillions,
            range = PluginExecutionSettings.StepLimitRange,
            unitSuffix = " 百万步",
            isTv = isTv,
            steps = PluginExecutionSettings.StepLimitRange.count() - 2,
            zeroLabel = "无限制",
        ) {
            pluginExecution = pluginExecution.copy(maxStepsMillions = it)
        }

        Spacer(Modifier.height(4.dp))
        Text("更新", style = MaterialTheme.typography.titleMedium)
        SettingSwitch("启动后自动检查更新", autoCheck, isTv) { autoCheck = it }
        SettingSwitch("接收 NPM 测试版（beta）", allowBeta, isTv) { allowBeta = it }

        Spacer(Modifier.height(4.dp))
        Text("网络", style = MaterialTheme.typography.titleMedium)
        SettingSwitch("HTTP 调试日志", httpDebugLogging, isTv) { httpDebugLogging = it }
        SettingSwitch("GitHub 查询与下载加速", githubEnabled, isTv) { githubEnabled = it }
        OutlinedTextField(
            value = githubPrefix,
            onValueChange = { githubPrefix = it },
            label = { Text("代理前缀") },
            singleLine = true,
            enabled = githubEnabled,
            modifier = Modifier.fillMaxWidth().rememberTvFocus(isTv),
        )
        SettingSwitch("NPM 镜像", npmEnabled, isTv) { npmEnabled = it }
        OutlinedTextField(
            value = npmRegistry,
            onValueChange = { npmRegistry = it },
            label = { Text("NPM registry") },
            singleLine = true,
            enabled = npmEnabled,
            modifier = Modifier.fillMaxWidth().rememberTvFocus(isTv),
        )

        Spacer(Modifier.height(4.dp))
        Button(
            modifier = Modifier.rememberTvFocus(isTv),
            onClick = {
                onSaveSettings(
                    settings.copy(
                        danmaku = danmaku,
                        pluginExecution = pluginExecution,
                        autoCheckUpdates = autoCheck,
                        allowBetaUpdates = allowBeta,
                        httpDebugLogging = httpDebugLogging,
                        githubAcceleratorEnabled = githubEnabled,
                        githubAcceleratorPrefix = githubPrefix.trim(),
                        npmMirrorEnabled = npmEnabled,
                        npmRegistry = npmRegistry.trim(),
                    ),
                )
            },
        ) {
            Text("保存设置")
        }
    }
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
    val formattedValue = zeroLabel?.takeIf { value == 0 } ?: "$value$unitSuffix"
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, modifier = Modifier.weight(1f))
            Text(formattedValue, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Slider(
            value = value.toFloat(),
            onValueChange = { onValueChange(it.roundToInt()) },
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
