package com.muedsa.plugscape.player

import com.sun.jna.Pointer

/** 原生格式编号来自 client.h。所有值在播放器线程处理，状态中只保留 Kotlin 数据。 */
internal enum class MpvMediaInfoProperty(val propertyName: String, val format: Int) {
    VIDEO_WIDTH("video-params/w", 4),
    VIDEO_HEIGHT("video-params/h", 4),
    VIDEO_FRAME_RATE("container-fps", 5),
    VIDEO_CODEC("video-format", 1),
    VIDEO_TRANSFER("video-params/gamma", 1),
    // 暂停时音频输出可能尚未建立，详情使用当前选中音轨的源格式。
    AUDIO_CODEC("current-tracks/audio/codec", 1),
    AUDIO_CHANNELS("current-tracks/audio/demux-channel-count", 4),
    AUDIO_SAMPLE_RATE("current-tracks/audio/demux-samplerate", 4),
    AUDIO_LANGUAGE("current-tracks/audio/lang", 1);

    fun read(info: PlaybackMediaInfo, data: Pointer?): PlaybackMediaInfo {
        val video = info.video
        val audio = info.audio
        return when (this) {
            VIDEO_WIDTH -> info.copy(video = video.copy(width = data.positiveInt()))
            VIDEO_HEIGHT -> info.copy(video = video.copy(height = data.positiveInt()))
            VIDEO_FRAME_RATE -> {
                val fps = data?.getDouble(0)?.takeIf { it > 0 && it.isFinite() }
                info.copy(video = video.copy(frameRate = fps))
            }
            VIDEO_CODEC -> info.copy(video = video.copy(codec = codecDisplayName(data.mpvString())))
            VIDEO_TRANSFER -> {
                val range = when (data.mpvString()) {
                    "pq" -> VideoDynamicRange.HDR_PQ
                    "hlg" -> VideoDynamicRange.HLG
                    "bt.1886", "srgb", "gamma2.2", "gamma2.8" -> VideoDynamicRange.SDR
                    else -> null
                }
                info.copy(video = video.copy(dynamicRange = range))
            }
            AUDIO_CODEC -> info.copy(audio = audio.copy(codec = codecDisplayName(data.mpvString())))
            AUDIO_CHANNELS -> info.copy(audio = audio.copy(channelCount = data.positiveInt()))
            AUDIO_SAMPLE_RATE -> info.copy(audio = audio.copy(sampleRateHz = data.positiveInt()))
            AUDIO_LANGUAGE -> info.copy(audio = audio.copy(languageTag = data.mpvString().knownLanguageTag()))
        }
    }
}

private fun Pointer?.positiveInt(): Int? =
    this?.getLong(0)?.takeIf { it in 1L..Int.MAX_VALUE.toLong() }?.toInt()

/** MPV_FORMAT_STRING 的事件数据指向 char*，在下一次获取原生事件前复制为 Kotlin 字符串。 */
private fun Pointer?.mpvString(): String? = this?.getPointer(0)?.getString(0, "UTF-8")
