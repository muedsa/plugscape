package com.muedsa.plugscape.ui.screens.media

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.muedsa.plugscape.player.PlaybackMediaInfo
import com.muedsa.plugscape.player.PlayerState
import com.muedsa.plugscape.player.VideoDynamicRange
import com.muedsa.plugscape.player.VideoTrackInfo
import com.muedsa.plugscape.ui.components.isDesktopPlatform
import com.muedsa.plugscape.ui.components.rememberTvFocus
import com.muedsa.plugscape.ui.components.requestFocusOnPlacement
import kotlin.math.roundToLong

/** 控制层内的只读信息面板。保留关闭按钮，短窗口可以独立滚动参数区。 */
@Composable
internal fun PlaybackInfoPanel(
    info: PlaybackMediaInfo,
    loading: Boolean,
    isTv: Boolean,
    modifier: Modifier = Modifier,
    onClose: () -> Unit,
) {
    val video = info.video
    val audio = info.audio
    val videoFields = remember(video) {
        listOfNotNull(
            video.resolutionLabel()?.let { "分辨率" to it },
            video.frameRate.frameRateLabel()?.let { "标称帧率" to it },
            video.codec?.let { "编码格式" to it },
            video.dynamicRange?.let { "动态范围" to it.label() },
        )
    }
    val audioFields = remember(audio) {
        listOfNotNull(
            audio.codec?.let { "编码格式" to it },
            audio.channelCount?.let { "声道数" to it.toString() },
            audio.sampleRateHz?.let { "采样率" to (formatThousandths(it.toLong()) + " kHz") },
            audio.languageTag?.let { "语言" to it },
        )
    }
    val closeRequester = remember { FocusRequester() }
    var focusClose by remember(isTv) { mutableStateOf(isTv || isDesktopPlatform) }
    Surface(
        modifier = modifier.semantics { paneTitle = "视频信息" },
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = MaterialTheme.shapes.large,
    ) {
        Column(Modifier.padding(horizontal = 20.dp, vertical = 12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("视频信息", style = MaterialTheme.typography.titleMedium)
                val focus = if (focusClose) {
                    Modifier.requestFocusOnPlacement(closeRequester) { focusClose = false }
                } else Modifier
                TextButton(onClick = onClose, modifier = Modifier.rememberTvFocus(isTv).then(focus)) {
                    Text("关闭")
                }
            }
            Column(
                modifier = Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (videoFields.isEmpty() && audioFields.isEmpty()) {
                    Text(
                        text = if (loading) "正在读取媒体信息" else "暂无可用的媒体信息",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (videoFields.isNotEmpty()) PlaybackInfoSection("视频", videoFields)
                if (audioFields.isNotEmpty()) PlaybackInfoSection("音频", audioFields)
            }
        }
    }
}

@Composable
private fun PlaybackInfoSection(title: String, fields: List<Pair<String, String>>) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(title, style = MaterialTheme.typography.labelLarge)
        fields.forEach { (name, value) ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = name,
                    modifier = Modifier.weight(1f),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(value, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** 顶栏只显示当前视频轨道中已确认的参数。 */
internal fun VideoTrackInfo.summaryLabel(): String =
    listOfNotNull(resolutionLabel(), frameRate.frameRateLabel(), codec).joinToString(" · ")

/** 记录打开详情前有自动播放意图的点播，缓冲结束后也应保持暂停直到面板关闭。 */
internal fun PlayerState.shouldResumeAfterVideoInfo(): Boolean =
    playWhenReady && !live && !ended && error == null

private fun VideoTrackInfo.resolutionLabel(): String? =
    if (width != null && height != null) "$width×$height" else null

private fun Double?.frameRateLabel(): String? {
    val rate = this?.takeIf { it > 0 && it.isFinite() } ?: return null
    return formatThousandths((rate * 1_000).roundToLong()) + " fps"
}

/** 保留小数帧率的精度，并省略末尾无意义的零。 */
private fun formatThousandths(amount: Long): String {
    val whole = amount / 1_000
    val decimal = (amount % 1_000).toString().padStart(3, '0').trimEnd('0')
    return if (decimal.isEmpty()) whole.toString() else "$whole.$decimal"
}

private fun VideoDynamicRange.label(): String = when (this) {
    VideoDynamicRange.SDR -> "SDR"
    VideoDynamicRange.HDR_PQ -> "HDR（PQ）"
    VideoDynamicRange.HLG -> "HLG"
    VideoDynamicRange.DOLBY_VISION -> "Dolby Vision"
}
