package com.muedsa.plugscape.player

import com.jogamp.opengl.GL
import com.jogamp.opengl.GL2ES3
import com.jogamp.opengl.GL3
import com.jogamp.opengl.GLCapabilities
import com.jogamp.opengl.GLContext
import com.jogamp.opengl.GLDrawable
import com.jogamp.opengl.GLDrawableFactory
import com.jogamp.opengl.GLProfile
import com.sun.jna.Callback
import com.sun.jna.Memory
import com.sun.jna.Pointer
import com.sun.jna.Structure
import com.sun.jna.ptr.PointerByReference
import jogamp.opengl.GLContextImpl

/** 播放器线程持有独立的 OpenGL 上下文，先让 libmpv 渲染到 FBO，再回读到 Compose 的帧缓冲。 */
internal class MpvOpenGlRenderer private constructor(
    private val api: LibMpv,
    val context: Pointer,
    private val drawable: GLDrawable,
    private val glContext: GLContext,
    /**
     * 保存 libmpv 初始化参数，使其中的 JNA 回调与渲染上下文同生命周期。
     *
     * JNA 只以弱引用登记 Callback，回调对象被回收后对应的 native trampoline 会失效。
     * 当前 libmpv 在 mpv_render_context_create() 内一次性解析全部 OpenGL 函数，
     * 之后不再调用 get_proc_address；但该行为属于实现细节而非 API 约定。
     * 因此在渲染器上保留强引用，直到 mpv_render_context_free() 完成后再解除，
     * 避免未来 libmpv 改变解析时机时回调已被回收。
     */
    private val initParams: MpvOpenGlInitParams,
) : AutoCloseable {
    private val gl = glContext.gl.getGL3()
    private var framebuffer: Framebuffer? = null

    fun render(target: MpvRenderTarget) {
        if (framebuffer?.target !== target) {
            framebuffer?.close()
            framebuffer = null
            framebuffer = Framebuffer(gl, target)
        }
        val output = requireNotNull(framebuffer)
        api.checkStatus(api.mpv_render_context_render(context, output.params), "OpenGL 渲染视频帧")
        output.readPixels()
    }

    override fun close() {
        try {
            // libmpv 释放 GPU 资源时仍需要创建渲染器的 OpenGL 上下文处于当前线程。
            api.mpv_render_context_free(context)
        } finally {
            // 上下文释放后 libmpv 不会再解析 OpenGL 函数，解除回调强引用让 JNA 回收 trampoline。
            initParams.getProcAddress = null
            try {
                framebuffer?.close()
            } finally {
                destroyOpenGlContext(drawable, glContext)
            }
        }
    }

    companion object {
        fun open(api: LibMpv, handle: Pointer): MpvOpenGlRenderer {
            val profile = GLProfile.get(GLProfile.GL3)
            val capabilities = GLCapabilities(profile).apply {
                setOnscreen(false)
                setDoubleBuffered(false)
            }
            // 离屏 drawable 只用来建立上下文。实际帧缓冲随播放区域调整大小。
            val drawable = GLDrawableFactory.getFactory(profile)
                .createOffscreenDrawable(null, capabilities, null, 16, 16)
            var gl: GLContext? = null
            var context: Pointer? = null
            try {
                drawable.setRealized(true)
                val current = drawable.createContext(null).also { gl = it }
                check(current.makeCurrent() != GLContext.CONTEXT_NOT_CURRENT) { "无法激活 OpenGL 上下文" }
                val lookup = (current as GLContextImpl).getGLDynamicLookupHelper()
                val init = MpvOpenGlInitParams().apply {
                    getProcAddress = MpvGetOpenGlProcAddress { _, name ->
                        // 平台实现同时查找驱动扩展和系统 OpenGL 库导出的函数。
                        val address = lookup.dynamicLookupFunction(name)
                        if (address == 0L) null else Pointer(address)
                    }
                    write()
                }
                val renderer = Memory(7).use { type ->
                    type.setString(0, "opengl")
                    val result = PointerByReference()
                    // render.h 中 1 为 API 类型，2 为 mpv_opengl_init_params。
                    api.checkStatus(
                        api.mpv_render_context_create(result, handle, mpvRenderParams(1 to type, 2 to init.pointer)),
                        "创建 OpenGL 渲染器",
                    )
                    requireNotNull(result.value)
                }
                context = renderer
                return MpvOpenGlRenderer(api, renderer, drawable, current, init)
            } catch (error: Throwable) {
                try {
                    context?.let(api::mpv_render_context_free)
                } finally {
                    destroyOpenGlContext(drawable, gl)
                }
                throw error
            }
        }
    }

    private class Framebuffer(private val gl: GL3, val target: MpvRenderTarget) : AutoCloseable {
        private val framebuffer = IntArray(1)
        private val color = IntArray(1)
        private val pixels = target.pixelBuffer()
        // JNA 需要在每次回读前保留实际尺寸与附件格式的原生结构体。
        private val fbo = MpvOpenGlFbo()
        val params: Pointer

        init {
            try {
                gl.glGenFramebuffers(1, framebuffer, 0)
                gl.glBindFramebuffer(GL.GL_FRAMEBUFFER, framebuffer[0])
                gl.glGenRenderbuffers(1, color, 0)
                gl.glBindRenderbuffer(GL.GL_RENDERBUFFER, color[0])
                gl.glRenderbufferStorage(GL.GL_RENDERBUFFER, GL.GL_RGBA8, target.size.width, target.size.height)
                gl.glFramebufferRenderbuffer(GL.GL_FRAMEBUFFER, GL.GL_COLOR_ATTACHMENT0, GL.GL_RENDERBUFFER, color[0])
                check(gl.glCheckFramebufferStatus(GL.GL_FRAMEBUFFER) == GL.GL_FRAMEBUFFER_COMPLETE) {
                    "无法创建 ${target.size.width}×${target.size.height} 的 OpenGL 帧缓冲"
                }
            } catch (error: Throwable) {
                close()
                throw error
            } finally {
                gl.glBindRenderbuffer(GL.GL_RENDERBUFFER, 0)
                gl.glBindFramebuffer(GL.GL_FRAMEBUFFER, 0)
            }
            fbo.name = framebuffer[0]
            fbo.width = target.size.width
            fbo.height = target.size.height
            fbo.internalFormat = GL.GL_RGBA8
            fbo.write()
            // 3 即 MPV_RENDER_PARAM_OPENGL_FBO。默认的离屏方向与回读后从第一行绘制的顺序一致。
            params = mpvRenderParams(3 to fbo.pointer)
        }

        fun readPixels() {
            gl.glBindFramebuffer(GL.GL_READ_FRAMEBUFFER, framebuffer[0])
            gl.glReadBuffer(GL.GL_COLOR_ATTACHMENT0)
            // 与软件帧共享按 64 字节对齐的行跨度，同时在交还前恢复 OpenGL 默认状态。
            gl.glPixelStorei(GL2ES3.GL_PACK_ROW_LENGTH, target.pitch / 4)
            try {
                gl.glReadPixels(0, 0, target.size.width, target.size.height, GL.GL_RGBA, GL.GL_UNSIGNED_BYTE, pixels)
            } finally {
                gl.glPixelStorei(GL2ES3.GL_PACK_ROW_LENGTH, 0)
                gl.glBindFramebuffer(GL.GL_READ_FRAMEBUFFER, 0)
            }
        }

        override fun close() {
            gl.glDeleteRenderbuffers(1, color, 0)
            gl.glDeleteFramebuffers(1, framebuffer, 0)
        }
    }
}

private fun destroyOpenGlContext(drawable: GLDrawable, context: GLContext?) {
    try {
        try {
            if (context?.isCurrent == true) context.release()
        } finally {
            context?.destroy()
        }
    } finally {
        drawable.setRealized(false)
    }
}

internal fun interface MpvGetOpenGlProcAddress : Callback {
    fun invoke(data: Pointer?, name: String): Pointer?
}

@Structure.FieldOrder("getProcAddress", "data")
internal class MpvOpenGlInitParams : Structure() {
    @JvmField var getProcAddress: MpvGetOpenGlProcAddress? = null
    @JvmField var data: Pointer? = null
}

@Structure.FieldOrder("name", "width", "height", "internalFormat")
internal class MpvOpenGlFbo : Structure() {
    @JvmField var name = 0
    @JvmField var width = 0
    @JvmField var height = 0
    @JvmField var internalFormat = 0
}
