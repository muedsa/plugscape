package com.muedsa.plugscape.plugin.runtime

import com.muedsa.js.runtime.Engine
import com.muedsa.js.runtime.Interpreter
import com.muedsa.js.runtime.PromiseSupport
import com.muedsa.js.runtime.value.*
import com.muedsa.plugscape.core.httpOriginForLog
import com.muedsa.plugscape.core.logFailure
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlin.coroutines.EmptyCoroutineContext

internal const val NATIVE_BYTES_LIMIT = 8 * 1024 * 1024
internal const val NATIVE_ITEMS_LIMIT = 100_000
internal const val NATIVE_BATCH_LIMIT = 4096

internal class NativeCallError(val code: String, message: String, cause: Throwable? = null) : Exception(message, cause)

internal fun nativeArgument(message: String): Nothing = throw NativeCallError("INVALID_ARGUMENT", message)
internal fun nativeLimit(message: String): Nothing = throw NativeCallError("LIMIT_EXCEEDED", message)

internal interface PluginNativeServices {
    suspend fun call(method: String, args: List<Any?>): Any?
    fun close()
}

internal expect fun createPluginNativeServices(
    http: PluginHttpClient,
    scope: CoroutineScope,
    readAsset: suspend (String) -> ByteArray?,
): PluginNativeServices

/** 已发布的引擎和提供批量接口的新引擎共用同一组 SDK 调用。 */
internal expect object PluginBufferCopy {
    fun read(buffer: JSArrayBuffer, offset: Int, count: Int): ByteArray?
    fun write(buffer: JSArrayBuffer, source: ByteArray): Boolean
}

internal typealias NativeObject = Map<String, Any?>

@Suppress("UNCHECKED_CAST")
internal fun Any?.nativeObject(label: String): NativeObject =
    (this as? Map<String, Any?>) ?: nativeArgument("$label 必须是对象")

internal fun Any?.nativeList(label: String): List<Any?> =
    (this as? List<*>) ?: nativeArgument("$label 必须是数组")

/** 先限制请求的批次数量，再分配结果容器。各操作还会限制实际输出大小。 */
internal fun Any?.nativeBatch(): List<Any?> = nativeList("批次").also {
    if (it.size > NATIVE_BATCH_LIMIT) nativeLimit("单次批处理超过 $NATIVE_BATCH_LIMIT 项")
}

internal fun NativeObject.optionalBoolean(key: String, default: Boolean): Boolean = when (val value = this[key]) {
    null -> default
    is Boolean -> value
    else -> nativeArgument("$key 必须是布尔值")
}

internal fun Any?.nativeString(label: String): String =
    (this as? String) ?: nativeArgument("$label 必须是字符串")

internal fun Any?.nativeBytes(label: String): ByteArray =
    (this as? ByteArray) ?: nativeArgument("$label 必须是 Uint8Array")

internal fun Any?.nativeInt(label: String, range: IntRange): Int {
    val number = this as? Number ?: nativeArgument("$label 必须是整数")
    val value = number.toDouble()
    val int = value.toInt()
    if (int !in range || value != int.toDouble()) nativeArgument("$label 超出范围 $range")
    return int
}

/** JS 值只在事件循环中读写。后台任务接收快照，避免与可变 ArrayBuffer 和对象属性并发。 */
internal class PluginNativeBridge(
    private val engine: Engine,
    private val scope: CoroutineScope,
    private val http: PluginHttpClient,
    private val pluginId: String,
    readAsset: suspend (String) -> ByteArray?,
) {
    private val services = createPluginNativeServices(http, scope, readAsset)

    fun close() = services.close()

    suspend fun invoke(interpreter: Interpreter, method: String, payload: JSArray): JSValue {
        val args = try {
            JsValues(interpreter).read(payload).nativeList("参数")
        } catch (failure: NativeCallError) {
            return error(interpreter, failure.code, failure.message.orEmpty())
        }
        val promise = JSPromise(interpreter.intrinsics.promisePrototype)
        val (resolve, _) = PromiseSupport.createResolvingFunctions(interpreter, promise)
        scope.launch(http.activeCallTiming ?: EmptyCoroutineContext) {
            val result = try {
                // 单独包裹结果，DOM 字段或 Protobuf 字段可以使用与错误对象相同的名字。
                mapOf("value" to services.call(method, args))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: NativeCallError) {
                failure.cause?.let { cause ->
                    logFailure("Plugin/$pluginId", cause) {
                        val address = args.firstOrNull() as? String
                        val target = when {
                            address != null && method.startsWith("http.") -> {
                                val options = args.getOrNull(1) as? Map<*, *>
                                val verb = (options?.get("method") as? String)?.uppercase() ?: "GET"
                                "$verb ${httpOriginForLog(address)}"
                            }
                            address != null && method == "ws.connect" -> {
                                // 与 HTTP 诊断共用仅保留主机和端口的规则。
                                val scheme = if (address.startsWith("wss://", true)) "https" else "http"
                                httpOriginForLog("$scheme://${address.substringAfter("://")}")
                            }
                            else -> ""
                        }
                        "${"$method $target".trimEnd()} 失败，错误码 ${failure.code}"
                    }
                }
                errorFields(failure.code, failure.message.orEmpty())
            } catch (failure: Exception) {
                logFailure("Plugin/$pluginId", failure) { "原生方法 $method 执行失败" }
                errorFields("UNKNOWN", "原生方法执行失败")
            }
            engine.eventLoop.schedule(0) {
                val value = try {
                    JsValues(interpreter).write(result)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: NativeCallError) {
                    error(interpreter, failure.code, failure.message.orEmpty())
                } catch (failure: Exception) {
                    logFailure("Plugin/$pluginId", failure) { "无法向 JS 交付 $method 的结果" }
                    error(interpreter, "UNKNOWN", "无法读取宿主调用结果")
                }
                interpreter.callFunction(resolve, JSUndefined, listOf(value))
            }
        }
        return promise
    }

    suspend fun error(interpreter: Interpreter, code: String, message: String, permission: String? = null): JSValue =
        JsValues(interpreter).write(errorFields(code, message) + ("permission" to permission))

    private fun errorFields(code: String, message: String): NativeObject =
        mapOf("__error" to true, "code" to code, "message" to message)
}

private class JsValues(private val interpreter: Interpreter) {
    private val intrinsics get() = interpreter.intrinsics
    private var items = 0
    private var bytes = 0

    private fun valueBudget(depth: Int) {
        if (++items > NATIVE_ITEMS_LIMIT || depth > 32) nativeLimit("宿主参数或结果过大")
    }

    private fun byteBudget(count: Int) {
        if (count > NATIVE_BYTES_LIMIT - bytes) nativeLimit("宿主字节参数或结果超过 8 MiB")
        bytes += count
    }

    suspend fun read(value: JSValue, depth: Int = 0): Any? {
        valueBudget(depth)
        return when (value) {
            JSUndefined, JSNull -> null
            is JSString -> value.value.also { byteBudget(it.length) }
            is JSNumber -> value.value
            is JSBoolean -> value.value
            is JSTypedArray -> readBytes(value)
            is JSArray -> {
                if (value.lengthLong > NATIVE_ITEMS_LIMIT) nativeLimit("宿主数组过大")
                List(value.length) { index -> read(interpreter.getV(value, PropertyKey.Str(index.toString())), depth + 1) }
            }
            is JSObject -> buildMap {
                for (key in value.ownPropertyKeys()) {
                    if (key is PropertyKey.Str) put(key.value, read(interpreter.getV(value, key), depth + 1))
                }
            }
            else -> nativeArgument("宿主方法需要字符串、数字、对象、数组或 Uint8Array")
        }
    }

    private suspend fun readBytes(array: JSTypedArray): ByteArray {
        if (array.type != JSTypedArrayType.UINT8 || array.isDetached || array.isOutOfBounds) {
            nativeArgument("需要可用的 Uint8Array 视图")
        }
        val count = array.byteLength
        byteBudget(count)
        PluginBufferCopy.read(array.buffer, array.byteOffset, count)?.let { return it }
        val context = currentCoroutineContext()
        return ByteArray(count) { index ->
            if (index and 8191 == 0) context.ensureActive()
            (interpreter.getV(array, PropertyKey.Str(index.toString())) as JSNumber).value.toInt().toByte()
        }
    }

    suspend fun write(value: Any?, depth: Int = 0): JSValue {
        valueBudget(depth)
        return when (value) {
            null -> JSNull
            is String -> JSString(value.also { byteBudget(it.length) })
            is Boolean -> JSBoolean.getJsBoolean(value)
            is Number -> JSNumber(value.toDouble())
            is ByteArray -> writeBytes(value)
            is List<*> -> JSArray(prototype = intrinsics.arrayPrototype).also { array ->
                value.forEachIndexed { index, child -> array.setElement(index, write(child, depth + 1)) }
            }
            is Map<*, *> -> JSObject(prototype = intrinsics.objectPrototype).also { obj ->
                value.forEach { (key, child) ->
                    // 普通对象字段也要能由对象展开、Object.keys 和 JSON.stringify 读取。
                    obj.defineDataProperty(PropertyKey.Str(key as String), write(child, depth + 1), enumerable = true)
                }
            }
            else -> error("宿主返回不支持的类型")
        }
    }

    private suspend fun writeBytes(bytes: ByteArray): JSTypedArray {
        byteBudget(bytes.size)
        val buffer = JSArrayBuffer(prototype = intrinsics.arrayBufferPrototype, byteLength = bytes.size)
        val type = JSTypedArrayType.UINT8
        val array = JSTypedArray(intrinsics.typedArrayPrototypes.getValue(type), type, buffer, 0, bytes.size)
        if (!PluginBufferCopy.write(buffer, bytes)) {
            val context = currentCoroutineContext()
            for (index in bytes.indices) {
                if (index and 8191 == 0) context.ensureActive()
                interpreter.setTypedArrayElement(array, index, JSNumber((bytes[index].toInt() and 255).toDouble()))
            }
        }
        return array
    }
}
