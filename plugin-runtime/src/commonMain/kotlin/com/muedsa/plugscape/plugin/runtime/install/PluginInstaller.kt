package com.muedsa.plugscape.plugin.runtime.install

import co.touchlab.kermit.Logger
import com.muedsa.plugscape.core.NpmOrigin
import com.muedsa.plugscape.core.PluginInstallProgress
import com.muedsa.plugscape.core.PluginInstallProgressListener
import com.muedsa.plugscape.core.PluginReplacement
import com.muedsa.plugscape.core.ReleaseAssetRef
import com.muedsa.plugscape.core.httpOriginForLog
import com.muedsa.plugscape.core.logFailure
import com.muedsa.plugscape.core.runCatchingCancellable
import com.muedsa.plugscape.plugin.api.PluginManifest
import com.muedsa.plugscape.plugin.runtime.update.SemVer
import com.muedsa.plugscape.plugin.runtime.update.legacyNpmOrigin
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toPath

/**
 * 将本地 ZIP 或目录放入独立暂存区，校验清单和 bundle 哈希后移入版本目录。
 * 由同一安装器实例串行执行版本切换。入口通过健康检查后才对业务请求发布新版本。
 */
class PluginInstaller(
    dataDir: String,
    private val store: PluginVersionStore,
    private val fileSystem: FileSystem = FileSystem.SYSTEM,
    private val json: Json = PluginManifestValidator.json,
    private val verify: (suspend (PluginVersionRecord) -> Boolean)? = null,
) {

    private val dataRoot: Path = dataDir.toPath()
    private val hasher = BundleHasher(fileSystem)
    private val installMutex = Mutex()

    /** 与安装共用版本锁，按插件 ID 清理整个包目录。失败时保留仓库记录以便重试。 */
    internal suspend fun uninstall(pluginId: String, clearData: suspend () -> Unit) = withContext(Dispatchers.IO) {
        PluginManifestValidator.validateId(pluginId)
        installMutex.withLock {
            val directory = if (fileSystem.exists(dataRoot)) {
                (fileSystem.canonicalize(dataRoot) / "plugins" / pluginId).takeIf(fileSystem::exists)
            } else null
            if (directory != null) {
                // 安装记录中的路径可能已经失效。只删除宿主管理的目录，拒绝转向其他位置的链接。
                fileSystem.checkPackagePath(directory)
                fileSystem.listRecursively(directory).forEach { fileSystem.checkPackagePath(it) }
            }
            clearData()
            directory?.let { fileSystem.deleteRecursively(it, mustExist = false) }
            store.removePlugin(pluginId)
        }
    }

    suspend fun installZip(
        zipPath: String,
        expectedSha256: String? = null,
        sourceUrl: String? = null,
        sourceRef: String? = null,
        expectedUpdate: PluginUpdateTarget? = null,
        releaseAsset: ReleaseAssetRef? = null,
        expectedPluginId: String? = null,
        downloadOrigin: String? = null,
        onProgress: PluginInstallProgressListener = {},
    ): InstallOutcome = withStaging("ZIP", expectedUpdate) { staging ->
        onProgress(PluginInstallProgress.PreparingPackage)
        val raw = staging / "raw"
        extractZip(zipPath, raw.toString())
        installFromRoot(
            findPackageRoot(raw), expectedSha256, sourceUrl, sourceRef, expectedUpdate,
            releaseAsset, expectedPluginId, downloadOrigin = downloadOrigin, onProgress = onProgress,
        )
    }

    suspend fun installDirectory(
        sourceDir: String,
        expectedSha256: String? = null,
        sourceUrl: String? = null,
        sourceRef: String? = null,
        expectedUpdate: PluginUpdateTarget? = null,
        npmOrigin: NpmOrigin? = null,
        expectedPluginId: String? = null,
        onProgress: PluginInstallProgressListener = {},
    ): InstallOutcome = withStaging("目录", expectedUpdate) { staging ->
        onProgress(PluginInstallProgress.PreparingPackage)
        val raw = staging / "raw"
        val source = fileSystem.canonicalize(sourceDir.toPath())
        if (generateSequence(raw.parent) { it.parent }.any { it == source }) {
            throw InstallException(InstallErrorCode.INVALID_PACKAGE, "staging directory is inside the source package")
        }
        copyDirectory(source, raw)
        val root = findPackageRoot(raw)
        installFromRoot(
            root, expectedSha256, sourceUrl, sourceRef, expectedUpdate,
            expectedPluginId = expectedPluginId, npmOrigin = npmOrigin, onProgress = onProgress,
        )
    }

    /** 安装结果会交给 UI。失败时保留来源类型、更新目标和安装错误码，取消则正常传播。 */
    private suspend fun withStaging(
        packageType: String,
        expectedUpdate: PluginUpdateTarget?,
        block: suspend (Path) -> InstallOutcome,
    ): InstallOutcome {
        return try {
            // 每次使用独立的暂存目录。等待用户确认时不能占有版本锁，避免阻塞其他插件的安装或删除。
            val staging = installMutex.withLock {
                fileSystem.createDirectories(dataRoot)
                val stagingRoot = ensureDirectory(fileSystem.canonicalize(dataRoot) / "staging")
                temporaryInstallPath(stagingRoot.toString(), "job", "").also {
                    fileSystem.createDirectory(it, mustCreate = true)
                }
            }
            try {
                block(staging)
            } finally {
                // 清理暂存目录失败时，不能把已提交的安装报告为失败。
                runCatching { fileSystem.deleteRecursively(staging, mustExist = false) }
                    .onFailure { failure -> logFailure("PluginInstall", failure) { "清理安装暂存目录失败" } }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            val code = (error as? InstallException)?.code ?: InstallErrorCode.IO
            logFailure("PluginInstall", error) {
                val target = expectedUpdate?.let { "，更新目标 ${it.pluginId} ${it.version}" }.orEmpty()
                "安装 $packageType 插件包失败，错误码 $code$target"
            }
            InstallOutcome.Failure(code, error.message ?: "install failed")
        }
    }

    private suspend fun installFromRoot(
        packageRoot: Path,
        expectedSha256: String?,
        sourceUrl: String?,
        sourceRef: String?,
        expectedUpdate: PluginUpdateTarget?,
        releaseAsset: ReleaseAssetRef? = null,
        expectedPluginId: String? = null,
        npmOrigin: NpmOrigin? = null,
        downloadOrigin: String? = null,
        onProgress: PluginInstallProgressListener,
    ): InstallOutcome {
        val manifest = readManifest(packageRoot / MANIFEST_NAME)
        PluginManifestValidator.validate(manifest, packageRoot, fileSystem)
        if (expectedUpdate != null &&
            (manifest.id != expectedUpdate.pluginId || manifest.version != expectedUpdate.version)
        ) {
            throw InstallException(
                InstallErrorCode.UPDATE_TARGET_MISMATCH,
                "更新包清单与目标插件 ${expectedUpdate.pluginId} ${expectedUpdate.version} 不一致",
            )
        }
        if (expectedPluginId != null && manifest.id != expectedPluginId) {
            throw InstallException(InstallErrorCode.UPDATE_TARGET_MISMATCH, "所选安装包的插件 ID 与 $expectedPluginId 不一致")
        }

        val bundleHash = hasher.hash(packageRoot)
        if (expectedSha256 != null && !expectedSha256.equals(bundleHash, ignoreCase = true)) {
            throw InstallException(
                InstallErrorCode.HASH_MISMATCH,
                "bundle hash mismatch: expected $expectedSha256, got $bundleHash",
            )
        }

        val installId = "${manifest.version}-${bundleHash.take(12)}"
        val versions = installMutex.withLock { store.all().filter { it.pluginId == manifest.id } }
        val existing = versions.firstOrNull { it.installId == installId }
        if (existing != null && existing.bundleSha256 != bundleHash) {
            throw InstallException(InstallErrorCode.VERSION_CONFLICT, "different bundle with the same install id")
        }
        val active = versions.firstOrNull { it.status == VersionStatus.ACTIVE }
        if ((expectedUpdate != null || expectedPluginId != null) && active == null) {
            throw InstallException(InstallErrorCode.VERSION_CONFLICT, "插件已删除，请通过安装入口重新添加")
        }
        if (expectedUpdate != null) {
            // 用户可以手动重装旧版。更新候选过期时则不能借由重新激活把当前插件降级。
            if (expectedUpdate.releaseOrigin != null && active?.releaseOrigin != expectedUpdate.releaseOrigin) {
                throw InstallException(InstallErrorCode.VERSION_CONFLICT, "插件的发布来源已变更，请重新检查更新")
            }
            expectedUpdate.npmOrigin?.let { origin ->
                // 下载期间可能重新安装了相同的包。按锁内取得的版本快照判断候选是否仍然适用。
                val activeOrigin = active?.takeIf { it.releaseOrigin == null }?.let {
                    it.npmOrigin ?: legacyNpmOrigin(it.sourceUrl)
                }
                if (activeOrigin != origin) {
                    throw InstallException(InstallErrorCode.VERSION_CONFLICT, "插件的 npm 来源已变更，请重新检查更新")
                }
            }
            val currentVersion = active?.version?.let(SemVer::parse)
            val nextVersion = SemVer.parse(manifest.version)
            if (active?.installId != installId && currentVersion != null && nextVersion != null &&
                nextVersion <= currentVersion
            ) {
                throw InstallException(InstallErrorCode.VERSION_CONFLICT, "更新候选已过期，请重新检查更新")
            }
        }

        val target = fileSystem.canonicalize(dataRoot) / "plugins" / manifest.id / "versions" / installId
        val releaseOrigin = releaseAsset?.toReleaseOrigin(manifest.version)
        val release = releaseOrigin?.asset?.release
        val sourceAddress = release?.repository?.webUrl ?: sourceUrl
        // 显式指定安装来源时替换旧来源。没有来源的本地包沿用同一制品已经保存的信息。
        val keepSource = sourceAddress == null && npmOrigin == null
        val record = PluginVersionRecord(
            pluginId = manifest.id,
            installId = installId,
            version = manifest.version,
            installPath = target.toString(),
            bundleSha256 = bundleHash,
            sourceUrl = sourceAddress ?: existing?.sourceUrl?.takeIf { keepSource },
            sourceRef = release?.tag ?: sourceRef ?: existing?.sourceRef?.takeIf { keepSource },
            channel = existing?.channel ?: "stable",
            status = VersionStatus.ACTIVE,
            installedAt = nowMillis(),
            releaseOrigin = releaseOrigin ?: existing?.releaseOrigin?.takeIf { keepSource },
            npmOrigin = npmOrigin ?: existing?.npmOrigin?.takeIf { keepSource },
        )
        // 直链和手动导入没有可复用的发布者身份。即使记录沿用了历史来源，也按本次实际入口判断。
        val confirm = onProgress.confirmReplacement
        val warning = if (active != null && confirm != null) {
            replacementWarning(active, manifest, bundleHash, releaseAsset, npmOrigin, downloadOrigin)
        } else null
        if (warning != null && confirm?.invoke(warning) != true) throw CancellationException("用户取消替换插件")
        return installMutex.withLock {
            currentCoroutineContext().ensureActive()
            // 同意只对刚才展示的版本及来源有效，也覆盖首次安装途中变为同 ID 覆盖安装的情况。
            if (store.all().filter { it.pluginId == manifest.id }.toSet() != versions.toSet()) {
                throw InstallException(InstallErrorCode.VERSION_CONFLICT, "插件版本或来源已变化，请重新安装")
            }
            // 弹窗可能停留很久，用户确认的仅是刚才那份包。只对实际等待过确认的任务复核暂存内容。
            if (warning != null && hasher.hash(packageRoot) != bundleHash) {
                throw InstallException(InstallErrorCode.HASH_MISMATCH, "确认期间安装包内容已变化，请重新安装")
            }
            activatePackage(
                packageRoot, record, existing,
                bindSource = releaseAsset != null || npmOrigin != null,
                onProgress = onProgress,
            )
        }
    }

    /**
     * 发行版以平台和仓库为准，npm 以 registry 和包名为准。标签、附件名和 tarball 地址随版本变化。
     * 本地 ZIP 和直链即使来自同一域名，也无法由宿主确认发布者。原样重装同一包且不重新绑定时除外。
     */
    private suspend fun replacementWarning(
        active: PluginVersionRecord,
        manifest: PluginManifest,
        bundleHash: String,
        releaseAsset: ReleaseAssetRef?,
        npmOrigin: NpmOrigin?,
        downloadOrigin: String?,
    ): PluginReplacement? {
        val previousRepository = active.releaseOrigin?.asset?.release?.repository
        val previousNpm = if (previousRepository == null) active.npmOrigin ?: legacyNpmOrigin(active.sourceUrl) else null
        val repository = releaseAsset?.release?.repository
        val samePackage = active.bundleSha256 == bundleHash
        if (repository != null && repository == previousRepository) return null
        if (npmOrigin != null && npmOrigin == previousNpm) return null
        if (samePackage && repository == null && npmOrigin == null) return null

        // 异常插件也应能重装。身份依据版本记录，旧清单仅用于补充名称和权限，不执行任何插件代码。
        val previous = runCatchingCancellable {
            readManifest(installedDirectory(active.pluginId, active.installPath) / MANIFEST_NAME)
        }.getOrNull()?.takeIf { it.id == active.pluginId && it.version == active.version }
        return PluginReplacement(
            pluginId = active.pluginId,
            currentName = previous?.name,
            incomingName = manifest.name,
            currentVersion = active.version,
            incomingVersion = manifest.version,
            currentSource = when {
                previousRepository != null -> previousRepository.webUrl
                previousNpm != null -> previousNpm.displaySource()
                active.sourceUrl != null -> "旧来源（${httpOriginForLog(active.sourceUrl)}）"
                else -> "手动安装（ZIP 或 URL）"
            },
            incomingSource = when {
                repository != null -> repository.webUrl
                npmOrigin != null -> npmOrigin.displaySource()
                downloadOrigin != null -> "直链 ZIP（$downloadOrigin）"
                else -> "本地 ZIP"
            },
            currentPermissions = previous?.permissions,
            incomingPermissions = manifest.permissions,
            samePackage = samePackage,
        )
    }

    private fun NpmOrigin.displaySource(): String = "npm · $packageName（${displayRegistryUrl() ?: "未知仓库"}）"

    /** 用户确认完成后，才在版本锁内检查目标目录、执行入口或修改更新来源。 */
    private suspend fun activatePackage(
        packageRoot: Path,
        record: PluginVersionRecord,
        existing: PluginVersionRecord?,
        bindSource: Boolean,
        onProgress: PluginInstallProgressListener,
    ): InstallOutcome {
        val pluginsRoot = ensureDirectory(fileSystem.canonicalize(dataRoot) / "plugins")
        val pluginDir = ensureDirectory(pluginsRoot / record.pluginId)
        val versionsDir = ensureDirectory(pluginDir / "versions")
        val target = versionsDir / record.installId
        val targetMetadata = fileSystem.metadataOrNull(target)
        // 只有激活记录、完整哈希和宿主推导的目录都匹配时，才允许用原包修复损坏的内容。
        // 同名的未知目录、未激活的历史目录和路径链接仍按原规则拒绝覆盖。
        val current = existing?.takeIf { it.status == VersionStatus.ACTIVE && it.installPath.toPath() == target }
        if (targetMetadata != null) {
            fileSystem.checkPackagePath(target)
            val intact = targetMetadata.isDirectory && hasher.hash(target) == record.bundleSha256
            if (!targetMetadata.isDirectory || (!intact && current == null)) {
                throw InstallException(InstallErrorCode.VERSION_CONFLICT, "different bundle at install path: $target")
            }
            if (intact && current != null) {
                if (!bindSource) return InstallOutcome.Success(current)
                // 相同包的入口已经校验过。仅提交新来源，沿用安装目录和安装时间。
                val rebound = record.copy(installedAt = current.installedAt)
                if (rebound != current) {
                    currentCoroutineContext().ensureActive()
                    store.upsert(rebound)
                }
                return InstallOutcome.Success(rebound)
            }
        }

        // 移入正式目录前先检查取消，避免已取消的任务开始切换版本。
        currentCoroutineContext().ensureActive()
        // 入口脚本可能耗时较长，解包与清单校验结束后单独报告这一步。
        onProgress(PluginInstallProgress.ActivatingPlugin)
        // 修复时数据库已经指向 target，先在独立目录验证，避免内容调用看到未通过校验的入口。
        val candidate = if (current != null) temporaryInstallPath(versionsDir.toString(), "repair", "") else target
        val moved = targetMetadata == null || current != null
        if (moved) fileSystem.atomicMove(packageRoot, candidate)

        try {
            if (verify != null && !verify(record.copy(installPath = candidate.toString()))) {
                throw InstallException(
                    InstallErrorCode.VERIFY_FAILED,
                    "plugin entry failed validation",
                )
            }
            currentCoroutineContext().ensureActive()
            if (current != null) {
                replaceActivePackage(record, candidate, target, targetMetadata != null)
            } else {
                store.activate(record)
            }
        } catch (error: Throwable) {
            // 仓库事务失败会保留旧激活版本。已有目录可能仍在被使用，只清理本次移入的包。
            if (moved) runCatching { fileSystem.deleteRecursively(candidate, mustExist = false) }
            throw error
        }

        // 校验通过后再裁剪历史版本，保留最近两条可用记录。
        prune(record, versionsDir)
        Logger.i(tag = "Plugscape/PluginInstall") { "已安装插件 ${record.pluginId} ${record.version}" }
        return InstallOutcome.Success(record)
    }

    /** 仅替换已校验的包文件，用户数据在版本目录之外。提交失败时先撤回新包，再还原原目录。 */
    private fun replaceActivePackage(record: PluginVersionRecord, candidate: Path, target: Path, hasOld: Boolean) {
        val backup = if (hasOld) temporaryInstallPath(target.parent!!.toString(), "damaged", "") else null
        if (backup != null) fileSystem.atomicMove(target, backup)
        try {
            fileSystem.atomicMove(candidate, target)
            try {
                store.activate(record)
            } catch (error: Throwable) {
                fileSystem.atomicMove(target, candidate)
                throw error
            }
        } catch (error: Throwable) {
            if (backup != null) fileSystem.atomicMove(backup, target)
            throw error
        }
        if (backup != null) runCatching { fileSystem.deleteRecursively(backup) }
            .onFailure { logFailure("PluginInstall", it) { "清理插件 ${record.pluginId} 的损坏目录失败" } }
    }

    private fun prune(active: PluginVersionRecord, versionsDir: Path) {
        // 回收失败时保留旧记录，留到下一次安装重试。新版本此时已经可以使用。
        val obsolete = runCatching {
            store.all()
                .filter { it.pluginId == active.pluginId && it.status == VersionStatus.PREVIOUS }
                .sortedByDescending { it.installedAt }
                .drop(1)
        }.getOrElse { return }
        for (record in obsolete) {
            if (!isPortablePathComponent(record.installId)) continue
            runCatching {
                val path = versionsDir / record.installId
                if (fileSystem.exists(path)) {
                    fileSystem.checkPackagePath(path)
                    if (fileSystem.canonicalize(record.installPath.toPath()) != path) return@runCatching
                    fileSystem.deleteRecursively(path, mustExist = false)
                }
                store.remove(record.pluginId, record.installId)
            }
        }
    }

    /** 支持清单位于 ZIP 根目录，或包裹整个插件的单个顶层目录。 */
    private fun findPackageRoot(extracted: Path): Path {
        fun packageRoot(root: Path): Path? {
            fileSystem.checkPackagePath(root)
            return root.takeIf { fileSystem.exists(it / MANIFEST_NAME) }
        }

        packageRoot(extracted)?.let { return it }
        val directories = fileSystem.list(extracted).filter { fileSystem.metadata(it).isDirectory }
        return directories.singleOrNull()?.let(::packageRoot)
            ?: throw InstallException(InstallErrorCode.INVALID_PACKAGE, "plugin.json not found at package root")
    }

    /** 从持久化记录读取插件时，也按当前数据目录约束实际位置。 */
    internal fun installedDirectory(pluginId: String, installPath: String): Path {
        val path = installPath.toPath()
        if (!isPortablePathComponent(pluginId) || !isPortablePathComponent(path.name)) {
            throw InstallException(InstallErrorCode.INVALID_PACKAGE, "invalid installed package path")
        }
        val expected = fileSystem.canonicalize(dataRoot) / "plugins" / pluginId / "versions" / path.name
        if (fileSystem.canonicalize(path) != expected || !fileSystem.metadata(expected).isDirectory) {
            throw InstallException(InstallErrorCode.INVALID_PACKAGE, "invalid installed package directory")
        }
        return expected
    }

    private fun readManifest(path: Path): PluginManifest {
        if (fileSystem.metadataOrNull(path)?.isRegularFile != true) {
            throw InstallException(InstallErrorCode.INVALID_PACKAGE, "missing plugin.json")
        }
        fileSystem.checkPackagePath(path)
        val text = fileSystem.read(path) { readUtf8() }
        return runCatching { json.decodeFromString(PluginManifest.serializer(), text) }
            .getOrElse {
                throw InstallException(
                    InstallErrorCode.INVALID_PACKAGE,
                    "invalid plugin.json: ${it.message}",
                    it,
                )
            }
    }

    private fun copyDirectory(source: Path, target: Path) {
        fileSystem.createDirectory(target, mustCreate = true)
        for (child in fileSystem.list(source)) {
            if (!isPortablePathComponent(child.name)) {
                throw InstallException(InstallErrorCode.INVALID_PACKAGE, "invalid package file name: ${child.name}")
            }
            fileSystem.checkPackagePath(child)
            val metadata = fileSystem.metadata(child)
            when {
                metadata.isDirectory -> copyDirectory(child, target / child.name)
                metadata.isRegularFile -> fileSystem.copy(child, target / child.name)

                else -> throw InstallException(
                    InstallErrorCode.INVALID_PACKAGE,
                    "unsupported file type: $child",
                )
            }
        }
    }

    /** 逐层创建已校验的目录，避免把子目录创建到符号链接或目录联接的目标位置。 */
    private fun ensureDirectory(path: Path): Path {
        if (!fileSystem.exists(path)) fileSystem.createDirectory(path)
        fileSystem.checkPackagePath(path)
        if (!fileSystem.metadata(path).isDirectory) {
            throw InstallException(InstallErrorCode.INVALID_PACKAGE, "expected directory: $path")
        }
        return path
    }

    private companion object {
        const val MANIFEST_NAME = "plugin.json"
    }
}
