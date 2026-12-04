package com.muedsa.plugscape.player

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.IntSize
import com.sun.jna.Memory
import com.sun.jna.Native
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.Rect
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.math.roundToInt

/** 软件渲染和 OpenGL 回读共用对齐的像素内存。Compose 只读取交付后的帧副本。 */
internal class MpvRenderTarget(val size: IntSize) : AutoCloseable {
    val pitch = ((size.width * 4 + ALIGNMENT - 1) / ALIGNMENT) * ALIGNMENT
    val byteCount = Math.multiplyExact(pitch, size.height)
    private val allocation = Memory(byteCount.toLong() + ALIGNMENT - 1)
    private val pixels = allocation.align(ALIGNMENT)
    private val dimensions = Memory(8).apply {
        setInt(0, size.width)
        setInt(4, size.height)
    }
    private val format = Memory(5).apply { setString(0, "rgb0") }
    private val stride = Memory(Native.SIZE_T_SIZE.toLong()).apply {
        if (Native.SIZE_T_SIZE == 8) setLong(0, pitch.toLong()) else setInt(0, pitch)
    }
    // 与 render.h 中的 MPV_RENDER_PARAM_SW_* 对应。rgb0 的第四个字节是填充。
    val softwareParams = mpvRenderParams(17 to dimensions, 18 to format, 19 to stride, 20 to pixels)

    fun pixelBuffer() = pixels.getByteBuffer(0, byteCount.toLong())

    fun copyPixels(destination: ByteArray) {
        pixels.read(0, destination, 0, byteCount)
    }

    override fun close() {
        stride.close()
        format.close()
        dimensions.close()
        allocation.close()
    }

    private companion object {
        const val ALIGNMENT = 64
    }
}

/** 按显示区域等比缩小。启用着色器时允许放大到视口，供依赖输出尺寸的放大着色器使用。 */
internal fun mpvFrameSize(video: IntSize, viewport: IntSize, allowUpscale: Boolean = false): IntSize? {
    if (video.width <= 0 || video.height <= 0 || viewport.width <= 0 || viewport.height <= 0) return null
    val fit = minOf(viewport.width.toDouble() / video.width, viewport.height.toDouble() / video.height)
    val scale = if (allowUpscale) fit else fit.coerceAtMost(1.0)
    return IntSize(
        (video.width * scale).roundToInt().coerceAtLeast(1),
        (video.height * scale).roundToInt().coerceAtLeast(1),
    )
}

/** 原生渲染在锁外进行。Compose 只取下一张快照并复用已绘制的 Skia 图像。 */
internal class MpvVideoFrames {
    private val lock = ReentrantLock()
    private var image: Image? = null
    private var bytes = ByteArray(0)
    private var pending: PendingFrame? = null
    private val _version = MutableStateFlow(0L)
    val version: StateFlow<Long> = _version

    fun offer(target: MpvRenderTarget) = lock.withLock {
        // 界面来不及绘制时覆盖待绘帧，暂停或跳转后的最后一帧也能显示。
        if (bytes.size != target.byteCount) bytes = ByteArray(target.byteCount)
        target.copyPixels(bytes)
        pending = PendingFrame(target.size, target.pitch)
        _version.value++
    }

    fun draw(canvas: Canvas, size: Size) = lock.withLock {
        pending?.let { frame ->
            // RGB_888X 会忽略填充字节，即使该字节为零，视频像素也保持不透明。
            val info = ImageInfo(frame.size.width, frame.size.height, ColorType.RGB_888X, ColorAlphaType.OPAQUE)
            val next = Image.makeRaster(info, bytes, frame.pitch)
            image?.close()
            image = next
            pending = null
        }
        val current = image ?: return@withLock
        val scale = minOf(size.width / current.width, size.height / current.height)
        val width = current.width * scale
        val height = current.height * scale
        val bounds = Rect.makeXYWH((size.width - width) / 2, (size.height - height) / 2, width, height)
        canvas.drawImageRect(current, bounds)
    }

    fun clear() = lock.withLock {
        pending = null
        bytes = ByteArray(0)
        image?.close()
        image = null
        _version.value++
    }

    private data class PendingFrame(val size: IntSize, val pitch: Int)
}
