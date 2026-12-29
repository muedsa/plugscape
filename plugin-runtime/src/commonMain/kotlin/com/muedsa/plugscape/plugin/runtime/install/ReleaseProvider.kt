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
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.Url
import io.ktor.http.decodeURLPart
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import okio.IOException

internal data class ReleaseAssetDownload(
    val asset: ReleaseAsset,
    val url: String,
    val digest: String?,
    val kind: DownloadKind,
    val metadataFromProxy: Boolean = false,
) {
    /** 只解析选中的附件。不能把损坏的摘要当作平台未提供摘要，转到用户确认后跳过校验。 */
    fun expectedSha256(): String? {
        val value = digest ?: return null
        return SHA256.matchEntire(value)?.groupValues?.get(1)
            ?: throw InstallException(InstallErrorCode.HASH_MISMATCH, "发布附件 SHA-256 摘要格式无效")
    }

    private companion object {
        val SHA256 = Regex("sha256:([0-9a-f]{64})", RegexOption.IGNORE_CASE)
    }
}

/** 发行版和附件标识由适配器解释，安装器及界面无需了解平台接口或下载地址格式。 */
internal interface ReleaseProvider {
    val info: ReleaseProviderInfo

    fun parseRepository(input: String): ReleaseRepositoryRef?

    suspend fun listReleases(repository: ReleaseRepositoryRef, cursor: String?): ReleasePage

    suspend fun listAssets(release: ReleaseRef): List<ReleaseAssetDownload>

    /** 列表仅用于选取候选。安装时重新从平台确认发行版与附件的对应关系。 */
    suspend fun resolveAsset(
        asset: ReleaseAssetRef,
        updating: Boolean,
        resolver: DownloadUrlResolver,
    ): ReleaseAssetDownload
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
        val endpoint = "${releaseEndpoint(release)}/$assetEndpoint"
        val assets = mutableListOf<ReleaseAssetDownload>()
        val seen = mutableSetOf<Long>()
        var page: Int? = 1
        while (page != null) {
            val response = api.getPage(endpoint, page, apiKind, AssetItem.serializer())
            var advanced = false
            for (item in response.items) {
                if (item.id == null || !seen.add(item.id)) continue
                advanced = true
                if (!isZipAsset(item)) continue
                assets += item.download(release)
            }
            // 第二页可能重复第一页，尤其是代理没有保留查询参数时。
            page = response.nextPage.takeIf { advanced }
        }
        return assets
    }

    override suspend fun resolveAsset(
        asset: ReleaseAssetRef,
        updating: Boolean,
        resolver: DownloadUrlResolver,
    ): ReleaseAssetDownload {
        if (asset.key.toLongOrNull()?.let { it > 0 } != true) {
            throw InstallException(InstallErrorCode.INVALID_PACKAGE, "附件标识无效，请重新查询后选择")
        }
        val download = if (apiKind == DownloadKind.GITHUB_API) {
            resolveGitHubAsset(asset, updating, resolver)
        } else {
            // Gitee 的发行版详情混有源码归档，沿用直连的独立附件接口及其分页逻辑。
            listAssets(asset.release).singleOrNull { it.asset.ref == asset }
        }
        if (download == null || !matchesDownloadUrl(download.url, asset)) {
            throw InstallException(InstallErrorCode.INVALID_PACKAGE, "发布附件已变更或地址与所选仓库不符，请重新查询后选择")
        }
        return download
    }

    /** 单个 GitHub Release 的详情同时包含标签和上传附件，不复用候选列表返回的 URL 或摘要。 */
    private suspend fun resolveGitHubAsset(
        asset: ReleaseAssetRef,
        updating: Boolean,
        resolver: DownloadUrlResolver,
    ): ReleaseAssetDownload? {
        val release = asset.release
        val endpoint = releaseEndpoint(release)
        var fromProxy = false
        val item = try {
            api.getRelease(endpoint)
        } catch (failure: InstallException) {
            // 官方明确拒绝、找不到发行版或响应不合法时不能靠代理覆盖结论。
            val route = resolver.resolve(endpoint, apiKind)
            if (!route.accelerated || failure.code != InstallErrorCode.IO) throw failure
            logFailure("PluginRelease", failure) { "无法直连 GitHub 核对发行版，尝试代理并要求用户确认" }
            fromProxy = true
            api.getRelease(route.primary)
        }
        if (item.id.toString() != release.key || item.tag != release.tag || item.draft == true ||
            (updating && item.preRelease == true)
        ) {
            throw InstallException(InstallErrorCode.UPDATE_TARGET_MISMATCH, "发行版信息已变更，请重新查询后选择")
        }
        return item.assets.orEmpty().singleOrNull { it.id?.toString() == asset.key }
            ?.takeIf { it.name == asset.name && it.state == "uploaded" && isZipAsset(it) }
            ?.download(release, fromProxy)
    }

    private fun AssetItem.download(release: ReleaseRef, fromProxy: Boolean = false) = ReleaseAssetDownload(
        asset = ReleaseAsset(ReleaseAssetRef(release, id.toString(), name), size),
        url = downloadUrl,
        digest = digest,
        kind = downloadKind,
        metadataFromProxy = fromProxy,
    )

    /** 分开解码标签和文件名，保留标签中的斜线和文件名中的加号，拒绝跨仓库、错标签及路径跳转。 */
    private fun matchesDownloadUrl(url: String, asset: ReleaseAssetRef): Boolean {
        val release = asset.release
        val prefix = "https://$webHost/${release.repository.key}/releases/download/"
        if (!url.startsWith(prefix, ignoreCase = true)) return false
        val path = url.substring(prefix.length).substringBefore('?').substringBefore('#')
        if ('/' !in path || '\\' in path || asset.name.any { it == '/' || it == '\\' }) return false
        if (release.tag.split('/').any { it.isBlank() || it == "." || it == ".." || '\\' in it }) return false
        return runCatching {
            path.substringBeforeLast('/').decodeURLPart() == release.tag &&
                path.substringAfterLast('/').decodeURLPart() == asset.name
        }.getOrDefault(false)
    }

    private fun releaseEndpoint(release: ReleaseRef): String {
        require(release.key.toLongOrNull()?.let { it > 0 } == true) { "发行版标识无效" }
        return "${releaseEndpoint(release.repository)}/${release.key}"
    }

    private fun releaseEndpoint(repository: ReleaseRepositoryRef): String {
        if (repository.providerId != info.id || !isRepositoryKey(repository.key) ||
            repository.webUrl != "https://$webHost/${repository.key}"
        ) {
            throw InstallException(InstallErrorCode.INVALID_PACKAGE, "仓库标识与发布地址不符，请重新查询")
        }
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

    /** 安装阶段由适配器显式选择来源，不能使用列表查询时自动加代理的策略。 */
    suspend fun getRelease(url: String): ReleaseItem =
        request(url, checkEndpoint = true) { body, _ -> json.decodeFromString(ReleaseItem.serializer(), body) }

    private suspend fun <T> requestPage(url: String, page: Int, serializer: KSerializer<T>): ReleaseApiPage<T> =
        request(url) { body, headers ->
            val items = json.decodeFromString(ListSerializer(serializer), body)
            val hasNext = headers["total_page"]?.toIntOrNull()?.let { page < it }
                ?: headers[HttpHeaders.Link]?.let { NEXT_LINK.containsMatchIn(it) }
                // 部分代理不保留分页头。满页时额外查询一页即可确认是否结束。
                ?: (items.size >= PAGE_SIZE)
            ReleaseApiPage(items, (page + 1).takeIf { hasNext })
        }

    private suspend fun <T> request(url: String, checkEndpoint: Boolean = false, decode: (String, Headers) -> T): T =
        try {
            client.prepareGet(url) {
                accept(ContentType.Application.Json)
                timeout { requestTimeoutMillis = 15_000 }
            }.execute { response ->
                if (checkEndpoint && response.call.request.url != Url(url)) {
                    throw InstallException(InstallErrorCode.INVALID_PACKAGE, "发行版接口发生重定向，请核对仓库地址")
                }
                val status = response.status.value
                if (status !in 200..299) {
                    logFailure("PluginRelease") { "查询发布附件失败，目标 ${httpOriginForLog(url)}，HTTP $status" }
                    // GitHub 既可能返回 429，也可能用 403 加限流头。普通 403 和 404 不允许代理替代。
                    val rateLimited = status == 403 && (response.headers["X-RateLimit-Remaining"] == "0" ||
                        response.headers[HttpHeaders.RetryAfter] != null)
                    if (checkEndpoint && !rateLimited && status != 408 && status != 429 && status !in 500..599) {
                        throw InstallException(InstallErrorCode.INVALID_PACKAGE, "无法核对所选发行版（HTTP $status），请重新查询")
                    }
                    throw InstallException(InstallErrorCode.IO, "查询发行版失败（HTTP $status）")
                }
                decode(response.readBoundedBody(MAX_METADATA_BYTES).decodeToString(), response.headers)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            if (error is InstallException) throw error
            logFailure("PluginRelease", error) { "查询发布附件元数据失败，目标 ${httpOriginForLog(url)}" }
            if (checkEndpoint && error !is IOException) {
                throw InstallException(InstallErrorCode.INVALID_PACKAGE, "无法解析发行版信息，请重新查询", error)
            }
            throw InstallException(InstallErrorCode.IO, "无法读取发行版或附件列表，请检查网络后重试", error)
        }

    private companion object {
        const val PAGE_SIZE = 30
        const val MAX_METADATA_BYTES = 4L * 1024 * 1024
        val NEXT_LINK = Regex("""\brel\s*=\s*["']?next\b""")
    }
}
