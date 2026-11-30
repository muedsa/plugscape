package com.muedsa.plugscape.plugin.runtime.db

import com.muedsa.plugscape.plugin.runtime.storage.PluginDataProtection
import kotlinx.serialization.json.Json

/** 封面头可能含 Cookie 或令牌，随记录保存时复用宿主的凭据保护。 */
internal fun PluginDataProtection?.encodeImageHeaders(sourceId: String, headers: Map<String, String>): ByteArray? =
    this?.takeIf { headers.isNotEmpty() }?.protect(sourceId, Json.encodeToString(headers).encodeToByteArray())

internal fun PluginDataProtection?.decodeImageHeaders(sourceId: String, bytes: ByteArray?): Map<String, String> {
    if (this == null || bytes == null) return emptyMap()
    // 恢复异机备份等情况下可能没有原密钥，仍可读出记录和图片 URL。
    return runCatching { Json.decodeFromString<Map<String, String>>(unprotect(sourceId, bytes).decodeToString()) }
        .getOrDefault(emptyMap())
}
