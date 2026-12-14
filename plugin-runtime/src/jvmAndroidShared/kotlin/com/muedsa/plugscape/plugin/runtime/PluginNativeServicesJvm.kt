package com.muedsa.plugscape.plugin.runtime

import com.muedsa.js.runtime.value.JSArrayBuffer
import com.muedsa.plugscape.plugin.runtime.storage.PluginCookiesStorage
import io.ktor.client.plugins.HttpRequestTimeoutException
import io.ktor.client.plugins.cookies.matches
import io.ktor.http.Cookie
import io.ktor.http.CookieEncoding
import io.ktor.http.Url
import io.ktor.http.parseServerSetCookieHeader
import io.ktor.http.renderCookieHeader
import io.ktor.util.date.GMTDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.*
import java.io.IOException

internal actual fun createPluginNativeServices(
    http: PluginHttpClient,
    scope: CoroutineScope,
    readAsset: suspend (String) -> ByteArray?,
): PluginNativeServices = NativeServices(http, scope, readAsset)

/** 只探测引擎公开的批量 API，已发布版本继续走公开的 TypedArray 路径。 */
internal actual object PluginBufferCopy {
    private val read = runCatching { JSArrayBuffer::class.java.getMethod("copyBytes", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType) }.getOrNull()
    private val write = runCatching { JSArrayBuffer::class.java.getMethod("writeBytes", Int::class.javaPrimitiveType, ByteArray::class.java) }.getOrNull()

    actual fun read(buffer: JSArrayBuffer, offset: Int, count: Int): ByteArray? = read?.invoke(buffer, offset, count) as? ByteArray

    actual fun write(buffer: JSArrayBuffer, source: ByteArray): Boolean {
        val method = write ?: return false
        method.invoke(buffer, 0, source)
        return true
    }
}

private class NativeServices(
    private val http: PluginHttpClient,
    scope: CoroutineScope,
    private val readAsset: suspend (String) -> ByteArray?,
) : PluginNativeServices {
    private val dom = NativeDom()
    private val protobuf = NativeProtobuf()
    private val sockets = NativeSockets(http, scope)

    override fun close() = sockets.close()

    override suspend fun call(method: String, args: List<Any?>): Any? = try {
        val operation = method.substringAfter('.')
        when (method.substringBefore('.')) {
            "crypto" -> NativeCrypto.call(operation, args)
            "bytes", "codec", "compression" -> NativeBinary.call(method, args)
            "dom" -> dom.call(operation, args)
            "protobuf" -> protobuf.call(operation, args)
            "ws" -> sockets.call(operation, args)
            "cookies" -> cookie(operation, args)
            "http" -> request(operation, args)
            "assets" -> {
                if (operation != "readBytes") unknown()
                readAsset(args.firstOrNull().nativeString("relativePath"))
                    ?: throw NativeCallError("NOT_FOUND", "插件资源不存在")
            }
            else -> unknown()
        }
    } catch (error: HttpRequestTimeoutException) {
        throw NativeCallError("TIMEOUT", "HTTP 请求超时", error)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: ResponseBodyTooLarge) {
        throw NativeCallError("PARSE", "response body exceeds $NATIVE_BYTES_LIMIT bytes")
    } catch (_: SerializationException) {
        throw NativeCallError("PARSE", "response is not valid JSON")
    } catch (error: IOException) {
        if (method.startsWith("http.") || method.startsWith("ws.")) {
            throw NativeCallError("NETWORK", "网络请求失败", error)
        }
        throw error
    } catch (_: IllegalArgumentException) {
        nativeArgument("宿主调用参数无效")
    }

    private suspend fun request(operation: String, args: List<Any?>): NativeObject {
        val url = args.firstOrNull().nativeString("url")
        checkedUrl(url)
        val options = args.getOrNull(1)?.nativeObject("options").orEmpty()
        return when (operation) {
            "fetch" -> http.fetch(url, options) { response ->
                val field = when (options["responseType"]) {
                    "bytes" -> "bytes" to response.body
                    "json" -> "json" to Json.parseToJsonElement(response.text(options)).nativeValue()
                    null, "text" -> "text" to response.text(options)
                    else -> nativeArgument("未知的 HTTP 响应类型")
                }
                response.metadata() + field
            }
            "fetchDom" -> {
                val parseAny = when (args.getOrNull(4)) {
                    null, "success" -> false
                    "any" -> true
                    else -> nativeArgument("parseOn 应为 success 或 any")
                }
                val response = http.fetch(url, options) { it }
                val queries = args.getOrNull(3)
                val parser = args.getOrNull(2)?.nativeObject("parser").orEmpty()
                val value = if (response.body.isNotEmpty() && (parseAny || response.status in 200..299)) {
                    val charset = if (parser["charset"] == null && options["charset"] != null) parser + ("charset" to options["charset"]) else parser
                    dom.fromResponse(response.body, charset, response.finalUrl, response.headerEncoding(), queries)
                } else null
                response.metadata() + ((if (queries == null) "document" else "data") to value)
            }
            else -> unknown()
        }
    }

    private fun NativeResponse.text(options: NativeObject): String =
        NativeBinary.decodeResponse(body, options["charset"], headerEncoding())

    private fun JsonElement.nativeValue(depth: Int = 0): Any? {
        if (depth > 32) nativeLimit("HTTP JSON 嵌套过深")
        return when (this) {
            JsonNull -> null
            is JsonObject -> mapValues { it.value.nativeValue(depth + 1) }
            is JsonArray -> map { it.nativeValue(depth + 1) }
            is JsonPrimitive -> if (isString) content else booleanOrNull ?: numberValue()
        }
    }

    private fun JsonPrimitive.numberValue(): Double {
        // JsonElement 可以表示未加引号的字面量。HTTP 的 json 模式只接受 JSON 数字语法。
        if (!jsonNumber.matches(content)) throw SerializationException("Invalid JSON number")
        return double
    }

    private suspend fun cookie(operation: String, args: List<Any?>): Any? {
        val jar = http.cookies as? PluginCookiesStorage
            ?: throw NativeCallError("CAPABILITY_MISSING", "当前会话未连接持久化 Cookie 仓库")
        if (operation == "clear") return jar.clearForPlugin()
        val url = checkedUrl(args.firstOrNull().nativeString("url"))
        return when (operation) {
            "list" -> jar.listForPlugin(url)
            "get" -> jar.listForPlugin(url, args.getOrNull(1).nativeString("name")).firstOrNull()
            "header" -> jar.get(url).takeIf { it.isNotEmpty() }?.joinToString("; ", transform = ::renderCookieHeader)
            "set" -> {
                val cookie = cookieValue(args.getOrNull(1))
                if (!cookie.name.matches(cookieName) || cookie.value.any { it == ';' || it == '\r' || it == '\n' || it == '\u0000' }) {
                    nativeArgument("Cookie 名称或值无效")
                }
                if (cookie.path != null && !cookie.path!!.startsWith('/')) nativeArgument("Cookie 路径应以 / 开头")
                val scopedDomain = cookie.domain?.trimStart('.') ?: url.host
                if (!cookie.copy(domain = scopedDomain.lowercase(), path = "/").matches(url)) {
                    nativeArgument("Cookie 域名或安全属性与 URL 不匹配")
                }
                jar.addCookie(url, cookie)
                null
            }
            "remove" -> {
                val filter = args.getOrNull(1).nativeObject("filter")
                jar.removeForPlugin(url, filter["name"].nativeString("name"), filter["domain"]?.nativeString("domain"), filter["path"]?.nativeString("path"))
            }
            else -> unknown()
        }
    }

    private fun cookieValue(input: Any?): Cookie {
        if (input is String) return runCatching { parseServerSetCookieHeader(input) }
            .getOrElse { nativeArgument("Set-Cookie 格式无效") }
        val fields = input.nativeObject("cookie")
        val expires = fields["expiresAt"]?.let {
            val number = (it as? Number)?.toDouble() ?: nativeArgument("expiresAt 必须为 Unix 毫秒")
            val value = number.toLong()
            if (value.toDouble() != number || value !in -8_640_000_000_000_000L..8_640_000_000_000_000L) {
                nativeArgument("expiresAt 超出时间范围")
            }
            GMTDate(value)
        }
        return Cookie(
            name = fields["name"].nativeString("name"), value = fields["value"].nativeString("value"),
            encoding = CookieEncoding.RAW,
            domain = fields["domain"]?.nativeString("domain"), path = fields["path"]?.nativeString("path"),
            secure = fields["secure"] == true, httpOnly = fields["httpOnly"] == true, expires = expires,
        )
    }

    private fun checkedUrl(address: String): Url {
        if (!address.startsWith("https://", true) && !address.startsWith("http://", true)) nativeArgument("需要 HTTP 或 HTTPS 地址")
        return Url(address).also { if (it.host.isBlank()) nativeArgument("HTTP 地址缺少主机") }
    }

    private fun unknown(): Nothing = throw NativeCallError("UNIMPLEMENTED", "宿主方法未实现")

    private companion object {
        val cookieName = Regex("[!#$%&'*+.^_\u0060|~0-9A-Za-z-]+")
        val jsonNumber = Regex("-?(?:0|[1-9][0-9]*)(?:\\.[0-9]+)?(?:[eE][+-]?[0-9]+)?")
    }
}
