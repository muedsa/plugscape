package com.muedsa.plugscape.input

import com.muedsa.plugscape.ui.components.PhoneInputField
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.engine.connector
import io.ktor.server.engine.embeddedServer
import io.ktor.server.response.header
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import io.ktor.server.websocket.WebSockets
import io.ktor.server.websocket.webSocket
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.net.Inet4Address
import java.util.UUID

internal const val MAX_PHONE_TEXT_LENGTH = 8192

/** 同一条扫码链接为当前 App 会话服务，网页连接随 TV 切换输入焦点。 */
internal suspend fun serveLanPhoneInput(
    lanAddress: Inet4Address,
    fields: StateFlow<PhoneInputField?>,
    onInput: suspend (Long, String) -> Unit,
    onReady: (String) -> Unit,
) {
    val qrHost = requireNotNull(lanAddress.hostAddress)
    val path = "/" + UUID.randomUUID().toString().replace("-", "")
    val server = embeddedServer(
        factory = CIO,
        configure = {
            // 监听 IPv4 通配地址，扫码链接仍公布 TV 的局域网地址和本次随机端口。
            connector {
                host = "0.0.0.0"
                port = 0
            }
            connectionIdleTimeoutSeconds = 30
        },
    ) {
        install(WebSockets) {
            pingPeriodMillis = 15_000
            maxFrameSize = 64 * 1024L
        }
        routing {
            get(path) {
                call.response.header(HttpHeaders.CacheControl, "no-store")
                call.respondText(phoneTextInputPage, ContentType.Text.Html)
            }
            webSocket("$path/input") {
                val reportFocus = launch {
                    // 连接或换焦点时发初始值。逐键回发同一输入框的内容会覆盖手机随后输入的字符。
                    fields.distinctUntilChangedBy { it?.id }.collect { field ->
                        val payload = buildJsonObject {
                            put("field", field?.let(::encodeField) ?: JsonNull)
                        }
                        send(Frame.Text(payload.toString()))
                    }
                }
                try {
                    for (frame in incoming) {
                        val payload = (frame as? Frame.Text)?.readText() ?: continue
                        val edit = runCatching { Json.parseToJsonElement(payload) as? JsonObject }.getOrNull() ?: continue
                        val id = (edit["id"] as? JsonPrimitive)?.longOrNull ?: continue
                        val value = (edit["value"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: continue
                        if (value.length <= MAX_PHONE_TEXT_LENGTH && fields.value?.id == id) onInput(id, value)
                    }
                } finally {
                    reportFocus.cancel()
                }
            }
        }
    }
    try {
        server.startSuspend()
        val port = server.engine.resolvedConnectors().single().port
        onReady("http://$qrHost:$port$path")
        awaitCancellation()
    } finally {
        // Activity 后台、宿主销毁或用户断开时，关闭 WebSocket 和监听端口。
        withContext(NonCancellable) { server.stopSuspend(gracePeriodMillis = 0, timeoutMillis = 1000) }
    }
}

private fun encodeField(field: PhoneInputField): JsonObject = buildJsonObject {
    put("id", field.id)
    put("label", field.label)
    put("value", field.value)
    put("singleLine", field.singleLine)
    put("inputMode", field.inputMode)
}
