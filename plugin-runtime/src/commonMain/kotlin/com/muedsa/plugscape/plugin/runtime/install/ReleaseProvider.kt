package com.muedsa.plugscape.plugin.runtime.install

import com.muedsa.plugscape.core.PluginRelease
import com.muedsa.plugscape.core.ReleaseAsset
import com.muedsa.plugscape.core.ReleaseAssetRef
import com.muedsa.plugscape.core.ReleasePage
import com.muedsa.plugscape.core.ReleaseProviderInfo
import com.muedsa.plugscape.core.ReleaseRef
import com.muedsa.plugscape.core.ReleaseRepositoryRef
import com.muedsa.plugscape.core.httpOriginForLog
import com.muedsa.plugscape.core.logFailure
import com.muedsa.plugscape.core.runCatchingCancellable
import com.muedsa.plugscape.plugin.runtime.AcceleratorSettings
import com.muedsa.plugscape.plugin.runtime.DownloadKind
import com.muedsa.plugscape.plugin.runtime.DownloadUrlResolver
import com.muedsa.plugscape.plugin.runtime.readBoundedBody
import io.ktor.client.HttpClient
import io.ktor.client.plugins.timeout
import io.ktor.client.request.accept
import io.ktor.client.request.prepareGet
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

internal data class ReleaseAssetDownload(
    val asset: ReleaseAsset,
    val url: String,
    val sha256: String?,
    val kind: DownloadKind,
)

/** 发行版和附件标识由适配器解释，安装器及界面无需了解平台接口或下载地址格式。 */
internal interface ReleaseProvider {
    val info: ReleaseProviderInfo

    fun parseRepository(input: String): ReleaseRepositoryRef?

    suspend fun listReleases(repository: ReleaseRepositoryRef, cursor: String?): ReleasePage

    suspend fun listAssets(release: ReleaseRef): List<ReleaseAssetDownload>
}

/** GitHub 和 Gitee 公开 API 的字段结构相近，共用解析逻辑，分别使用各自的附件端点。 */
internal class PublicReleaseProvider(
    override val info: ReleaseProviderInfo,
    private val webHost: String,
    private val repositoryApiBase: String,
    private val assetEndpoint: String,
    private val apiKind: DownloadKind,
    private val downloadKind: DownloadKind,
    private val api: ReleaseApiClient,
) : ReleaseProvider {

    override fun parseRepository(input: String): ReleaseRepositoryRef? {
        val value = input.trim().trimEnd('/')
        val prefix = listOf("https://$webHost/", "https://www.$webHost/")
            .firstOrNull { value.startsWith(it, ignoreCase = true) }
        val key = (if (prefix == null) value else value.substring(prefix.length)).removeSuffix(".git")
        if (!isRepositoryKey(key)) return null
        return ReleaseRepositoryRef(info.id, key, "https://$webHost/$key")
    }

    override suspend fun listReleases(repository: ReleaseRepositoryRef, cursor: String?): ReleasePage {
        val page = cursor?.toIntOrNull() ?: 1
        val response = api.getPage(releaseEndpoint(repository), page, apiKind, ReleaseItem.serializer())
        return ReleasePage(
            releases = response.items.filterNot { it.draft == true }.map { item ->
                PluginRelease(
                    ref = ReleaseRef(repository, item.id.toString(), item.tag),
                    title = item.title,
                    preRelease = item.preRelease == true,
                    // Gitee 在这里混入源码 ZIP，详情选择始终会再查独立附件接口。
                    hasZipAssets = item.assets?.any(::isZipAsset),
                )
            },
            nextCursor = response.nextPage?.toString(),
        )
    }

    override suspend fun listAssets(release: ReleaseRef): List<ReleaseAssetDownload> {
        require(release.key.toLongOrNull()?.let { it > 0 } == true) { "发行版标识无效" }
        val endpoint = "${releaseEndpoint(release.repository)}/${release.key}/$assetEndpoint"
        val assets = mutableMapOf<String, ReleaseAssetDownload>()
        val seen = mutableSetOf<Long>()
        var page: Int? = 1
        while (page != null) {
            val response = api.getPage(endpoint, page, apiKind, AssetItem.serializer())
            var advanced = false
            for (item in response.items) {
                if (item.id == null || !seen.add(item.id)) continue
                advanced = true
                if (!isZipAsset(item)) continue
                val key = item.id.toString()
                assets[key] = ReleaseAssetDownload(
                    asset = ReleaseAsset(ReleaseAssetRef(release, key, item.name), item.size),
                    url = item.downloadUrl,
                    sha256 = item.digest?.takeIf { it.startsWith("sha256:", ignoreCase = true) }?.substringAfter(':'),
                    kind = downloadKind,
                )
            }
            // 第二页可能重复第一页，尤其是代理没有保留查询参数时。
            page = response.nextPage.takeIf { advanced }
        }
        return assets.values.toList()
    }

    private fun releaseEndpoint(repository: ReleaseRepositoryRef): String {
        require(repository.providerId == info.id && isRepositoryKey(repository.key)) { "仓库标识无效" }
        return "$repositoryApiBase/${repository.key}/releases"
    }

    private fun isRepositoryKey(key: String): Boolean =
        REPOSITORY_KEY.matches(key) && key.split('/').none { it == "." || it == ".." }

    private fun isZipAsset(item: AssetItem): Boolean = item.name.endsWith(".zip", ignoreCase = true) &&
        (item.state == null || item.state == "uploaded") &&
        item.downloadUrl.startsWith("https://$webHost/", ignoreCase = true) &&
        "/releases/download/" in item.downloadUrl.substringBefore('?')

    private companion object {
        val REPOSITORY_KEY = Regex("""[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+""")
    }
}

@Serializable
internal data class ReleaseItem(
    val id: Long,
    @SerialName("tag_name") val tag: String,
    @SerialName("name") val title: String? = null,
    @SerialName("prerelease") val preRelease: Boolean? = null,
    val draft: Boolean? = null,
    val assets: List<AssetItem>? = null,
    val body: String? = null,
)

@Serializable
internal data class AssetItem(
    val id: Long? = null,
    val name: String,
    @SerialName("browser_download_url") val downloadUrl: String,
    val size: Long? = null,
    val digest: String? = null,
    val state: String? = null,
)

internal data class ReleaseApiPage<T>(val items: List<T>, val nextPage: Int?)

internal class ReleaseApiClient(
    private val client: HttpClient,
    private val settings: () -> AcceleratorSettings,
) {

    private val json = Json { ignoreUnknownKeys = true }

    suspend fun <T> getPage(
        endpoint: String,
        page: Int,
        kind: DownloadKind,
        serializer: KSerializer<T>,
    ): ReleaseApiPage<T> {
        val url = "$endpoint?page=$page&per_page=$PAGE_SIZE"
        val resolved = DownloadUrlResolver(settings()).resolve(url, kind)
        val first = runCatchingCancellable { requestPage(resolved.primary, page, serializer) }
        if (first.isSuccess || resolved.fallback == null) return first.getOrThrow()

        // 代理的 HTML 错误页也可能返回 HTTP 200。仅在解析出有效 API 数据后使用结果。
        logFailure("PluginRelease", first.exceptionOrNull()) { "GitHub API 代理请求失败，尝试直连" }
        return requestPage(resolved.fallback, page, serializer)
    }

    private suspend fun <T> requestPage(url: String, page: Int, serializer: KSerializer<T>): ReleaseApiPage<T> =
        try {
            client.prepareGet(url) {
                accept(ContentType.Application.Json)
                timeout { requestTimeoutMillis = 15_000 }
            }.execute { response ->
                val status = response.status.value
                if (status !in 200..299) {
                    logFailure("PluginRelease") { "查询发布附件失败，目标 ${httpOriginForLog(url)}，HTTP $status" }
                    throw InstallException(InstallErrorCode.IO, "查询发行版失败（HTTP $status）")
                }
                val body = response.readBoundedBody(MAX_METADATA_BYTES).decodeToString()
                val items = json.decodeFromString(ListSerializer(serializer), body)
                val hasNext = response.headers["total_page"]?.toIntOrNull()?.let { page < it }
                    ?: response.headers[HttpHeaders.Link]?.let { NEXT_LINK.containsMatchIn(it) }
                    // 部分代理不保留分页头。满页时额外查询一页即可确认是否结束。
                    ?: (items.size >= PAGE_SIZE)
                ReleaseApiPage(items, (page + 1).takeIf { hasNext })
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            if (error is InstallException) throw error
            logFailure("PluginRelease", error) { "查询发布附件元数据失败，目标 ${httpOriginForLog(url)}" }
            throw InstallException(InstallErrorCode.IO, "无法读取发行版或附件列表，请检查网络后重试", error)
        }

    private companion object {
        const val PAGE_SIZE = 30
        const val MAX_METADATA_BYTES = 4L * 1024 * 1024
        val NEXT_LINK = Regex("""\brel\s*=\s*["']?next\b""")
    }
}
