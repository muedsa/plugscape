package com.muedsa.plugscape.ui.components

import coil3.ImageLoader
import coil3.annotation.ExperimentalCoilApi
import coil3.asImage
import coil3.decode.DecodeResult
import coil3.decode.DecodeUtils
import coil3.decode.Decoder
import coil3.decode.ImageSource
import coil3.fetch.SourceFetchResult
import coil3.request.Options
import coil3.request.maxBitmapSize
import coil3.size.Precision
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okio.BufferedSource
import okio.ByteString.Companion.encodeUtf8
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Pixmap
import org.jetbrains.skia.SamplingMode
import org.jetbrains.skia.impl.use
import org.jetbrains.skiko.Library

/** 解码 HEIC 的主图。网络、缓存和请求取消都沿用 Coil，解码器不再请求一次 URL。 */
internal class DesktopHeifDecoder private constructor(
    private val source: ImageSource,
    private val options: Options,
) : Decoder {
    override suspend fun decode(): DecodeResult = permits.withPermit {
        val context = currentCoroutineContext()
        context.ensureActive()
        val input = source.source()
        // 对未知 Content-Length 的响应同样生效，避免先把整个文件读进 JVM 再判断大小。
        require(!input.request(MAX_INPUT_BYTES + 1)) { "HEIC 图片超过 16 MiB" }
        context.ensureActive()
        // Pixmap.make 不会触发 Skia 的自动加载，第一张图片也可能恰好是 HEIC。
        Library.load()
        DesktopHeif.withPrimaryImage(input.buffer) { pixels ->
            // 原生 HEVC 解码不可挂起。滚出列表后无需再分配用于显示的位图。
            context.ensureActive()
            pixels.toCoilImage(options)
        }
    }

    companion object Factory : Decoder.Factory {
        private const val MAX_INPUT_BYTES = 16L * 1024 * 1024
        // 解码时 libheif 会暂存原尺寸的图像平面，限制大批封面同时解码时的峰值内存。
        private val permits = Semaphore(2)
        private val fileType = "ftyp".encodeUtf8()

        override fun create(result: SourceFetchResult, options: Options, imageLoader: ImageLoader): Decoder? =
            if (matches(result.source.source())) DesktopHeifDecoder(result.source, options) else null

        /** 仅读取第一个文件类型盒。mif1 是通用 HEIF 品牌，AVIF 也可能带它，不能据此抢占其他解码器。 */
        internal fun matches(source: BufferedSource): Boolean {
            if (!source.rangeEquals(4, fileType)) return false
            val header = source.peek()
            val size = header.readInt()
            header.skip(4)
            // ISO BMFF 的 size=1 表示随后还有一个 64 位长度。只探测有界且完整的品牌表。
            val payload = if (size == 1) {
                if (!header.request(8)) return false
                header.readLong() - 16
            } else {
                size.toLong() - 8
            }
            if (payload !in 8L..4096L || payload % 4 != 0L || !header.request(payload)) return false
            var heic = false
            repeat((payload / 4).toInt()) { index ->
                val brand = header.readUtf8(4)
                if (index == 1) return@repeat // 主品牌之后是 minor_version，不是兼容品牌。
                when (brand) {
                    "avif", "avis" -> return false
                    "heic", "heix", "heim", "heis" -> heic = true
                }
            }
            return heic
        }
    }
}

/** 采用与 Coil Skia 解码器一致的 FIT/FILL、最大位图和精度规则，缓存缩放后的独立位图。 */
@OptIn(ExperimentalCoilApi::class)
private fun Pixmap.toCoilImage(options: Options): DecodeResult {
    val width = info.width
    val height = info.height
    val max = options.maxBitmapSize
    val target = DecodeUtils.computeDstSize(width, height, options.size, options.scale, max)
    val scale = DecodeUtils.computeSizeMultiplier(width, height, target.first, target.second, options.scale, max)
    val factor = if (options.precision == Precision.INEXACT) scale.coerceAtMost(1.0) else scale
    val outWidth = (width * factor).toInt().coerceAtLeast(1)
    val outHeight = (height * factor).toInt().coerceAtLeast(1)
    val bitmap = Bitmap()
    try {
        check(bitmap.allocN32Pixels(outWidth, outHeight)) { "无法分配 HEIC 显示位图" }
        checkNotNull(bitmap.peekPixels()).use { output ->
            // 直接从原生 RGBA 平面复制或缩放，同时处理预乘 Alpha 和平台的 N32 通道顺序。
            check(scalePixels(output, SamplingMode.LINEAR)) { "HEIC 像素转换失败" }
        }
        bitmap.setImmutable()
        return DecodeResult(bitmap.asImage(), isSampled = outWidth < width || outHeight < height)
    } catch (failure: Throwable) {
        bitmap.close()
        throw failure
    }
}
