package com.muedsa.plugscape.plugin.runtime

import io.ktor.client.plugins.websocket.DefaultClientWebSocketSession
import io.ktor.websocket.ChannelOverflowException
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.FrameTooBigException
import io.ktor.websocket.close
import io.ktor.websocket.readText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** 每条连接的请求在会话协程内存活，SDK 处理完成一条消息后再拉取下一条。 */
internal class NativeSockets(private val http: PluginHttpClient, private val scope: CoroutineScope) {
    private data class Connection(
        val socket: DefaultClientWebSocketSession,
        val worker: Job,
        val drained: CompletableDeferred<Unit>,
    )

    private val open = ConcurrentHashMap<Int, Connection>()
    private val ids = AtomicInteger()
    private val permits = Semaphore(8)
    private val lifecycle = Any()
    private var closed = false

    suspend fun call(operation: String, args: List<Any?>): Any? {
        if (operation == "connect") return connect(args)
        val id = args.firstOrNull().nativeInt("连接", 1..Int.MAX_VALUE)
        val connection = open[id] ?: return when (operation) {
            "close" -> null
            "next" -> closeEvent(null)
            else -> nativeArgument("WebSocket 已关闭")
        }
        return when (operation) {
            "next" -> next(id, connection)
            "send" -> {
                val frame = when (val data = args.getOrNull(1)) {
                    is String -> Frame.Text(data)
                    is ByteArray -> Frame.Binary(true, data)
                    else -> nativeArgument("消息应为字符串或 Uint8Array")
                }
                if (frame.data.size > NATIVE_BYTES_LIMIT) nativeLimit("WebSocket 消息超过 8 MiB")
                connection.socket.send(frame)
                null
            }
            "close" -> close(id, connection, args)
            else -> throw NativeCallError("UNIMPLEMENTED", "未知的 WebSocket 方法")
        }
    }

    private suspend fun connect(args: List<Any?>): Int {
        val address = args.firstOrNull().nativeString("url")
        val options = args.getOrNull(1)?.nativeObject("options").orEmpty()
        val deadline = options["timeoutMs"]?.nativeInt("timeoutMs", 1..Int.MAX_VALUE)?.toLong() ?: 20_000L
        if (!permits.tryAcquire()) nativeLimit("当前会话的 WebSocket 太多")
        val ready = CompletableDeferred<DefaultClientWebSocketSession>()
        val drained = CompletableDeferred<Unit>()
        val worker = scope.launch {
            try {
                http.webSocket(address, options) {
                    ready.complete(this)
                    // 收到关闭帧时保留缓冲，直到 next 交付积压的消息和关闭原因。
                    drained.await()
                }
            } catch (cancelled: CancellationException) {
                ready.cancel(cancelled)
                throw cancelled
            } catch (failure: Exception) {
                ready.completeExceptionally(failure)
            }
        }
        try {
            val socket = withTimeoutOrNull(deadline) { ready.await() }
                ?: throw NativeCallError("TIMEOUT", "WebSocket 握手超时")
            currentCoroutineContext().ensureActive()
            return synchronized(lifecycle) {
                if (closed) throw CancellationException("插件会话已关闭")
                ids.incrementAndGet().also { open[it] = Connection(socket, worker, drained) }
            }
        } catch (failure: Exception) {
            worker.cancel()
            permits.release()
            if (failure is NativeCallError || failure is CancellationException) throw failure
            throw NativeCallError("NETWORK", "WebSocket 握手失败", failure)
        }
    }

    private suspend fun next(id: Int, connection: Connection): NativeObject {
        val socket = connection.socket
        while (true) {
            val result = socket.incoming.receiveCatching()
            if (result.isClosed) {
                val failure = result.exceptionOrNull()
                if (failure != null) {
                    finish(id, connection, abort = true)
                    when (failure) {
                        is ChannelOverflowException -> nativeLimit("WebSocket 接收队列已满")
                        is FrameTooBigException -> nativeLimit("WebSocket 消息超过 8 MiB")
                        is CancellationException -> return closeEvent(null)
                        else -> throw NativeCallError("NETWORK", "WebSocket 连接中断", failure)
                    }
                }
                return try {
                    closeEvent(withTimeoutOrNull(CLOSE_WAIT_MS) { socket.closeReason.await() })
                } finally {
                    finish(id, connection)
                }
            }
            val frame = result.getOrThrow()
            if (frame.data.size > NATIVE_BYTES_LIMIT) {
                finish(id, connection, abort = true)
                nativeLimit("WebSocket 消息超过 8 MiB")
            }
            when (frame) {
                is Frame.Text -> return mapOf("type" to "message", "data" to frame.readText())
                is Frame.Binary -> return mapOf("type" to "message", "data" to frame.data)
                else -> Unit
            }
        }
    }

    private suspend fun close(id: Int, connection: Connection, args: List<Any?>): NativeObject {
        val code = args.getOrNull(1)?.nativeInt("code", 1000..4999) ?: 1000
        if (code in 1004..1006 || code in 1015..2999) nativeArgument("WebSocket 关闭码为保留值")
        val reason = args.getOrNull(2)?.nativeString("reason").orEmpty()
        if (reason.encodeToByteArray().size > 123) nativeArgument("关闭原因超过 123 字节")
        var confirmed = false
        return try {
            val closeReason = withTimeoutOrNull(CLOSE_WAIT_MS) {
                connection.socket.close(CloseReason(code.toShort(), reason))
                connection.socket.closeReason.await().also { confirmed = true }
            }
            closeEvent(closeReason)
        } finally {
            // 关闭原因随结果交付，SDK 因消息回调失败停止读取时也能归还额度。
            finish(id, connection, abort = !confirmed)
        }
    }

    private fun finish(id: Int, connection: Connection, abort: Boolean = false) {
        if (!open.remove(id, connection)) return
        if (abort) connection.worker.cancel() else connection.drained.complete(Unit)
        permits.release()
    }

    private fun closeEvent(reason: CloseReason?): NativeObject =
        mapOf("type" to "close", "code" to (reason?.code?.toInt() ?: 1006), "reason" to reason?.message.orEmpty())

    fun close() = synchronized(lifecycle) {
        closed = true
        open.values.forEach { it.worker.cancel() }
        open.clear()
    }

    private companion object {
        const val CLOSE_WAIT_MS = 5_000L
    }
}
