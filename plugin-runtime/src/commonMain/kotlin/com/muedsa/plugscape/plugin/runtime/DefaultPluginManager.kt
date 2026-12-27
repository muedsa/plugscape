package com.muedsa.plugscape.plugin.runtime

import com.muedsa.plugscape.core.InstalledPlugin
import com.muedsa.plugscape.core.PluginExecutionSettings
import com.muedsa.plugscape.core.PluginInstallation
import com.muedsa.plugscape.core.PluginInventory
import com.muedsa.plugscape.core.PluginManager
import com.muedsa.plugscape.core.SourceHealth
import com.muedsa.plugscape.core.UnavailablePlugin
import com.muedsa.plugscape.core.logFailure
import com.muedsa.plugscape.core.runCatchingCancellable
import com.muedsa.plugscape.plugin.api.PluginError
import com.muedsa.plugscape.plugin.api.PluginManifest
import com.muedsa.plugscape.plugin.runtime.install.FilePluginVersionStore
import com.muedsa.plugscape.plugin.runtime.install.InstallErrorCode
import com.muedsa.plugscape.plugin.runtime.install.InstallException
import com.muedsa.plugscape.plugin.runtime.install.InstallOutcome
import com.muedsa.plugscape.plugin.runtime.install.PluginInstaller
import com.muedsa.plugscape.plugin.runtime.install.PluginManifestValidator
import com.muedsa.plugscape.plugin.runtime.install.PluginVersionRecord
import com.muedsa.plugscape.plugin.runtime.install.PluginVersionStore
import com.muedsa.plugscape.plugin.runtime.install.VersionStatus
import com.muedsa.plugscape.plugin.runtime.install.checkPackagePath
import com.muedsa.plugscape.plugin.runtime.install.packageRelativePath
import com.muedsa.plugscape.plugin.runtime.storage.FilePluginDataStore
import com.muedsa.plugscape.plugin.runtime.update.legacyNpmOrigin
import io.ktor.client.HttpClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toPath

/**
 * 从版本仓库读取已激活的插件，按清单加载入口脚本，并委托安装器管理版本。
 * Android 和桌面宿主注入 SQLDelight 仓库。独立使用管理器时默认以 JSON 文件保存版本记录。
 * 启用状态按插件 ID 持久化，重新安装或切换版本后仍沿用用户设置。
 */
class DefaultPluginManager(
    dataDir: String,
    private val json: Json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    },
    private val fileSystem: FileSystem = FileSystem.SYSTEM,
    private val store: PluginVersionStore = FilePluginVersionStore(
        file = dataDir.toPath() / "plugin-versions.json",
        fileSystem = fileSystem,
    ),
    private val executionSettings: () -> PluginExecutionSettings = { PluginExecutionSettings.Default },
    private val httpClientFactory: () -> HttpClient = ::createPlatformHttpClient,
) : PluginManager {

    private val pluginState = FilePluginDataStore(dataDir.toPath() / "plugin-state", fileSystem = fileSystem)
    private val stateLock = Mutex()
    private val installer = PluginInstaller(
        dataDir = dataDir,
        store = store,
        fileSystem = fileSystem,
        json = json,
        verify = { record -> verify(record) },
    )

    /** 只按激活记录列出一次。坏包不回退执行历史版本，也不因清单读取失败而丢失管理入口。 */
    fun inventory(): PluginInventory = PluginInventory(
        store.all().filter { it.status == VersionStatus.ACTIVE }.map(::readInstallation),
    )

    override fun installed(): List<InstalledPlugin> = inventory().installed

    override fun installed(pluginId: String): InstalledPlugin? =
        activeRecord(pluginId)?.let(::readInstallation) as? InstalledPlugin

    suspend fun installFromDirectory(sourceDir: String): InstalledPlugin {
        val outcome = installer.installDirectory(sourceDir)
        return installedFromOutcome(outcome)
    }

    suspend fun installFromZip(
        zipPath: String,
        expectedSha256: String? = null,
        sourceUrl: String? = null,
    ): InstalledPlugin {
        val outcome = installer.installZip(
            zipPath = zipPath,
            expectedSha256 = expectedSha256,
            sourceUrl = sourceUrl,
        )
        return installedFromOutcome(outcome)
    }

    override fun entrySource(pluginId: String): String {
        val plugin = installed(pluginId)
            ?: error("plugin '$pluginId' is not installed")
        return entrySource(plugin)
    }

    override fun entrySource(plugin: InstalledPlugin): String = runCatching {
        val directory = installer.installedDirectory(plugin.manifest.id, plugin.installPath)
        val entry = PluginManifestValidator.entryFile(plugin.manifest, directory, fileSystem)
        fileSystem.read(entry) { readUtf8() }
    }.onFailure { failure ->
        logFailure("Plugin/${plugin.manifest.id}", failure) { "读取插件 ${plugin.version} 的入口脚本失败" }
    }.getOrThrow()

    override suspend fun readAsset(plugin: InstalledPlugin, relativePath: String): ByteArray? {
        val directory = installer.installedDirectory(plugin.manifest.id, plugin.installPath)
        return readPackageAsset(directory, relativePath)
    }

    fun installer(): PluginInstaller = installer

    internal suspend fun uninstall(pluginId: String, clearData: suspend () -> Unit) {
        stateLock.withLock {
            installer.uninstall(pluginId) {
                clearData()
                pluginState.clear(pluginId)
            }
        }
    }

    override suspend fun setEnabled(pluginId: String, enabled: Boolean) =
        setDisabledFlag(pluginId, DISABLED_KEY, disabled = !enabled)

    override suspend fun setGlobalSearch(pluginId: String, enabled: Boolean) =
        setDisabledFlag(pluginId, GLOBAL_SEARCH_DISABLED_KEY, disabled = !enabled)

    /** 无法确认用户先前的选择时默认关闭两个开关。保留插件配置、登录状态和媒体库。 */
    suspend fun recoverPluginState(pluginId: String) = stateLock.withLock {
        if (activeRecord(pluginId) == null) return@withLock
        pluginState.recoverInvalidSnapshot(
            pluginId, mapOf(DISABLED_KEY to "true", GLOBAL_SEARCH_DISABLED_KEY to "true"),
        )
    }

    /** 只记录用户关闭的状态。与卸载共用锁，避免删除后到达的写入重建插件状态。 */
    private suspend fun setDisabledFlag(pluginId: String, key: String, disabled: Boolean) {
        stateLock.withLock {
            if (activeRecord(pluginId) == null) return@withLock
            pluginState.update(pluginId) { state ->
                if (disabled) state + (key to "true") else state - key
            }
        }
    }

    override suspend fun reload(pluginId: String) {
        // 读取时就能取得仓库中的当前版本，重载入口保留给后续有缓存的管理器实现。
    }

    private fun activeRecord(pluginId: String): PluginVersionRecord? = store.all()
        .firstOrNull { it.pluginId == pluginId && it.status == VersionStatus.ACTIVE }

    private fun readInstallation(record: PluginVersionRecord): PluginInstallation {
        val directory: Path
        val manifest: PluginManifest
        var displayName = record.pluginId
        // 旧 npm 包只保存了归档地址，沿用检查更新时的识别规则，不修改持久化记录。
        val npmOrigin = record.npmOrigin ?: if (record.releaseOrigin == null) legacyNpmOrigin(record.sourceUrl) else null
        fun unavailable(reason: UnavailablePlugin.Reason) = UnavailablePlugin(
            record.pluginId, record.version, reason, displayName,
            sourceUrl = record.sourceUrl,
            sourceRef = record.sourceRef,
            releaseOrigin = record.releaseOrigin,
            npmOrigin = npmOrigin,
        )

        try {
            directory = installer.installedDirectory(record.pluginId, record.installPath)
            manifest = readManifest(directory)
            check(manifest.id == record.pluginId && manifest.version == record.version) { "安装记录与插件清单不一致" }
            displayName = manifest.name.ifBlank { record.pluginId }
            // 与安装阶段共用清单、API 及入口路径检查，不为列出插件执行 JS 或重新计算整包哈希。
            PluginManifestValidator.validate(manifest, directory, fileSystem)
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            logFailure("Plugin/${record.pluginId}", error) { "无法加载已安装版本 ${record.version}" }
            val reason = if (error is InstallException && error.code == InstallErrorCode.UNSUPPORTED_API) {
                UnavailablePlugin.Reason.UNSUPPORTED_API
            } else UnavailablePlugin.Reason.PACKAGE
            // 损坏的清单可能指向另一个插件，管理操作只能信任仓库里的身份。
            return unavailable(reason)
        }
        val state = try {
            pluginState.readSnapshot(record.pluginId)
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            logFailure("Plugin/${record.pluginId}", error) { "无法读取插件启用和搜索状态" }
            return unavailable(UnavailablePlugin.Reason.STATE)
        }
        val enabled = state[DISABLED_KEY] != "true"
        return InstalledPlugin(
            manifest = manifest,
            enabled = enabled,
            globalSearch = state[GLOBAL_SEARCH_DISABLED_KEY] != "true",
            health = if (enabled) SourceHealth.OK else SourceHealth.DISABLED,
            installPath = directory.toString(),
            sourceUrl = record.sourceUrl,
            sourceRef = record.sourceRef,
            releaseOrigin = record.releaseOrigin,
            npmOrigin = npmOrigin,
        )
    }

    /** 从新版本目录启动独立会话，确认入口模块能加载且默认导出符合会话契约。 */
    private suspend fun verify(record: PluginVersionRecord): Boolean = runCatchingCancellable {
        val directory = installer.installedDirectory(record.pluginId, record.installPath)
        val manifest = readManifest(directory)
        val entry = PluginManifestValidator.entryFile(manifest, directory, fileSystem)
        val source = fileSystem.read(entry) { readUtf8() }
        // 安装器的生命周期覆盖多次设置修改，入口校验开始时才获取当前设置。
        val execution = executionSettings()
        val session = PluginSession(
            pluginId = record.pluginId,
            entrySource = source,
            entryName = manifest.entry,
            callTimeout = execution.timeout,
            httpClientFactory = httpClientFactory,
            permissions = manifest.permissions,
            maxExecutionSteps = execution.maxSteps,
            readAsset = { relativePath -> readPackageAsset(directory, relativePath) },
        )
        try {
            session.initializeForVerification()
            val capabilities = manifest.capabilities
            val requiredMethods = buildList {
                if (capabilities.search || capabilities.globalSearch) add("search")
                if (manifest.channels.isNotEmpty()) add("getChannel")
                if (capabilities.home) add("home")
                if (capabilities.catalog) {
                    add("catalogConfig")
                    add("catalog")
                }
                // 静态 settings 由宿主生成表单，pages 显式声明的页面由插件提供。
                if (manifest.pages.isNotEmpty()) add("getPage")
            }
            val missingMethods = session.missingMethods(requiredMethods)
            if (missingMethods.isNotEmpty()) {
                throw InstallException(
                    InstallErrorCode.VERIFY_FAILED,
                    "请在插件入口的默认导出中提供可调用方法 ${missingMethods.joinToString("、")}",
                )
            }
            true
        } finally {
            session.close()
        }
    }.getOrElse { error ->
        if (error is InstallException) throw error
        if (error is PluginError.Timeout) {
            throw InstallException(InstallErrorCode.VERIFY_FAILED, error.message.orEmpty(), error)
        }
        false
    }

    private fun readManifest(directory: Path): PluginManifest {
        val path = directory / MANIFEST_NAME
        fileSystem.checkPackagePath(path)
        val text = fileSystem.read(path) { readUtf8() }
        return json.decodeFromString(PluginManifest.serializer(), text)
    }

    /** 使用入口文件相同的路径约束，按实际读到的字节限制资源大小。 */
    private suspend fun readPackageAsset(directory: Path, relativePath: String): ByteArray? = withContext(Dispatchers.IO) {
        val path = try {
            directory.resolve(packageRelativePath(relativePath, "asset"), normalize = true)
        } catch (_: InstallException) {
            nativeArgument("插件资源路径无效")
        }
        if (fileSystem.metadataOrNull(path)?.isRegularFile != true) return@withContext null
        try {
            fileSystem.checkPackagePath(path)
        } catch (_: InstallException) {
            nativeArgument("插件资源必须位于当前包内")
        }
        fileSystem.read(path) {
            if (request(NATIVE_BYTES_LIMIT.toLong() + 1)) nativeLimit("插件资源超过 8 MiB")
            readByteArray()
        }
    }

    /** 从本次安装返回的版本读取清单，避免把另一轮安装激活的版本显示为本次结果。 */
    internal fun installedFromOutcome(outcome: InstallOutcome): InstalledPlugin = when (outcome) {
        is InstallOutcome.Success -> when (val entry = readInstallation(outcome.record)) {
            is InstalledPlugin -> entry
            is UnavailablePlugin -> throw InstallException(
                InstallErrorCode.IO,
                if (entry.reason == UnavailablePlugin.Reason.STATE) {
                    "插件文件已安装，但无法读取开关状态。请在插件源中选择“重置开关”。"
                } else "无法读取已安装的插件，请到插件源中查看并处理。",
            )
        }
        is InstallOutcome.Failure -> throw InstallException(outcome.code, outcome.message)
    }

    private companion object {
        const val MANIFEST_NAME = "plugin.json"
        const val DISABLED_KEY = "disabled"
        const val GLOBAL_SEARCH_DISABLED_KEY = "globalSearchDisabled"
    }
}
