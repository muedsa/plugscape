package com.muedsa.plugscape.plugin.runtime.db

import kotlinx.serialization.json.Json

private const val RELEASE_REF_PREFIX = "plugscape-release:"

/** 在旧 source_ref 列中保存结构化发布来源，有前缀的记录与旧标签或 npm 版本可同时读取。 */
internal inline fun <reified T> encodeReleaseSource(value: T): String =
    RELEASE_REF_PREFIX + Json.encodeToString(value)

internal inline fun <reified T> decodeReleaseSource(value: String?): T? {
    if (value == null || !value.startsWith(RELEASE_REF_PREFIX)) return null
    return runCatching { Json.decodeFromString<T>(value.removePrefix(RELEASE_REF_PREFIX)) }.getOrNull()
}
