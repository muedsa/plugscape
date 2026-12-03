package com.muedsa.plugscape.plugin.runtime

import co.touchlab.kermit.Logger
import com.muedsa.js.builtins.BuiltinHelpers
import com.muedsa.js.runtime.*
import com.muedsa.js.runtime.value.JSArray
import com.muedsa.js.runtime.value.JSPromise
import com.muedsa.js.runtime.value.JSString
import com.muedsa.js.runtime.value.JSUndefined
import com.muedsa.js.runtime.value.JSValue
import com.muedsa.plugscape.core.httpOriginForLog
import com.muedsa.plugscape.core.logFailure
import com.muedsa.plugscape.core.runCatchingCancellable
import com.muedsa.plugscape.plugin.api.PluginPermission
import com.muedsa.plugscape.plugin.runtime.storage.PluginDataStores
import io.ktor.client.plugins.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.serialization.json.*
import kotlin.coroutines.EmptyCoroutineContext

/**
 * 向 JS 引擎注入宿主桥 `__plugscape_call(method, payload)`。
 *
 * 存储、设置等入口使用 JSON 字符串，传入位置参数数组的原生调用直接交付 JS 值。
 * 错误以带 `__error` 和 `code` 的对象传输，由 SDK 转成 JS 异常。
 * 先校验清单权限，再发起 HTTP 请求或访问当前插件的存储仓库。
 */
class PluginSdkModule(
    private val engine: Engine,
    private val http: PluginHttpClient,
    private val scope: CoroutineScope,
    private val pluginId: String,
    private val data: PluginDataStores,
    private val settingDefaults: Map<String, String>,
    private val permissions: Set<PluginPermission>,
    private val logger: (level: String, message: String) -> Unit = { level, message ->
        val tag = "Plugscape/Plugin/$pluginId"
        when (level) {
            "debug" -> Logger.d(message, tag = tag)
            "warn" -> Logger.w(message, tag = tag)
            "error" -> Logger.e(message, tag = tag)
            else -> Logger.i(message, tag = tag)
        }
    },
    readAsset: suspend (String) -> ByteArray? = { null },
) : BuiltinModule {
    private val native = PluginNativeBridge(engine, scope, http, pluginId, readAsset)

    internal fun close() = native.close()

    override fun install(registry: BuiltinRegistry) {
        registry.defineGlobal(
            name = "__plugscape_call",
            value = BuiltinHelpers.method(registry.intrinsics, "__plugscape_call", 2) { interpreter, _, args ->
                val method = (args.getOrNull(0) as? JSString)?.value.orEmpty()
                val typed = args.getOrNull(1) as? JSArray
                val payload = (args.getOrNull(1) as? JSString)?.value ?: "{}"
                val required = requiredPermission(method)
                when {
                    required != null && required !in permissions -> {
                        val name = required.name.lowercase()
                        logFailure("Plugin/$pluginId") { "宿主方法 $method 被拒绝，清单缺少 $name 权限" }
                        val message = "清单未声明 $name 权限"
                        if (typed == null) JSString(error("PERMISSION_DENIED", message, permission = name))
                        else native.error(interpreter, "PERMISSION_DENIED", message, permission = name)
                    }

                    typed != null -> native.invoke(interpreter, method, typed)
                    method == "http.fetch" -> httpPromise(interpreter, payload)
                    else -> JSString(
                        runCatchingCancellable { dispatchSync(method, payload) }
                            .getOrElse { failure ->
                                logFailure("Plugin/$pluginId", failure) { "宿主方法 $method 执行失败" }
                                error("UNKNOWN", failure.message ?: "host bridge failure")
                            },
                    )
                }
            },
            writable = false,
            enumerable = false,
            configurable = false,
        )
    }

    private fun requiredPermission(method: String): PluginPermission? = when (method.substringBefore('.')) {
        "http", "cookies", "ws" -> PluginPermission.NETWORK
        "storage" -> PluginPermission.STORAGE
        "secrets" -> PluginPermission.SECRETS
        else -> null
    }

    private fun httpPromise(interpreter: Interpreter, payload: String): JSValue {
        val body = runCatching { Json.parseToJsonElement(payload).jsonObject }.getOrNull()
            ?: return JSString(error("PARSE", "http.fetch payload must be a JSON object"))
        val url = body["url"]?.jsonPrimitive?.contentOrNull
            ?: return JSString(error("PARSE", "http.fetch requires a url"))
        val init = body["init"] as? JsonObject ?: JsonObject(emptyMap())

        val promise = JSPromise(interpreter.intrinsics.promisePrototype)
        val (resolve, _) = PromiseSupport.createResolvingFunctions(interpreter, promise)

        // JS Promise 可能在独立事件循环中发起 HTTP。把请求发起时的计时归属带进会话协程。
        val timing = http.activeCallTiming
        scope.launch(timing ?: EmptyCoroutineContext) {
            val result = runCatchingCancellable { http.execute(url, init) }
            val value = result.getOrElse { failure ->
                val code = if (failure is HttpRequestTimeoutException) "TIMEOUT" else "NETWORK"
                // JS 桥只传错误码和简短提示，必须在 Kotlin 端保留传输层异常链。
                val method = (init["method"] as? JsonPrimitive)?.contentOrNull?.uppercase() ?: "GET"
                logFailure("Plugin/$pluginId", failure) {
                    "http.fetch $method ${httpOriginForLog(url)} 失败，错误码 $code"
                }
                error(code, failure.message ?: "network error")
            }
            // 回到事件循环结算，保证与解释器串行、并在结算后冲刷微任务。
            runCatchingCancellable {
                engine.eventLoop.schedule(0) {
                    interpreter.callFunction(resolve, JSUndefined, listOf(JSString(value)))
                }
            }.onFailure { failure ->
                logFailure("Plugin/$pluginId", failure) { "无法向 JS 交付 http.fetch 的结果" }
            }
        }

        return promise
    }

    private suspend fun dispatchSync(method: String, payload: String): String {
        val body = runCatching { Json.parseToJsonElement(payload).jsonObject }.getOrNull()
        val key = body?.get("key")?.jsonPrimitive?.contentOrNull.orEmpty()
        return when (method) {
            "storage.get" -> {
                val value = data.storage.read(pluginId)[key]
                buildJsonObject {
                    put("value", value?.let { Json.parseToJsonElement(it) } ?: JsonNull)
                }.toString()
            }

            "storage.set" -> {
                val value = body?.get("value")?.toString() ?: "null"
                data.storage.update(pluginId) { it + (key to value) }
                "null"
            }

            "storage.delete" -> {
                data.storage.update(pluginId) { it - key }
                "null"
            }

            "storage.keys" -> {
                val keys = data.storage.read(pluginId).keys
                buildJsonObject { putJsonArray("keys") { keys.forEach { add(JsonPrimitive(it)) } } }.toString()
            }

            "settings.get" -> {
                val value = settingDefaults[key]?.let { default -> data.settings.read(pluginId)[key] ?: default }
                buildJsonObject { put("value", value) }.toString()
            }

            "secrets.get" -> {
                val value = data.secrets.read(pluginId)[key]
                buildJsonObject { put("value", value) }.toString()
            }

            "secrets.set" -> {
                val value = body?.get("value")?.jsonPrimitive?.contentOrNull.orEmpty()
                data.secrets.update(pluginId) { it + (key to value) }
                "null"
            }

            "secrets.delete" -> {
                data.secrets.update(pluginId) { it - key }
                "null"
            }

            "log.write" -> {
                val level = body?.get("level")?.jsonPrimitive?.contentOrNull ?: "info"
                val message = body?.get("message")?.jsonPrimitive?.contentOrNull.orEmpty()
                logger(level, message)
                "null"
            }

            "ws.connect", "ws.send", "ws.close" ->
                error("UNIMPLEMENTED", "websocket is not implemented yet")

            else -> error("UNIMPLEMENTED", "host does not implement '$method'")
        }
    }

    private fun error(code: String, message: String, permission: String? = null): String = buildJsonObject {
        put("__error", true)
        put("code", code)
        put("message", message)
        permission?.let { put("permission", it) }
    }.toString()
}
