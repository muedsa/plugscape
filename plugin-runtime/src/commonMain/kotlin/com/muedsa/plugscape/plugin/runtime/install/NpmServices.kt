@file:OptIn(ExperimentalEncodingApi::class)

package com.muedsa.plugscape.plugin.runtime.install

import com.muedsa.plugscape.core.NpmOrigin
import com.muedsa.plugscape.core.PluginInstallProgress
import com.muedsa.plugscape.core.PluginInstallProgressListener
import com.muedsa.plugscape.core.httpOriginForLog
import com.muedsa.plugscape.core.logFailure
import com.muedsa.plugscape.core.runCatchingCancellable
import com.muedsa.plugscape.plugin.runtime.ResponseBodyTooLarge
import com.muedsa.plugscape.plugin.runtime.createPlatformHttpClient
import com.muedsa.plugscape.plugin.runtime.readBoundedBody
import com.muedsa.plugscape.plugin.runtime.update.SemVer
import io.ktor.client.HttpClient
import io.ktor.client.plugins.timeout
import io.ktor.client.request.prepareGet
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okio.FileSystem
import okio.Path.Companion.toPath
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/** 从 registry 元数据选出的具体版本和 tarball 信息。安装流程可用其中的 integrity 校验下载产物。 */
data class NpmResolution(
    val version: String,
    val tarballUrl: String,
    val integrity: String?,
    val shasum: String?,
)

class NpmRegistryException(message: String, cause: Throwable? = null) : Exception(message, cause)

private val NPM_PACKAGE_PATTERN = Regex("^(@[a-z0-9._-]+/)?[a-z0-9._-]+$")

internal fun isNpmPackageName(packageName: String): Boolean = NPM_PACKAGE_PATTERN.matches(packageName)

/** 解析包名和版本对应的下载产物。指定版本时直接在 versions 中查找，默认读取 latest，允许预发行时与 beta 标签比较。 */
class NpmRegistryClient(
    private val client: HttpClient = createPlatformHttpClient(),
    private val json: Json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    },
) {

    suspend fun resolve(
        packageName: String,
        registry: String = "https://registry.npmjs.org",
        version: String? = null,
        allowBeta: Boolean = false,
    ): NpmResolution {
        val metadata = readMetadata(packageName, registry)
        return metadata.resolution(version ?: metadata.taggedVersion(allowBeta))
    }

    /** 更新关闭预发行版时优先沿用正式的 latest；若它指向预发行版，则选版本表中最新的正式版。 */
    internal suspend fun resolveUpdate(packageName: String, registry: String, allowBeta: Boolean): NpmResolution? {
        val metadata = readMetadata(packageName, registry)
        val tagged = metadata.taggedVersion(allowBeta)
        val selected = if (!allowBeta && SemVer.parse(tagged)?.preRelease?.isNotEmpty() == true) {
            // 比较使用 SemVer，解析下载信息时仍保留版本表的原始键（可能包含构建元数据）。
            metadata.versions.keys.asSequence().mapNotNull { version ->
                SemVer.parse(version)?.takeIf { it.preRelease.isEmpty() }?.let { version to it }
            }.maxByOrNull { it.second }?.first ?: return null
        } else tagged
        return metadata.resolution(selected)
    }

    private suspend fun readMetadata(packageName: String, registry: String): NpmMetadata {
        if (!isNpmPackageName(packageName)) {
            throw NpmRegistryException("invalid npm package name: $packageName")
        }
        if (!registry.startsWith("https://")) {
            throw NpmRegistryException("npm registry must be https: $registry")
        }
        val metadataUrl = "${registry.trimEnd('/')}/${encodePackage(packageName)}"
        val text = try {
            client.prepareGet(metadataUrl) {
                timeout { requestTimeoutMillis = 15_000 }
            }.execute { response ->
                if (response.status != HttpStatusCode.OK) {
                    logFailure("NpmRegistry") {
                        "查询 $packageName 失败，registry ${httpOriginForLog(registry)}，HTTP ${response.status.value}"
                    }
                    throw NpmRegistryException("npm registry returned HTTP ${response.status.value}")
                }
                // 保留已有限制的字符数，并按 UTF-8 每个 UTF-16 码元最多三个字节限制读取。
                response.readBoundedBody(MAX_METADATA_CHARS * 3L).decodeToString()
            }
        } catch (error: ResponseBodyTooLarge) {
            throw NpmRegistryException("npm metadata exceeds limit", error)
        }
        if (text.length > MAX_METADATA_CHARS) {
            throw NpmRegistryException("npm metadata exceeds limit")
        }
        val root = runCatchingCancellable { json.parseToJsonElement(text).jsonObject }
            .getOrElse { throw NpmRegistryException("invalid npm metadata", it) }

        val distTags = root["dist-tags"] as? JsonObject
        val versions = root["versions"] as? JsonObject
            ?: throw NpmRegistryException("npm metadata has no versions")

        return NpmMetadata(distTags, versions)
    }

    private fun NpmMetadata.taggedVersion(allowBeta: Boolean): String {
        val latest = distTags?.get("latest")?.jsonPrimitive?.contentOrNull
        val selected = if (allowBeta) latestOf(latest, distTags?.get("beta")?.jsonPrimitive?.contentOrNull) else latest
        return selected ?: throw NpmRegistryException("npm metadata has no dist-tags.latest")
    }

    private fun NpmMetadata.resolution(selected: String): NpmResolution {
        val versionObject = versions[selected]?.jsonObject
            ?: throw NpmRegistryException("npm version $selected not found")
        val dist = versionObject["dist"]?.jsonObject
            ?: throw NpmRegistryException("npm version $selected has no dist")
        val tarball = dist["tarball"]?.jsonPrimitive?.contentOrNull
            ?: throw NpmRegistryException("npm version $selected has no tarball")

        return NpmResolution(
            version = selected,
            tarballUrl = tarball,
            integrity = dist["integrity"]?.jsonPrimitive?.contentOrNull,
            shasum = dist["shasum"]?.jsonPrimitive?.contentOrNull,
        )
    }

    private fun latestOf(latest: String?, beta: String?): String? {
        val latestSemver = latest?.let(SemVer::parse)
        val betaSemver = beta?.let(SemVer::parse)
        return if (betaSemver != null && (latestSemver == null || betaSemver > latestSemver)) {
            beta
        } else {
            latest
        }
    }

    private fun encodePackage(packageName: String): String =
        packageName.replace("/", "%2F")

    private data class NpmMetadata(val distTags: JsonObject?, val versions: JsonObject)

    private companion object {
        const val MAX_METADATA_CHARS = 4 * 1024 * 1024
    }
}

/**
 * 按 SemVer 查找符合设置的较新候选。没有合规候选时返回 null，registry 失败交给调用方处理，
 * 以便区分清空旧候选和暂时保留缓存。
 */
class NpmUpdateChecker(
    private val registry: NpmRegistryClient,
) {

    suspend fun check(
        packageName: String,
        registryUrl: String = "https://registry.npmjs.org",
        installedVersion: String,
        allowBeta: Boolean = false,
    ): NpmResolution? {
        val installed = SemVer.parse(installedVersion) ?: return null
        val resolved = registry.resolveUpdate(packageName, registryUrl, allowBeta) ?: return null
        val candidate = SemVer.parse(resolved.version) ?: return null
        if (candidate <= installed) return null
        return resolved
    }
}

/** 解析 npm 插件包并下载 tarball，将其中的 package 目录交给通用安装器。临时压缩包和解压目录在任务结束时清理。 */
class NpmPluginInstallService(
    private val registry: NpmRegistryClient,
    private val downloader: PluginPackageDownloader,
    private val installer: PluginInstaller,
    private val cacheDir: String,
    private val fileSystem: FileSystem = FileSystem.SYSTEM,
) {

    suspend fun install(
        packageName: String,
        registryUrl: String = "https://registry.npmjs.org",
        version: String? = null,
        expectedPluginId: String? = null,
        onProgress: PluginInstallProgressListener = {},
    ): InstallOutcome {
        onProgress(PluginInstallProgress.ResolvingPackage)
        // 记录本次查元数据的基址。registry 可以把实际归档放在另外的域名和路径。
        val origin = NpmOrigin(registryUrl.trimEnd('/'), packageName)
        val resolved = runCatchingCancellable { registry.resolve(origin.packageName, origin.registryUrl, version = version) }
            .getOrElse { failure ->
                logFailure("PluginInstall", failure) { "解析 npm 插件包失败，registry ${httpOriginForLog(origin.registryUrl)}" }
                return InstallOutcome.Failure(
                    InstallErrorCode.IO,
                    "npm resolve failed: ${failure.message}",
                )
            }
        return installResolved(
            tarballUrl = resolved.tarballUrl,
            integrity = resolved.integrity,
            version = resolved.version,
            npmOrigin = origin,
            expectedPluginId = expectedPluginId,
            onProgress = onProgress,
        )
    }

    /** 按已经检查过的候选地址安装。候选包含 sha512 完整性值时，在解包前校验 tarball。 */
    suspend fun installResolved(
        tarballUrl: String,
        integrity: String?,
        version: String?,
        npmOrigin: NpmOrigin,
        expectedUpdate: PluginUpdateTarget? = null,
        expectedPluginId: String? = null,
        onProgress: PluginInstallProgressListener = {},
    ): InstallOutcome {
        val tgz = temporaryInstallPath(cacheDir, "npm", ".tgz")
        val extracted = temporaryInstallPath(cacheDir, "npm", "-extract")
        return try {
            when (val downloaded = downloader.download(tarballUrl, tgz.toString(), onProgress)) {
                is PackageDownloadResult.Failure ->
                    InstallOutcome.Failure(InstallErrorCode.IO, downloaded.message)

                is PackageDownloadResult.Success -> {
                    onProgress(PluginInstallProgress.PreparingPackage)
                    verifyIntegrity(integrity, downloaded.path)
                    extractTarGz(downloaded.path, extracted.toString())
                    val packageRoot = extracted / "package"
                    if (!fileSystem.exists(packageRoot / "plugin.json")) {
                        logFailure("PluginInstall") { "npm 插件包缺少 package/plugin.json" }
                        InstallOutcome.Failure(
                            InstallErrorCode.INVALID_PACKAGE,
                            "npm package does not contain package/plugin.json",
                        )
                    } else {
                        installer.installDirectory(
                            sourceDir = packageRoot.toString(),
                            sourceUrl = tarballUrl,
                            sourceRef = version,
                            expectedUpdate = expectedUpdate,
                            npmOrigin = npmOrigin,
                            expectedPluginId = expectedPluginId,
                            onProgress = onProgress,
                        )
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            val code = (error as? InstallException)?.code ?: InstallErrorCode.IO
            logFailure("PluginInstall", error) { "校验或解包 npm 插件失败，错误码 $code" }
            InstallOutcome.Failure(code, error.message ?: "npm install failed")
        } finally {
            runCatching { fileSystem.delete(tgz, mustExist = false) }
            runCatching { fileSystem.deleteRecursively(extracted, mustExist = false) }
        }
    }

    private fun verifyIntegrity(integrity: String?, path: String) {
        if (integrity.isNullOrBlank()) return
        val prefix = "sha512-"
        if (!integrity.startsWith(prefix)) return
        val expected = runCatching { Base64.decode(integrity.removePrefix(prefix)) }.getOrNull()
            ?: throw InstallException(InstallErrorCode.IO, "invalid npm integrity")
        val bytes = fileSystem.read(path.toPath()) { readByteArray() }
        val actual = sha512(bytes)
        if (!expected.contentEquals(actual)) {
            throw InstallException(InstallErrorCode.HASH_MISMATCH, "npm tarball integrity mismatch")
        }
    }
}
