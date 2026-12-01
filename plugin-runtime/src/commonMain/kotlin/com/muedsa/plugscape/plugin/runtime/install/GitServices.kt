package com.muedsa.plugscape.plugin.runtime.install

import co.touchlab.kermit.Logger
import com.muedsa.plugscape.core.httpOriginForLog
import com.muedsa.plugscape.core.logFailure
import com.muedsa.plugscape.core.runCatchingCancellable
import com.muedsa.plugscape.plugin.runtime.readBoundedBody
import com.muedsa.plugscape.plugin.runtime.update.SemVer
import io.ktor.client.plugins.timeout
import io.ktor.client.request.prepareGet
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** 来源查询得到的候选版本，包括下载地址、引用及可用的校验信息。 */
data class SourceUpdate(
    val version: String,
    val downloadUrl: String,
    val sourceRef: String? = null,
    val expectedBundleSha256: String? = null,
    val integrity: String? = null,
    val changelog: String? = null,
)

/** 从指定 Git 引用下载归档，根据可选子目录查找清单，并记录仓库地址和实际引用。 */
class GitPluginInstallService(
    private val downloader: PluginPackageDownloader,
    private val installer: PluginInstaller,
    private val cacheDir: String,
    private val fileSystem: okio.FileSystem = okio.FileSystem.SYSTEM,
) {

    suspend fun install(
        repoUrl: String,
        ref: String,
        subdir: String? = null,
        expectedUpdate: PluginUpdateTarget? = null,
    ): InstallOutcome {
        val repository = GitArchives.parse(repoUrl) ?: run {
            logFailure("PluginInstall") { "安装 Git 插件失败，无法识别仓库 ${httpOriginForLog(repoUrl)}" }
            return InstallOutcome.Failure(InstallErrorCode.INVALID_PACKAGE, "invalid git repository: $repoUrl")
        }
        val archiveUrl = GitArchives.archiveUrl(repository, ref) ?: run {
            logFailure("PluginInstall") { "安装 Git 插件失败，无法构造该引用的归档地址" }
            return InstallOutcome.Failure(InstallErrorCode.INVALID_PACKAGE, "invalid git ref: $ref")
        }

        val zip = temporaryInstallPath(cacheDir, "git", ".zip")
        return try {
            when (val downloaded = downloader.download(archiveUrl, zip.toString())) {
                is PackageDownloadResult.Failure ->
                    InstallOutcome.Failure(InstallErrorCode.IO, downloaded.message)

                is PackageDownloadResult.Success -> installer.installZip(
                    zipPath = downloaded.path,
                    sourceUrl = repository.webUrl,
                    sourceRef = ref,
                    packageSubdir = subdir,
                    expectedUpdate = expectedUpdate,
                )
            }
        } finally {
            runCatching { fileSystem.delete(zip, mustExist = false) }
        }
    }
}

/** 优先从标签中选择较新的 SemVer。没有标签候选时，依次读取 main 和 master 分支根目录的清单版本。 */
class GitUpdateChecker(
    private val client: io.ktor.client.HttpClient =
        com.muedsa.plugscape.plugin.runtime.createPlatformHttpClient(),
    private val json: Json = Json { ignoreUnknownKeys = true; isLenient = true },
) {

    suspend fun check(
        repoUrl: String,
        installedVersion: String,
        allowBeta: Boolean = false,
    ): SourceUpdate? {
        val repository = GitArchives.parse(repoUrl) ?: return null
        val installed = SemVer.parse(installedVersion) ?: return null

        checkTags(repository, installed)?.let { return it }
        return checkDefaultBranch(repository, installed)
    }

    private suspend fun checkTags(repository: GitRepository, installed: SemVer): SourceUpdate? {
        val apiUrl = GitArchives.tagsApiUrl(repository) ?: return null
        val body = readMetadata(apiUrl, "标签") ?: return null
        val tags = parseTagNames(body).mapNotNull { name ->
            SemVer.parse(name)?.let { it to name }
        }
        val best = tags
            .filter { (semver, _) -> semver > installed }
            .maxByOrNull { (semver, _) -> semver }
            ?: return null

        val ref = best.second
        val archive = GitArchives.archiveUrl(repository, ref) ?: return null
        return SourceUpdate(
            version = ref.removePrefix("v"),
            downloadUrl = archive,
            sourceRef = ref,
        )
    }

    private suspend fun checkDefaultBranch(
        repository: GitRepository,
        installed: SemVer,
    ): SourceUpdate? {
        for (branch in listOf("main", "master")) {
            val url = GitArchives.rawManifestUrl(repository, branch) ?: continue
            val text = runCatchingCancellable { readMetadata(url, "$branch 分支清单") }
                .onFailure { failure ->
                    logFailure("PluginUpdate", failure) {
                        "读取 Git $branch 分支清单失败，目标 ${httpOriginForLog(url)}"
                    }
                }.getOrNull() ?: continue
            val version = runCatchingCancellable {
                json.parseToJsonElement(text)
                    .jsonObject["version"]
                    ?.jsonPrimitive
                    ?.contentOrNull
            }.onFailure { failure ->
                logFailure("PluginUpdate", failure) { "解析 Git $branch 分支清单失败" }
            }.getOrNull() ?: continue
            val candidate = SemVer.parse(version) ?: continue
            if (candidate <= installed) continue
            val archive = GitArchives.archiveUrl(repository, branch) ?: continue
            return SourceUpdate(
                version = version,
                downloadUrl = archive,
                sourceRef = branch,
            )
        }
        return null
    }

    private suspend fun readMetadata(url: String, resource: String): String? = client.prepareGet(url) {
        timeout { requestTimeoutMillis = 15_000 }
    }.execute { response ->
        val status = response.status.value
        if (status !in 200..299) {
            val message = "Git $resource 请求返回 HTTP $status，目标 ${httpOriginForLog(url)}"
            // 分支不存在时会继续探测其它分支，403 等错误则可能代表限流或访问权限问题。
            if (status == 404) Logger.d(message, tag = "Plugscape/PluginUpdate")
            else logFailure("PluginUpdate") { message }
            return@execute null
        }
        response.readBoundedBody(4L * 1024 * 1024).decodeToString()
    }

    private fun parseTagNames(body: String): List<String> {
        val element = runCatching { json.parseToJsonElement(body) }
            .onFailure { failure -> logFailure("PluginUpdate", failure) { "解析 Git 标签列表失败" } }
            .getOrNull() ?: return emptyList()
        return when (element) {
            is JsonArray -> element.mapNotNull { item ->
                (item as? JsonObject)?.get("name")?.jsonPrimitive?.contentOrNull
            }

            is JsonObject -> {
                // 部分服务将标签数组包装在 tags 字段中。
                element["tags"]?.jsonArray?.mapNotNull { item ->
                    (item as? JsonObject)?.get("name")?.jsonPrimitive?.contentOrNull
                } ?: emptyList()
            }

            else -> emptyList()
        }
    }
}
