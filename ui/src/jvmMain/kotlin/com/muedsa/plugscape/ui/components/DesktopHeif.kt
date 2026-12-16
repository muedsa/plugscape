package com.muedsa.plugscape.ui.components

import com.sun.jna.Library
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Platform
import com.sun.jna.Pointer
import com.sun.jna.Structure
import com.sun.jna.ptr.IntByReference
import com.sun.jna.ptr.PointerByReference
import java.io.File
import java.io.IOException
import okio.Buffer
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.Pixmap
import org.jetbrains.skia.impl.use

/** 仅绑定 libheif 1.x 读取静态主图所需的 C 接口。size_t 在支持的 64 位桌面平台上对应 Long。 */
internal interface LibHeif : Library {
    fun heif_init(params: Pointer?): HeifError
    fun heif_deinit()
    fun heif_have_decoder_for_format(format: Int): Int
    fun heif_context_alloc(): Pointer?
    fun heif_context_free(context: Pointer)
    fun heif_context_set_maximum_image_size_limit(context: Pointer, maximumWidth: Int)
    fun heif_context_set_max_decoding_threads(context: Pointer, threads: Int)
    fun heif_context_read_from_memory_without_copy(context: Pointer, data: Pointer, size: Long, options: Pointer?): HeifError
    fun heif_context_get_primary_image_handle(context: Pointer, handle: PointerByReference): HeifError
    fun heif_image_handle_release(handle: Pointer)
    fun heif_image_handle_get_width(handle: Pointer): Int
    fun heif_image_handle_get_height(handle: Pointer): Int
    fun heif_decode_image(handle: Pointer, image: PointerByReference, colorspace: Int, chroma: Int, options: Pointer?): HeifError
    fun heif_image_release(image: Pointer)
    fun heif_image_get_width(image: Pointer, channel: Int): Int
    fun heif_image_get_height(image: Pointer, channel: Int): Int
    fun heif_image_get_plane_readonly(image: Pointer, channel: Int, stride: IntByReference): Pointer?
    fun heif_image_is_premultiplied_alpha(image: Pointer): Int
}

/** heif_error 按值返回。保留消息指针以匹配原生布局，日志只使用错误码，不读取文件中的文本。 */
@Structure.FieldOrder("code", "subcode", "message")
internal class HeifError : Structure(), Structure.ByValue {
    @JvmField var code = 0
    @JvmField var subcode = 0
    @JvmField var message: Pointer? = null

    fun check(stage: String) {
        if (code != 0) throw IOException("HEIC $stage 失败（$code/$subcode）")
    }
}

internal object DesktopHeif {
    private const val HEVC = 1
    private const val RGB = 1
    private const val INTERLEAVED_RGBA = 11
    private const val INTERLEAVED_CHANNEL = 10
    private const val MAX_SIZE = 4096

    // 缺少可选系统库时只让 HEIC 请求失败，避免同一页的每张封面都重新查找动态库。
    private val library by lazy {
        try {
            Result.success(loadLibrary())
        } catch (error: IOException) {
            Result.failure(error)
        } catch (error: LinkageError) {
            Result.failure(IOException("无法加载 libheif，请检查图片解码库和系统架构", error))
        }
    }

    private fun loadLibrary(): LibHeif {
        if (Native.SIZE_T_SIZE != 8) throw IOException("HEIC 解码需要 64 位运行时")
        return when {
            Platform.isWindows() -> {
                val root = System.getProperty("compose.application.resources.dir")
                    ?: throw IOException("缺少应用资源目录，请通过 Gradle run 或安装包启动")
                val dll = File(root, "heif/heif.dll")
                if (!dll.isFile || !File(root, "heif/libde265.dll").isFile) {
                    throw IOException("应用的 HEIC 解码库不完整，请重新安装 Plugscape")
                }
                // LOAD_WITH_ALTERED_SEARCH_PATH 让 heif.dll 优先在自身目录查找 libde265.dll。
                Native.load(dll.absolutePath, LibHeif::class.java, mapOf(Library.OPTION_OPEN_FLAGS to 0x00000008))
            }
            Platform.isMac() -> {
                val prefix = if (Platform.isARM()) "/opt/homebrew" else "/usr/local"
                Native.load("$prefix/opt/libheif/lib/libheif.1.dylib", LibHeif::class.java)
            }
            Platform.isLinux() -> Native.load("libheif.so.1", LibHeif::class.java)
            else -> throw IOException("当前桌面平台不支持 HEIC 解码")
        }
    }

    /** 仅读取已经过长度检查的完整输入。像素归 libheif 所有，调用方必须在回调内完成复制。 */
    fun <T> withPrimaryImage(input: Buffer, consume: (Pixmap) -> T): T {
        val api = library.getOrThrow()
        try {
            // 部分 Linux 发行版将 HEVC 后端单独打包。init 会加载这些模块，并按引用计数配对释放。
            api.heif_init(null).check("初始化")
            try {
                if (api.heif_have_decoder_for_format(HEVC) == 0) throw IOException("libheif 缺少 HEVC 解码器")
                return api.readImage(input, consume)
            } finally {
                api.heif_deinit()
            }
        } catch (error: UnsatisfiedLinkError) {
            throw IOException("HEIC 原生接口不可用，请检查 libheif 和 Skia 版本", error)
        }
    }

    private fun <T> LibHeif.readImage(input: Buffer, consume: (Pixmap) -> T): T {
        val length = input.size
        // libheif 会一直借用输入地址。直接从 Okio 分段写入，直到上下文释放之后才能关闭这块内存。
        Memory(length).use { encoded ->
            val target = encoded.getByteBuffer(0, length)
            while (target.hasRemaining()) {
                if (input.read(target) <= 0) throw IOException("HEIC 文件不完整")
            }
            val context = heif_context_alloc() ?: throw IOException("无法分配 HEIC 上下文")
            try {
                // 同时解码的图片数已由 Coil 解码器控制，避免每张分块图片再并发创建多个任务。
                heif_context_set_maximum_image_size_limit(context, MAX_SIZE)
                heif_context_set_max_decoding_threads(context, 0)
                heif_context_read_from_memory_without_copy(context, encoded, length, null).check("读取文件")
                return decodePrimary(context, consume)
            } finally {
                heif_context_free(context)
            }
        }
    }

    private fun <T> LibHeif.decodePrimary(context: Pointer, consume: (Pixmap) -> T): T {
        val handleRef = PointerByReference()
        heif_context_get_primary_image_handle(context, handleRef).check("读取主图")
        val handle = handleRef.value ?: throw IOException("缺少 HEIC 主图")
        try {
            checkDimensions(heif_image_handle_get_width(handle), heif_image_handle_get_height(handle))
            val imageRef = PointerByReference()
            heif_decode_image(handle, imageRef, RGB, INTERLEAVED_RGBA, null).check("解码主图")
            val image = imageRef.value ?: throw IOException("缺少 HEIC 像素数据")
            try {
                return rgbaPixels(image).use(consume)
            } finally {
                heif_image_release(image)
            }
        } finally {
            heif_image_handle_release(handle)
        }
    }

    private fun LibHeif.rgbaPixels(image: Pointer): Pixmap {
        // 旋转、裁剪或分块合成后，实际平面尺寸和行间距可能与文件头不同，必须从同一通道重新取得。
        val width = heif_image_get_width(image, INTERLEAVED_CHANNEL)
        val height = heif_image_get_height(image, INTERLEAVED_CHANNEL)
        checkDimensions(width, height)
        val stride = IntByReference()
        val pixels = heif_image_get_plane_readonly(image, INTERLEAVED_CHANNEL, stride)
            ?: throw IOException("缺少 HEIC RGBA 平面")
        if (stride.value < width * 4 || stride.value.toLong() * height > Int.MAX_VALUE) {
            throw IOException("HEIC 像素行间距异常")
        }
        val alpha = if (heif_image_is_premultiplied_alpha(image) != 0) ColorAlphaType.PREMUL else ColorAlphaType.UNPREMUL
        val info = ImageInfo(width, height, ColorType.RGBA_8888, alpha)
        return Pixmap.make(info, Pointer.nativeValue(pixels), stride.value)
    }

    private fun checkDimensions(width: Int, height: Int) {
        if (width <= 0 || height <= 0 || width.toLong() * height > MAX_SIZE * MAX_SIZE) {
            throw IOException("HEIC 图片尺寸无效或超出限制（${width}×$height）")
        }
    }
}
