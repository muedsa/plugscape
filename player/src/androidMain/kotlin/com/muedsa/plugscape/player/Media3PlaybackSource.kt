package com.muedsa.plugscape.player

import android.net.InetAddresses
import android.net.Uri
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import com.muedsa.plugscape.plugin.api.StreamKind
import java.net.URI
import java.net.URISyntaxException
import kotlinx.coroutines.CancellationException
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** 传输协议由 URL 决定。StreamKind 只描述媒体格式，例如同一份 FLV 可以通过 HTTP 或 RTMP 传输。 */
internal enum class Media3Protocol { HTTP, RTSP, UDP }

/** 仅使用宿主生成的提示，不将带有登录信息或签名的原始 URL 放入错误界面。 */
internal class InvalidMediaSource(message: String) : IllegalArgumentException(message)

/** 只在选中本地地址或 UDP 接收端时申请权限。主线程不做 DNS 查询，也不提前检查未选择的备用地址。 */
@RequiresApi(Build.VERSION_CODES.CINNAMON_BUN)
internal fun needsLocalNetwork(url: String): Boolean {
    val uri = Uri.parse(url)
    when (uri.scheme?.lowercase()) {
        "udp" -> return true
        "rtsp", "rtspt", "http", "https" -> Unit
        else -> return false
    }
    val host = uri.host?.removeSurrounding("[", "]") ?: return false
    if (host.trimEnd('.').endsWith(".local", ignoreCase = true)) return true
    if (!InetAddresses.isNumericAddress(host)) return false
    val address = InetAddresses.parseNumericAddress(host)
    // Inet6Address.isSiteLocalAddress 不包含 IPv6 唯一本地地址 fc00::/7。
    val bytes = address.address
    return address.isSiteLocalAddress || address.isLinkLocalAddress || address.isMulticastAddress ||
        (bytes.size == 16 && (bytes[0].toInt() and 0xfe) == 0xfc)
}

internal fun media3Protocol(url: String, encrypted: Boolean): Media3Protocol {
    val protocol = when (url.substringBefore("://", "").lowercase()) {
        "http", "https" -> {
            // 按实际使用的 OkHttp 规则校验，避免对签名查询串做额外的 URI 规范化。
            if (url.toHttpUrlOrNull() == null) throw InvalidMediaSource("HTTP 播放地址无效")
            return Media3Protocol.HTTP
        }
        "rtsp", "rtspt" -> Media3Protocol.RTSP
        "udp" -> Media3Protocol.UDP
        "" -> throw InvalidMediaSource("播放地址无效，请提供完整的网络地址")
        else -> throw InvalidMediaSource("此设备不支持该播放协议")
    }
    if (encrypted) throw InvalidMediaSource("当前播放协议不支持 ClearKey")
    val uri = try {
        URI(url)
    } catch (_: URISyntaxException) {
        throw InvalidMediaSource("播放地址格式错误")
    }
    if (uri.host.isNullOrEmpty()) throw InvalidMediaSource("播放地址缺少有效主机")
    // UDP 接收端没有默认端口，必须在交给播放器工作线程前拒绝无效的绑定地址。
    if ((protocol == Media3Protocol.UDP || uri.port != -1) && uri.port !in 1..65535) {
        throw InvalidMediaSource("播放地址的端口无效")
    }
    return protocol
}

internal fun StreamKind.manifestMimeType(): String? = when (this) {
    StreamKind.HLS -> MimeTypes.APPLICATION_M3U8
    StreamKind.DASH -> MimeTypes.APPLICATION_MPD
    StreamKind.SMOOTH_STREAMING -> MimeTypes.APPLICATION_SS
    else -> null
}

/** 初始化失败时允许用户重试或换源，协程取消及虚拟机致命错误必须继续向上传播。 */
internal fun media3LoadError(failure: Throwable): String = when (failure) {
    is CancellationException -> throw failure
    is InvalidMediaSource -> failure.message.orEmpty()
    is LinkageError -> "当前设备无法加载所需的播放组件"
    is IllegalArgumentException -> "播放地址或媒体参数无效"
    is IllegalStateException -> "无法创建媒体源，请检查播放格式或切换地址"
    is Exception -> "无法加载媒体，请重试或切换播放地址"
    else -> throw failure
}

/** 异步失败仍由 Media3 监听器处理，区分清单、容器与设备解码能力。 */
internal fun media3PlaybackError(code: Int): String? = when (code) {
    PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED -> "不支持此播放清单格式"
    PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED -> "不支持此媒体封装格式"
    PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED -> "当前设备不支持此音视频编码"
    PlaybackException.ERROR_CODE_DECODER_INIT_FAILED -> "当前设备无法初始化音视频解码器"
    PlaybackException.ERROR_CODE_IO_NO_PERMISSION -> "没有访问媒体的权限，请检查系统网络权限"
    else -> null
}

/** 直播窗口的位置会随时间移动，断线后应从当前直播默认位置重新开始。点播保留原来的续播位置。 */
internal fun media3PlaybackRecovery(code: Int, live: Boolean, parserFailure: Boolean): PlaybackRecovery? = when (code) {
    PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW -> PlaybackRecovery.LIVE_EDGE
    PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED ->
        PlaybackRecovery.RESUME_POSITION.takeIf { parserFailure }
    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ->
        if (live) PlaybackRecovery.LIVE_EDGE else PlaybackRecovery.RESUME_POSITION
    else -> null
}

/**
 * 直播上游正常关流时，Media3 可能只报告 STATE_ENDED。此时 isPlaying 已变为 false，
 * 用本次载入是否实际播放过和最新播放意图判断，避免预缓冲、暂停及切源触发额外拉流。
 * 这里只交付一次恢复信号，退避、次数上限和手动重试由播放页与网络错误统一处理。
 */
internal fun PlayerState.withMedia3EndState(playbackState: Int): PlayerState {
    // 停止或清空时间轴后保留最后的完成状态。重复回调也不能覆盖已有错误或把它标为正常播放完成。
    if (playbackState == Player.STATE_IDLE) return this
    if (playbackState != Player.STATE_ENDED || error != null) return if (ended) copy(ended = false) else this
    if (!live || !started || !playWhenReady) return copy(ended = true)
    return copy(ended = false, error = "直播连接已结束", recovery = PlaybackRecovery.LIVE_EDGE)
}
