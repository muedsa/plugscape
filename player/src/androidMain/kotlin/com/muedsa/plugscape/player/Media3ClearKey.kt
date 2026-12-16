package com.muedsa.plugscape.player

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.drm.DefaultDrmSessionManager
import androidx.media3.exoplayer.drm.ExoMediaDrm
import androidx.media3.exoplayer.drm.FrameworkMediaDrm
import androidx.media3.exoplayer.drm.MediaDrmCallback
import androidx.media3.exoplayer.drm.MediaDrmCallbackException
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import com.muedsa.plugscape.plugin.api.ClearKeyDrm
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.io.IOException
import java.util.UUID
import kotlin.io.encoding.Base64

/** 每个媒体源各自创建，主视频、独立音轨和切换后的新地址不能共享已绑定的 KID。 */
@OptIn(UnstableApi::class)
internal fun ClearKeyDrm.sessionManager(): DefaultDrmSessionManager =
    DefaultDrmSessionManager.Builder()
        .setUuidAndExoMediaDrmProvider(C.CLEARKEY_UUID, FrameworkMediaDrm.DEFAULT_PROVIDER)
        // 同一清单的不同轨道或轮换密钥可能分别触发请求。
        .setMultiSession(true)
        // 只在内存中匹配，缺少密钥时重试不会改变结果。
        .setLoadErrorHandlingPolicy(DefaultLoadErrorHandlingPolicy(0))
        .build(LocalClearKeyCallback(ClearKeyResponses(this)))

@OptIn(UnstableApi::class)
private class LocalClearKeyCallback(private val responses: ClearKeyResponses) : MediaDrmCallback {
    override fun executeKeyRequest(uuid: UUID, request: ExoMediaDrm.KeyRequest): MediaDrmCallback.Response {
        if (uuid != C.CLEARKEY_UUID) fail(ClearKeyRequestException("仅支持本地 ClearKey 请求"))
        return try {
            // 不使用请求中的授权 URL，也不将密钥放入 MediaItem 或网络请求。
            MediaDrmCallback.Response(responses.answer(request.data))
        } catch (error: ClearKeyRequestException) {
            fail(error)
        }
    }

    override fun executeProvisionRequest(uuid: UUID, request: ExoMediaDrm.ProvisionRequest): MediaDrmCallback.Response =
        fail(ClearKeyRequestException("本地 ClearKey 不支持设备预配"))

    private fun fail(error: ClearKeyRequestException): Nothing =
        throw MediaDrmCallbackException(DataSpec(Uri.EMPTY), Uri.EMPTY, emptyMap(), 0, error)
}

internal class ClearKeyRequestException(message: String) : IOException(message)

/** MediaDrm 请求和非分片 MP4 的 tenc 共用同一套匹配规则。每个播放源单独绑定匿名密钥。 */
internal class ClearKeyLookup(drm: ClearKeyDrm) {
    private val keys = drm.keys.associateBy { it.kid?.lowercase() }
    private var boundId: String? = null

    // 各 DRM 会话可能并发请求。批量请求必须整体检查，不能在发现第二个 KID 前就绑定第一个。
    @Synchronized
    fun keyFor(id: String, multipleIds: Boolean = false): ByteArray {
        val anonymous = keys[null]
        if (anonymous != null) {
            if (multipleIds || (boundId != null && boundId != id)) {
                throw ClearKeyRequestException("媒体使用多个 KID，请为每把 ClearKey 指定 kid")
            }
            boundId = id
        }
        val entry = anonymous ?: keys[id]
            ?: throw ClearKeyRequestException("找不到与媒体 KID 匹配的 ClearKey 密钥")
        return entry.key.hexToByteArray()
    }
}

/** Media3 已负责旧版 Android 的 Base64 差异。这里统一按 ClearKey 的无填充 Base64URL 生成 JWK。 */
internal class ClearKeyResponses(drm: ClearKeyDrm) {
    private val codec = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT_OPTIONAL)
    private val keys = ClearKeyLookup(drm)

    fun answer(request: ByteArray): ByteArray {
        val ids = requestedIds(request)
        return buildJsonObject {
            put("type", "temporary")
            putJsonArray("keys") {
                for (id in ids) {
                    val key = keys.keyFor(id, multipleIds = ids.size > 1)
                    addJsonObject {
                        put("kty", "oct")
                        put("kid", codec.encode(id.hexToByteArray()))
                        put("k", codec.encode(key))
                    }
                }
            }
        }.toString().encodeToByteArray()
    }

    private fun requestedIds(request: ByteArray): Set<String> {
        try {
            val json = Json.parseToJsonElement(request.decodeToString()) as? JsonObject
            val kids = json?.get("kids") as? JsonArray
            require(!kids.isNullOrEmpty())
            return kids.mapTo(linkedSetOf()) { value ->
                require(value is JsonPrimitive && value.isString)
                val bytes = codec.decode(value.content)
                require(bytes.size == 16)
                bytes.toHexString()
            }
        } catch (_: IllegalArgumentException) {
            // JSON 和 Base64 解析异常可能携带原文，不传递给播放器日志。
            throw ClearKeyRequestException("无法从 ClearKey 请求读取有效的 KID")
        }
    }
}
