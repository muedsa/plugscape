package com.muedsa.plugscape.player

/** 当前播放轨道的格式快照，随实际输入格式变化更新。字段为空表示播放器尚未提供该信息。 */
data class PlaybackMediaInfo(
    val video: VideoTrackInfo = VideoTrackInfo(),
    val audio: AudioTrackInfo = AudioTrackInfo(),
)

/** 分辨率采用视频帧像素，帧率采用轨道或容器提供的标称值。 */
data class VideoTrackInfo(
    val width: Int? = null,
    val height: Int? = null,
    val frameRate: Double? = null,
    val codec: String? = null,
    val dynamicRange: VideoDynamicRange? = null,
)

data class AudioTrackInfo(
    val codec: String? = null,
    val channelCount: Int? = null,
    val sampleRateHz: Int? = null,
    val languageTag: String? = null,
)

enum class VideoDynamicRange {
    SDR, HDR_PQ, HLG, DOLBY_VISION,
}

/** Media3 提供 MIME 或 RFC 6381 编码标识，mpv 提供 FFmpeg 编码名。统一常见编码的展示名称。 */
internal fun codecDisplayName(value: String?): String? {
    val normalized = value?.trim()?.lowercase()?.takeIf(String::isNotEmpty) ?: return null
    val codec = if ('/' in normalized) normalized else normalized.substringBefore('.')
    return when (codec) {
        "video/avc", "h264", "avc1", "avc3", "dvav", "dva1" -> "H.264"
        "video/hevc", "hevc", "hev1", "hvc1", "dvhe", "dvh1" -> "HEVC"
        "video/av01", "av1", "av01", "dav1" -> "AV1"
        "video/x-vnd.on2.vp9", "vp9", "vp09" -> "VP9"
        "video/x-vnd.on2.vp8", "vp8", "vp08" -> "VP8"
        "video/mpeg2", "mpeg2video" -> "MPEG-2"
        "video/mp4v-es", "mpeg4", "mp4v" -> "MPEG-4"
        "audio/mp4a-latm", "aac", "mp4a" -> "AAC"
        "audio/mpeg", "mp3" -> "MP3"
        "audio/ac3", "ac3" -> "AC-3"
        "audio/eac3", "audio/eac3-joc", "eac3" -> "E-AC-3"
        "audio/true-hd", "truehd" -> "TrueHD"
        "audio/vnd.dts", "audio/vnd.dts.hd", "dts" -> "DTS"
        "audio/opus", "opus" -> "Opus"
        "audio/vorbis", "vorbis" -> "Vorbis"
        "audio/flac", "flac" -> "FLAC"
        "audio/raw" -> "PCM"
        "unknown", "video/x-unknown", "audio/x-unknown" -> null
        else -> if (codec.startsWith("pcm_")) "PCM" else codec.substringAfter('/').uppercase()
    }
}

/** 无可识别语言的轨道通常返回空值或 ISO 639 的 und。 */
internal fun String?.knownLanguageTag(): String? =
    this?.trim()?.takeUnless { it.isEmpty() || it.equals("und", ignoreCase = true) }
