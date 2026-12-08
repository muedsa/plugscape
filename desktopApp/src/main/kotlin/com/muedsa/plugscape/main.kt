package com.muedsa.plugscape

import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import co.touchlab.kermit.Logger
import com.muedsa.plugscape.core.AppSettings
import com.muedsa.plugscape.core.logFailure
import com.muedsa.plugscape.core.runCatchingCancellable
import com.muedsa.plugscape.desktop.resources.Res
import com.muedsa.plugscape.desktop.resources.plugscape_icon
import com.muedsa.plugscape.player.DesktopPlaybackConfig
import com.muedsa.plugscape.player.resolveDesktopShaderFiles
import com.muedsa.plugscape.plugin.runtime.AcceleratorSettings
import com.muedsa.plugscape.plugin.runtime.DefaultPluginManager
import com.muedsa.plugscape.plugin.runtime.PluginUninstaller
import com.muedsa.plugscape.plugin.runtime.DownloadUrlResolver
import com.muedsa.plugscape.plugin.runtime.PluginRuntimeSmoke
import com.muedsa.plugscape.plugin.runtime.content.DandanplayService
import com.muedsa.plugscape.plugin.runtime.content.PluginContentService
import com.muedsa.plugscape.plugin.runtime.content.SearchCoordinator
import com.muedsa.plugscape.plugin.runtime.createAppHttpClient
import com.muedsa.plugscape.plugin.runtime.db.PluginDatabase
import com.muedsa.plugscape.plugin.runtime.db.SqlFavoriteStore
import com.muedsa.plugscape.plugin.runtime.db.SqlWatchStore
import com.muedsa.plugscape.plugin.runtime.install.InstallErrorCode
import com.muedsa.plugscape.plugin.runtime.install.InstallException
import com.muedsa.plugscape.plugin.runtime.install.InstallOutcome
import com.muedsa.plugscape.plugin.runtime.install.NpmPluginInstallService
import com.muedsa.plugscape.plugin.runtime.install.NpmRegistryClient
import com.muedsa.plugscape.plugin.runtime.install.NpmUpdateChecker
import com.muedsa.plugscape.plugin.runtime.install.PluginPackageDownloader
import com.muedsa.plugscape.plugin.runtime.install.PackageDownloadResult
import com.muedsa.plugscape.plugin.runtime.install.PluginUpdateTarget
import com.muedsa.plugscape.plugin.runtime.install.ReleasePluginService
import com.muedsa.plugscape.plugin.runtime.install.SqlPluginVersionStore
import com.muedsa.plugscape.plugin.runtime.storage.PluginDataStores
import com.muedsa.plugscape.plugin.runtime.update.CoroutineUpdateScheduler
import com.muedsa.plugscape.plugin.runtime.update.PluginUpdateCoordinator
import com.muedsa.plugscape.plugin.runtime.update.ReleaseUpdateChecker
import com.muedsa.plugscape.plugin.runtime.update.SqlPluginUpdateStore
import com.muedsa.plugscape.ui.App
import java.awt.FileDialog
import java.awt.Frame
import java.io.File
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.painterResource

/** 桌面宿主入口。初始化本机数据目录和插件服务，在 Compose 窗口中把平台能力交给共享 UI。 */
fun main() {
    val dataDir = defaultDataDir()
    installDesktopLogging(File(dataDir))

    val status = runBlockingSmoke()

    File(dataDir).mkdirs()
    val shaderDirectory = File(dataDir, "shaders").apply { mkdirs() }.absolutePath
    val driver = JdbcSqliteDriver("jdbc:sqlite:${File(dataDir, "plugscape.db").absolutePath}")
    val database = PluginDatabase(driver)
    initializeSchema(driver, database)
    val protection = desktopPluginDataProtection(dataDir)
    val watchStore = SqlWatchStore(database, imageProtection = protection, requireInstalledSource = true)
    val favoriteStore = SqlFavoriteStore(database, imageProtection = protection, requireInstalledSource = true)

    val settingsStore = DesktopSettingsStore(File(dataDir, "settings.properties"))
    val settingsState = MutableStateFlow(settingsStore.load())
    val httpClientFactory = { createAppHttpClient { settingsState.value.httpDebugLogging } }
    // 发行版服务负责关闭安装和更新共用的客户端。内容会话仍由各自的生命周期管理。
    val installHttpClient = httpClientFactory()
    val npmRegistry = NpmRegistryClient(installHttpClient)
    val manager = DefaultPluginManager(
        dataDir = dataDir,
        store = SqlPluginVersionStore(database),
        executionSettings = { settingsState.value.pluginExecution },
        httpClientFactory = httpClientFactory,
    )

    val releases = ReleasePluginService(
        installer = manager.installer(),
        cacheDir = "$dataDir/cache",
        settings = { settingsState.value.toAccelerator() },
        client = installHttpClient,
    )
    val coordinator = PluginUpdateCoordinator(
        manager = manager,
        store = SqlPluginUpdateStore(database),
        releaseChecker = ReleaseUpdateChecker(releases),
        npmChecker = NpmUpdateChecker(npmRegistry),
    )
    val dandanplay = DandanplayService.persistent(dataDir)
    val data = PluginDataStores.persistent(dataDir, protection)
    val uninstaller = PluginUninstaller(manager, data, coordinator, dandanplay)

    fun downloaderFor(settings: AppSettings): PluginPackageDownloader =
        PluginPackageDownloader(installHttpClient, DownloadUrlResolver(settings.toAccelerator()))

    application {
        DisposableEffect(releases, dandanplay) {
            onDispose {
                releases.close()
                dandanplay?.close()
            }
        }
        val scope = rememberCoroutineScope()
        val settings by settingsState.collectAsState()
        var sources by remember { mutableStateOf(manager.installed()) }
        var updates by remember { mutableStateOf(coordinator.availableUpdates(sources)) }
        var checksInProgress by remember { mutableIntStateOf(0) }
        var message by remember { mutableStateOf<String?>(null) }

        fun refresh() {
            sources = manager.installed()
            updates = coordinator.availableUpdates(sources)
        }

        fun updateSettings(update: AppSettings.() -> AppSettings) {
            val current = settingsState.value
            val saved = current.update()
            if (saved != current) {
                settingsStore.save(saved)
                settingsState.value = saved
            }
        }

        /** 安装和手动检查共用忙碌计数，最后一个任务结束或取消时才恢复空闲。 */
        fun launchChecking(block: suspend () -> Unit) {
            scope.launch {
                checksInProgress += 1
                try {
                    block()
                } finally {
                    checksInProgress -= 1
                }
            }
        }

        // 更新偏好变化时重建调度器，旧任务随组合销毁停止。
        val scheduler = remember(settings.autoCheckUpdates, settings.allowBetaUpdates) {
            CoroutineUpdateScheduler(
                scope = scope,
                startupDelay = 60.seconds,
                interval = 12.hours,
                onError = { error -> message = "自动检查失败：${error.message}" },
                check = {
                    coordinator.check(allowBeta = settings.allowBetaUpdates)
                    refresh()
                },
            )
        }
        LaunchedEffect(scheduler, settings.autoCheckUpdates) {
            if (settings.autoCheckUpdates) {
                scheduler.start()
            } else {
                scheduler.stop()
            }
        }
        DisposableEffect(scheduler) {
            onDispose { scheduler.stop() }
        }

        val execution = settings.pluginExecution
        // 引擎的步数预算在会话创建时确定。修改设置后回收旧会话，复用同一份插件数据仓库。
        val contentService = remember(execution) {
            PluginContentService(
                manager,
                executionSettings = execution,
                data = data,
                httpClientFactory = httpClientFactory,
                dandanplayGateway = dandanplay,
            )
        }
        val searchCoordinator = remember(contentService) {
            SearchCoordinator(manager, contentService, timeout = execution.timeout)
        }
        LaunchedEffect(contentService, sources) { contentService.releaseInactiveSessions() }
        LaunchedEffect(contentService) {
            try {
                awaitCancellation()
            } finally {
                contentService.close()
            }
        }

        Window(
            onCloseRequest = ::exitApplication,
            title = "Plugscape",
            icon = painterResource(Res.drawable.plugscape_icon),
        ) {
            App(
                status = status,
                watchStore = watchStore,
                favoriteStore = favoriteStore,
                sources = sources,
                updateVersions = updates.mapValues { it.value.latestVersion.orEmpty() },
                releaseUpdatesNeedingAsset = updates.mapNotNull { (id, update) ->
                    update.releaseToSelect?.let { id to it }
                }.toMap(),
                checkingUpdates = checksInProgress > 0,
                updateMessage = message,
                settings = settings,
                onRemoveSource = { source ->
                    val pluginId = source.manifest.id
                    uninstaller.uninstall(pluginId, contentService) {
                        withContext(Dispatchers.Main.immediate) { updateSettings { withoutHomePlugin(pluginId) } }
                    }
                    refresh()
                    message = "已删除 ${source.manifest.name}"
                },
                onToggleSource = { pluginId, enabled ->
                    scope.launch {
                        runCatchingCancellable {
                            manager.setEnabled(pluginId, enabled)
                            if (!enabled) contentService.releaseSession(pluginId)
                            refresh()
                        }.onFailure { failure ->
                            logFailure("Plugin/$pluginId", failure) { "切换插件启用状态失败，目标状态 $enabled" }
                            message = "保存插件状态失败：${failure.message}"
                        }
                    }
                },
                onSetSourceGlobalSearch = { pluginId, enabled ->
                    manager.setGlobalSearch(pluginId, enabled)
                    refresh()
                },
                onCheckUpdates = {
                    launchChecking {
                        message = null
                        coordinator.check(allowBeta = settings.allowBetaUpdates)
                        refresh()
                        message = "检查完成：${updates.size} 个可更新"
                    }
                },
                onInstallFromFile = {
                    choosePluginZip()?.let { file ->
                        scope.launch {
                            message = null
                            message = runCatchingCancellable {
                                val installed = manager.installFromZip(file.absolutePath)
                                refresh()
                                "已安装 ${installed.manifest.name} ${installed.version}"
                            }.getOrElse { error ->
                                if (error !is InstallException) {
                                    logFailure("PluginInstall", error) { "从本地文件安装插件失败" }
                                }
                                "安装失败：${error.message}"
                            }
                        }
                    }
                },
                onInstallFromUrl = { rawUrl ->
                    val url = rawUrl.trim()
                    if (!url.startsWith("https://")) {
                        message = "仅支持 https 的插件 zip URL"
                    } else {
                        launchChecking {
                            message = null
                            val file = File(dataDir, "cache/url-${System.currentTimeMillis()}.zip")
                            message = try {
                                when (
                                    val download = downloaderFor(settings).download(
                                        url,
                                        file.absolutePath,
                                    )
                                ) {
                                    is PackageDownloadResult.Failure ->
                                        "下载失败：${download.message}"

                                    is PackageDownloadResult.Success -> {
                                        val installed = manager.installFromZip(download.path)
                                        refresh()
                                        "已安装 ${installed.manifest.name} ${installed.version}"
                                    }
                                }
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (error: Throwable) {
                                if (error !is InstallException) {
                                    logFailure("PluginInstall", error) { "从 URL 安装插件失败" }
                                }
                                "安装失败：${error.message}"
                            } finally {
                                file.delete()
                            }
                        }
                    }
                },
                releaseCatalog = releases,
                onInstallRelease = { asset, pluginId ->
                    launchChecking {
                        message = null
                        val outcome = releases.install(asset, expectedPluginId = pluginId)
                        message = when (outcome) {
                            is InstallOutcome.Success -> {
                                refresh()
                                "已安装 ${outcome.record.version}"
                            }

                            is InstallOutcome.Failure -> "安装失败：${outcome.message}"
                        }
                    }
                },
                onInstallNpm = { packageName, version ->
                    launchChecking {
                        message = null
                        val outcome = NpmPluginInstallService(
                            registry = npmRegistry,
                            downloader = downloaderFor(settings),
                            installer = manager.installer(),
                            cacheDir = "$dataDir/cache",
                        ).install(packageName, settings.npmRegistry, version)
                        message = when (outcome) {
                            is InstallOutcome.Success -> {
                                refresh()
                                "已安装 ${outcome.record.version}"
                            }

                            is InstallOutcome.Failure -> "安装失败：${outcome.message}"
                        }
                    }
                },
                onUpdateSource = { pluginId, asset ->
                    val state = updates[pluginId]
                    val latestVersion = state?.latestVersion
                    if (latestVersion == null || (asset != null && state.releaseUpdate == null)) {
                        message = "没有可用的更新信息，请重新检查更新"
                    } else {
                        val update = PluginUpdateTarget(pluginId, latestVersion)
                        launchChecking {
                            val outcome = when (state.sourceKind) {
                                "RELEASE" -> releases.installUpdate(state, asset)

                                "NPM" -> {
                                    val tarball = state.latestUrl
                                    if (tarball == null) {
                                        InstallOutcome.Failure(
                                            InstallErrorCode.IO,
                                            "缺少 NPM tarball 信息",
                                        )
                                    } else {
                                        NpmPluginInstallService(
                                            registry = npmRegistry,
                                            downloader = downloaderFor(settings),
                                            installer = manager.installer(),
                                            cacheDir = "$dataDir/cache",
                                        ).installResolved(
                                            tarballUrl = tarball,
                                            integrity = state.latestIntegrity,
                                            version = latestVersion,
                                            expectedUpdate = update,
                                        )
                                    }
                                }

                                else -> InstallOutcome.Failure(InstallErrorCode.IO, "缺少发布附件或 npm 更新来源")
                            }
                            message = when (outcome) {
                                is InstallOutcome.Success -> {
                                    refresh()
                                    "已更新 ${outcome.record.version}"
                                }

                                is InstallOutcome.Failure -> "更新失败：${outcome.message}"
                            }
                        }
                    }
                },
                onUpdateSettings = ::updateSettings,
                sourceGateway = contentService,
                pageGateway = contentService,
                dandanplayGateway = dandanplay,
                desktopPlaybackConfig = DesktopPlaybackConfig(settings.desktopPlayback, shaderDirectory) { names ->
                    resolveDesktopShaderFiles(shaderDirectory, names)
                },
                searchGateway = searchCoordinator,
            )
        }
    }
}

private fun AppSettings.toAccelerator(): AcceleratorSettings = AcceleratorSettings(
    githubEnabled = githubAcceleratorEnabled,
    githubPrefix = githubAcceleratorPrefix,
    npmEnabled = npmMirrorEnabled,
    npmRegistry = npmRegistry,
)

/** 新库的表结构和 SQLite 版本号在同一个事务内提交。 */
private fun initializeSchema(driver: JdbcSqliteDriver, database: PluginDatabase) {
    val schema = PluginDatabase.Schema
    database.transaction {
        driver.getConnection().createStatement().use { statement ->
            val version = statement.executeQuery("PRAGMA user_version").use { result ->
                check(result.next())
                result.getLong(1)
            }
            if (version == schema.version) return@transaction
            check(version == 0L) {
                "数据库版本 $version 与当前版本 ${schema.version} 不兼容。请清除开发数据库后重启。"
            }
            schema.create(driver).value
            statement.execute("PRAGMA user_version = ${schema.version}")
        }
    }
}

/** 窗口打开前检查内置插件。界面显示简短提示，检查细节写入日志。 */
private fun runBlockingSmoke(): String = kotlinx.coroutines.runBlocking {
    runCatchingCancellable { PluginRuntimeSmoke().run() }
        .fold(
            onSuccess = { result ->
                Logger.i(tag = "Plugscape/Desktop") {
                    "内置插件启动检查通过，作品 ${result.detailTitle}，播放地址 ${result.playUrl}"
                }
                "准备就绪"
            },
            onFailure = { failure ->
                logFailure("Desktop", failure) { "内置插件启动检查失败" }
                "插件启动时遇到问题"
            },
        )
}

private fun choosePluginZip(): File? {
    val dialog = FileDialog(null as Frame?, "选择插件 zip", FileDialog.LOAD)
    dialog.setFilenameFilter { _, name -> name.endsWith(".zip", ignoreCase = true) }
    dialog.isVisible = true
    val name = dialog.file ?: return null
    return File(dialog.directory, name)
}

private fun defaultDataDir(): String {
    val isWindows = System.getProperty("os.name").orEmpty().startsWith("Windows")
    val appData = System.getenv("APPDATA")
    return if (isWindows && !appData.isNullOrBlank()) {
        File(appData, "Plugscape").absolutePath
    } else {
        File(System.getProperty("user.home"), ".plugscape").absolutePath
    }
}
