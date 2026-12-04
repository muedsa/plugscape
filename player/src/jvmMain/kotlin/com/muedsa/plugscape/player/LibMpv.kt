package com.muedsa.plugscape.player

import com.sun.jna.Callback
import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.NativeLong
import com.sun.jna.Platform
import com.sun.jna.Pointer
import com.sun.jna.StringArray
import com.sun.jna.Structure
import com.sun.jna.Union
import com.sun.jna.ptr.PointerByReference
import java.io.File

/** Kotlin 只绑定 ABI 2 中实际使用的客户端和渲染接口。 */
internal interface LibMpv : Library {
    fun mpv_client_api_version(): NativeLong
    fun mpv_create(): Pointer?
    fun mpv_initialize(handle: Pointer): Int
    fun mpv_terminate_destroy(handle: Pointer)
    fun mpv_set_option_string(handle: Pointer, name: String, value: String): Int
    fun mpv_set_property_string(handle: Pointer, name: String, value: String): Int
    fun mpv_set_property(handle: Pointer, name: String, format: Int, value: Pointer): Int
    fun mpv_command_async(handle: Pointer, id: Long, arguments: StringArray): Int
    fun mpv_observe_property(handle: Pointer, id: Long, name: String, format: Int): Int
    fun mpv_wait_event(handle: Pointer, timeout: Double): Pointer
    fun mpv_set_wakeup_callback(handle: Pointer, callback: MpvWakeup?, data: Pointer?)
    fun mpv_error_string(code: Int): String

    fun mpv_render_context_create(result: PointerByReference, handle: Pointer, params: Pointer): Int
    fun mpv_render_context_set_update_callback(context: Pointer, callback: MpvWakeup?, data: Pointer?)
    fun mpv_render_context_update(context: Pointer): Long
    fun mpv_render_context_render(context: Pointer, params: Pointer): Int
    fun mpv_render_context_free(context: Pointer)
}

internal fun interface MpvWakeup : Callback {
    fun invoke(data: Pointer?)
}

internal class MpvNodeValue : Union() {
    @JvmField var pointer: Pointer? = null
    @JvmField var int64: Long = 0
}

@Structure.FieldOrder("value", "format")
internal class MpvNode : Structure() {
    @JvmField var value = MpvNodeValue()
    @JvmField var format = 0

    fun writePointer(format: Int, pointer: Pointer) {
        this.format = format
        value.setType(Pointer::class.java)
        value.pointer = pointer
        write()
    }
}

@Structure.FieldOrder("count", "values", "keys")
internal class MpvNodeList : Structure() {
    @JvmField var count = 0
    @JvmField var values: Pointer? = null
    @JvmField var keys: Pointer? = null
}

/** 传入 mpv_node 字符串数组。各项使用 UTF-8，路径中的分号、冒号和反斜线不经过列表解析。 */
internal fun LibMpv.setShaderFiles(handle: Pointer, paths: List<String>) {
    val nodes = if (paths.isEmpty()) emptyArray() else MpvNode().toArray(paths.size)
    StringArray(paths.toTypedArray(), Charsets.UTF_8.name()).use { strings ->
        nodes.forEachIndexed { index, node ->
            (node as MpvNode).writePointer(1, requireNotNull(strings.getPointer(index.toLong() * Native.POINTER_SIZE)))
        }
        val list = MpvNodeList().apply {
            count = paths.size
            values = nodes.firstOrNull()?.pointer
            write()
        }
        val root = MpvNode().apply { writePointer(7, list.pointer) }
        // 6 是 MPV_FORMAT_NODE，内部的 7 是 MPV_FORMAT_NODE_ARRAY。同步设置时 libmpv 会复制值。
        checkStatus(mpv_set_property(handle, "glsl-shaders", 6, root.pointer), "设置 GLSL 着色器")
    }
}

@Structure.FieldOrder("eventId", "error", "replyUserData", "data")
internal class MpvEvent(pointer: Pointer) : Structure(pointer) {
    @JvmField var eventId: Int = 0
    @JvmField var error: Int = 0
    @JvmField var replyUserData: Long = 0
    @JvmField var data: Pointer? = null

    init {
        read()
    }

    companion object {
        // 与 client.h 中的 mpv_event_id 对应。
        const val NONE = 0
        const val SHUTDOWN = 1
        const val COMMAND_REPLY = 5
        const val END_FILE = 7
        const val FILE_LOADED = 8
        const val PLAYBACK_RESTART = 21
        const val PROPERTY_CHANGE = 22
    }
}

@Structure.FieldOrder("name", "format", "data")
internal class MpvPropertyValue(pointer: Pointer) : Structure(pointer) {
    @JvmField var name: Pointer? = null
    @JvmField var format: Int = 0
    @JvmField var data: Pointer? = null

    init {
        read()
    }
}

@Structure.FieldOrder("type", "data")
internal class MpvRenderParam : Structure() {
    @JvmField var type: Int = 0
    @JvmField var data: Pointer? = null
}

/** mpv_render_param 使用连续的结构体数组，并以 type = 0 的项结束。 */
internal fun mpvRenderParams(vararg values: Pair<Int, Pointer>): Pointer {
    val parameters = MpvRenderParam().toArray(values.size + 1)
    values.forEachIndexed { index, (type, data) ->
        val parameter = parameters[index] as MpvRenderParam
        parameter.type = type
        parameter.data = data
        parameter.write()
    }
    parameters.last().write()
    return parameters.first().pointer
}

internal fun LibMpv.checkStatus(status: Int, operation: String, recovery: PlaybackRecovery? = null) {
    if (status < 0) throw MpvNativeFailure("$operation 失败（$status，${mpv_error_string(status)}）", recovery)
}

/** 消息只包含操作名和 libmpv 自带的错误说明，可安全写入日志。 */
internal class MpvNativeFailure(
    message: String,
    val recovery: PlaybackRecovery? = null,
) : IllegalStateException(message)

internal class MpvUnavailable(message: String, cause: Throwable? = null) : IllegalStateException(message, cause)

internal object DesktopMpv {
    val library: LibMpv by lazy {
        val encoding = Library.OPTION_STRING_ENCODING to Charsets.UTF_8.name()
        val (name, options) = when {
            Platform.isWindows() -> {
                if (!Platform.isIntel() || !Platform.is64Bit()) {
                    throw MpvUnavailable("这个 Windows 包需要 x64 版 Plugscape 和运行时")
                }
                val root = System.getProperty("compose.application.resources.dir")
                    ?: throw MpvUnavailable("Windows 播放需要应用的原生资源，请从分发目录或 Gradle run 启动")
                val dll = File(root, "mpv/libmpv-2.dll")
                if (!dll.isFile) throw MpvUnavailable("应用的 mpv 资源缺少 libmpv-2.dll，请重新安装 Plugscape")
                // LOAD_WITH_ALTERED_SEARCH_PATH 以 DLL 所在目录查找随包提供的 vulkan-1.dll。
                dll.absolutePath to mapOf(encoding, Library.OPTION_OPEN_FLAGS to 0x00000008)
            }

            Platform.isMac() -> {
                val prefix = if (Platform.isARM()) "/opt/homebrew" else "/usr/local"
                val library = File(prefix, "opt/mpv/lib/libmpv.2.dylib")
                if (!library.isFile) throw MpvUnavailable("请用与 Plugscape 同架构的 Homebrew 执行 brew install mpv")
                library.absolutePath to mapOf(encoding)
            }

            Platform.isLinux() -> "libmpv.so.2" to mapOf(encoding)
            else -> throw MpvUnavailable("当前桌面平台不支持 libmpv")
        }

        try {
            Native.load(name, LibMpv::class.java, options).also {
                val version = it.mpv_client_api_version().toLong()
                if ((version ushr 16) != 2L) throw MpvUnavailable("当前 libmpv 的客户端 ABI 与 Plugscape 不兼容，需要 ABI 2")
            }
        } catch (error: UnsatisfiedLinkError) {
            val message = when {
                Platform.isWindows() -> "无法加载随包提供的 libmpv，请检查应用原生库是否完整"
                Platform.isMac() -> "无法加载 Homebrew 的 libmpv，请检查 mpv 和应用的架构"
                else -> "缺少 libmpv.so.2，请安装发行版的 libmpv2 或 mpv-libs"
            }
            throw MpvUnavailable(message, error)
        }
    }
}
