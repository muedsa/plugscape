package com.muedsa.plugscape.player

import com.muedsa.plugscape.plugin.api.ClearKey
import com.muedsa.plugscape.plugin.api.ClearKeyDrm
import com.muedsa.plugscape.plugin.api.PlaybackDescriptor
import com.muedsa.plugscape.plugin.api.StreamKind

/**
 * libmpv 为主地址和 audio-files 共用一组 demuxer-lavf-o。DASH 和 MOV/MP4 分别读取
 * cenc_decryption_* 和 decryption_*，未声明格式的签名 URL 由 FFmpeg 探测。
 * 只收集本次选中的地址，绝不遍历 alternatives，也不把选项拼到 URL 或请求头上。
 */
internal fun PlaybackDescriptor.mpvClearKeyOptions(): String? {
    val groups = linkedMapOf<String, MutableList<ClearKey>>()
    fun add(kind: StreamKind, drm: ClearKeyDrm?) {
        if (drm == null) return
        when (kind) {
            StreamKind.MP4 -> groups.getOrPut("decryption_key") { mutableListOf() }.addAll(drm.keys)
            StreamKind.DASH -> groups.getOrPut("cenc_decryption_key") { mutableListOf() }.addAll(drm.keys)
            StreamKind.OTHER -> {
                add(StreamKind.MP4, drm)
                add(StreamKind.DASH, drm)
            }
            StreamKind.FLV, StreamKind.HLS, StreamKind.SMOOTH_STREAMING ->
                throw MpvUnavailable("桌面端 ClearKey 仅支持 CENC MP4 和 DASH")
        }
    }
    add(kind, drm)
    audio?.let { add(it.kind, it.drm) }
    if (groups.isEmpty()) return null

    // 选项值已经过 32 位十六进制校验。逗号分隔 mpv 选项，冒号分隔 FFmpeg 字典中的键值对。
    return groups.entries.joinToString(",") { (name, entries) ->
        val keys = linkedMapOf<String?, String>()
        for (entry in entries) {
            val id = entry.kid?.lowercase()
            val value = entry.key.lowercase()
            val previous = keys.put(id, value)
            if (previous != null && previous != value) {
                if (id == null) throw MpvUnavailable("音视频使用不同的 ClearKey 密钥，请分别提供 kid")
                throw MpvUnavailable("音视频为同一个 kid 指定了不同的 ClearKey 密钥")
            }
        }
        val default = keys[null]
        if (default != null) {
            // 无 KID 的默认密钥会作用于整个解复用器，禁止拿它为另一条加密流兜底。
            if (keys.size > 1) throw MpvUnavailable("音视频有多个 ClearKey 配置，请分别提供 kid")
            "$name=$default"
        } else {
            // 即使只有一把显式密钥也按 KID 查找，不能在不匹配时退回默认密钥。
            keys.entries.joinToString(":", prefix = "${name}s=") { (id, key) -> "$id=$key" }
        }
    }
}
