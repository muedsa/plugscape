package com.muedsa.plugscape.player

import com.muedsa.plugscape.plugin.api.PlaybackDescriptor
import kotlinx.coroutines.flow.StateFlow

/** 位置与时长统一使用毫秒。播放器未读到总时长时 [durationMs] 为空，[seekable] 独立反映流是否可跳转。 */
data class PlayerState(
    val positionMs: Long = 0,
    val durationMs: Long? = null,
    val playing: Boolean = false,
    val buffering: Boolean = false,
    val speed: Float = 1f,
    val live: Boolean = false,
    val error: String? = null,
    val started: Boolean = false,
    val ended: Boolean = false,
    val seekable: Boolean = false,
    /** 播放意图在缓冲期间依然有效，弹出信息窗暂停时可据此恢复。 */
    val playWhenReady: Boolean = false,
    /** 平台识别出可以自动恢复的终止错误时，指定重新载入的位置。 */
    val recovery: PlaybackRecovery? = null,
    /** 已有可播放的数据，即使以暂停状态预缓冲也会就绪。初始空闲状态和缓冲中均为 false。 */
    val ready: Boolean = false,
)

enum class PlaybackRecovery {
    RESUME_POSITION,
    LIVE_EDGE,
}

/** 共享播放页使用的控制接口。平台实现负责把播放器事件转成 [PlayerState]，并在播放页退出时释放原生资源。 */
interface PlayerController {
    val state: StateFlow<PlayerState>

    /** 独立发布格式变化，避免播放时钟的高频更新影响视频信息显示。 */
    val mediaInfo: StateFlow<PlaybackMediaInfo>

    /** 供逐帧覆盖层在界面线程采样的位置。平台播放器可直接读取当前播放时钟。 */
    val currentPositionMs: Long get() = state.value.positionMs

    /** 载入媒体地址及请求参数。[playWhenReady] 为 false 时完成准备后保持暂停。 */
    suspend fun load(descriptor: PlaybackDescriptor, playWhenReady: Boolean = true)

    fun play()

    fun pause()

    fun seekTo(positionMs: Long)

    fun setSpeed(speed: Float)

    /** 音量使用 0 到 1 的比例，由平台转换为播放器所需的单位。 */
    fun setVolume(volume: Float)

    fun release()
}
