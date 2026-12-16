package com.muedsa.plugscape.ui.components

import coil3.BitmapImage
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.decode.DataSource
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.maxBitmapSize
import coil3.size.Precision
import coil3.size.Scale
import coil3.size.Size
import com.sun.jna.Platform
import java.io.IOException
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import okio.Buffer
import org.junit.Assume.assumeTrue

class DesktopHeifDecoderTest {
    @Test
    fun `识别主品牌和兼容品牌且探测不消耗输入`() {
        val headers = listOf(
            Buffer().writeInt(16).writeUtf8("ftypheic").writeInt(0),
            Buffer().writeInt(24).writeUtf8("ftypmif1").writeInt(0).writeUtf8("miafheix"),
            Buffer().writeInt(1).writeUtf8("ftyp").writeLong(28).writeUtf8("mif1").writeInt(0).writeUtf8("heic"),
        )
        for (header in headers) {
            val before = header.snapshot()
            assertTrue(DesktopHeifDecoder.matches(header))
            assertEquals(before, header.snapshot())
        }
    }

    @Test
    fun `其他图片和不完整的文件类型盒交给默认解码器`() {
        val headers = listOf(
            Buffer().write(png),
            Buffer().writeInt(20).writeUtf8("ftypavif").writeInt(0).writeUtf8("mif1"),
            Buffer().writeInt(20).writeUtf8("ftypheic").writeInt(0).writeUtf8("avis"),
            Buffer().writeInt(20).writeUtf8("ftypisom").writeInt(0).writeUtf8("hvc1"),
            Buffer().writeInt(16).writeUtf8("ftypmif1heic"), // minor_version 恰好等于 heic
            Buffer().writeInt(16).writeUtf8("ftypmif1").writeInt(0).writeUtf8("heic"), // 已在盒外
            Buffer().writeInt(1).writeUtf8("ftyp").writeInt(0),
            Buffer().writeInt(24).writeUtf8("ftypheic").writeInt(0),
            Buffer().writeInt(Int.MAX_VALUE).writeUtf8("ftypheic").writeInt(0),
        )
        for (header in headers) {
            val before = header.snapshot()
            assertFalse(DesktopHeifDecoder.matches(header))
            assertEquals(before, header.snapshot())
        }
    }

    @Test
    fun `Windows 随包的解码库能作为首个解码器并保留缓存中的颜色和尺寸`() = withLoader {
        // Linux 和 macOS 的系统包是可选项，Windows x64 则必须仅依赖分发包完成此测试。
        assumeTrue(Platform.isWindows() && Platform.isIntel() && Platform.is64Bit())
        val original = request().memoryCacheKey("heic-original").build()
        val first = assertIs<SuccessResult>(execute(original))
        assertEquals(64, first.image.width)
        assertEquals(32, first.image.height)
        assertFalse(first.isSampled)
        val cached = assertIs<SuccessResult>(execute(original))
        assertEquals(DataSource.MEMORY_CACHE, cached.dataSource)
        // 此时 libheif 已释放原始主图。验证缓存结果仍持有独立像素，且 RGBA 到 N32 未颠倒红蓝通道。
        assertEquals(0xffff0000.toInt(), assertIs<BitmapImage>(cached.image).bitmap.getColor(32, 16))

        val fit = assertIs<SuccessResult>(execute(request().size(16, 16).scale(Scale.FIT).build()))
        assertEquals(16 to 8, fit.image.width to fit.image.height)
        assertTrue(fit.isSampled)
        val fill = assertIs<SuccessResult>(execute(request().size(16, 16).scale(Scale.FILL).build()))
        assertEquals(32 to 16, fill.image.width to fill.image.height)
        val inexact = assertIs<SuccessResult>(execute(request().size(128, 64).precision(Precision.INEXACT).build()))
        assertEquals(64 to 32, inexact.image.width to inexact.image.height)
        val limited = assertIs<SuccessResult>(execute(request().maxBitmapSize(Size(32, 32)).build()))
        assertEquals(32 to 16, limited.image.width to limited.image.height)
    }

    @Test
    fun `损坏的 HEIC 只影响当前请求且 PNG 仍由 Skia 解码`() = withLoader {
        val failure = assertIs<ErrorResult>(execute(request().data(red.copyOf(24)).build()))
        assertIs<IOException>(failure.throwable)
        val result = assertIs<SuccessResult>(execute(request().data(png).build()))
        assertEquals(1 to 1, result.image.width to result.image.height)
    }

    private fun request() = ImageRequest.Builder(PlatformContext.INSTANCE).data(red)

    private fun withLoader(block: suspend ImageLoader.() -> Unit) = runBlocking {
        createDesktopImageHttpClient { false }.use { client ->
            val loader = createDesktopImageLoader(PlatformContext.INSTANCE, client) { false }
            try {
                loader.block()
            } finally {
                loader.shutdown()
            }
        }
    }

    // 用 x265 编码的单帧纯红色测试图，无网络依赖。PNG 用作不应进入 HEIC 解码器的对照。
    private val red = checkNotNull(javaClass.getResourceAsStream("/red-64x32.heic")).use { it.readBytes() }
    private val png = Base64.getDecoder().decode(
        "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=",
    )
}
