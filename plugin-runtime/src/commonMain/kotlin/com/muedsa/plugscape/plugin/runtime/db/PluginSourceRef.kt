package com.muedsa.plugscape.plugin.runtime.db

import com.muedsa.plugscape.core.NpmOrigin
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

private const val RELEASE_REF_PREFIX = "plugscape-release:"
private const val NPM_REF_PREFIX = "plugscape-npm:"

/** 结构化来源通过前缀存入现有 source_ref 列，旧标签和版本号仍可按原格式读取。 */
internal inline fun <reified T> encodeReleaseSource(value: T): String =
    RELEASE_REF_PREFIX + Json.encodeToString(value)

internal inline fun <reified T> decodeReleaseSource(value: String?): T? =
    decodeSourceRef(value, RELEASE_REF_PREFIX)

/** 保留 npm 元数据给出的版本号，仓库读取记录时用它还原 sourceRef。 */
@Serializable
internal data class NpmSourceRef(val origin: NpmOrigin, val version: String?)

internal fun encodeNpmSource(origin: NpmOrigin, version: String?): String =
    NPM_REF_PREFIX + Json.encodeToString(NpmSourceRef(origin, version))

internal fun decodeNpmSource(value: String?): NpmSourceRef? = decodeSourceRef(value, NPM_REF_PREFIX)

private inline fun <reified T> decodeSourceRef(value: String?, prefix: String): T? {
    if (value == null || !value.startsWith(prefix)) return null
    return runCatching { Json.decodeFromString<T>(value.removePrefix(prefix)) }.getOrNull()
}
