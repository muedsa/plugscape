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
import com.muedsa.plugscape.core.InstalledPlugin
import com.muedsa.plugscape.core.logFailure
import com.muedsa.plugscape.core.runCatchingCancellable
import com.muedsa.plugscape.desktop.resources.Res
import com.muedsa.plugscape.desktop.resources.plugscape_icon
import com.muedsa.plugscape.player.DesktopPlaybackConfig
import com.muedsa.plugscape.player.resolveDesktopShaderFiles
import com.muedsa.plugscape.plugin.runtime.AcceleratorSettings
import com.muedsa.plugscape.plugin.runtime.DefaultPluginManager
import com.muedsa.plugscape.plugin.runtime.PluginUninstaller
import com.muedsa.plugscape.plugin.runtime.PluginRuntimeSmoke
import com.muedsa.plugscape.plugin.runtime.content.DandanplayService
import com.muedsa.plugscape.plugin.runtime.content.PluginContentService
import com.muedsa.plugscape.plugin.runtime.content.SearchCoordinator
import com.muedsa.plugscape.plugin.runtime.createAppHttpClient
import com.muedsa.plugscape.plugin.runtime.db.PluginDatabase
import com.muedsa.plugscape.plugin.runtime.db.SqlFavoriteStore
import com.muedsa.plugscape.plugin.runtime.db.SqlWatchStore
import com.muedsa.plugscape.plugin.runtime.install.NpmRegistryClient
import com.muedsa.plugscape.plugin.runtime.install.NpmUpdateChecker
import com.muedsa.plugscape.plugin.runtime.install.PluginInstallService
import com.muedsa.plugscape.plugin.runtime.install.ReleasePluginService
import com.muedsa.plugscape.plugin.runtime.install.SqlPluginVersionStore
import com.muedsa.plugscape.plugin.runtime.storage.PluginDataStores
import com.muedsa.plugscape.plugin.runtime.update.AppUpdateService
import com.muedsa.plugscape.plugin.runtime.update.AppUpdateTarget
import com.muedsa.plugscape.plugin.runtime.update.CoroutineUpdateScheduler
import com.muedsa.plugscape.plugin.runtime.update.PluginUpdateCoordinator
import com.muedsa.plugscape.plugin.runtime.update.ReleaseUpdateChecker
import com.muedsa.plugscape.plugin.runtime.update.SqlPluginUpdateStore
import com.muedsa.plugscape.ui.App
import com.muedsa.plugscape.ui.screens.settings.AppDataDirectory
import com.muedsa.plugscape.ui.screens.settings.AppLogHistory
import com.muedsa.plugscape.ui.screens.sources.PluginZipImport
import java.awt.Desktop
import java.awt.FileDialog
import java.awt.Frame
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.painterResource

/** 桌面宿主入口。初始化本机数据目录和插件服务，在 Compose 窗口中把平台能力交给共享 UI。 */
fun main() {
    val dataDir = defaultDataDir()
    val logs = DesktopLogFiles(File(dataDir))
    installDesktopLogging(logs)

    val status = runBlockingSmoke()

    File(dataDir).mkdirs()
    val dataDirectory = AppDataDirectory(
        path = dataDir,
        logs = AppLogHistory(DesktopLogFiles.RetentionDays, DesktopLogFiles.HistoryLimitMiB) {
            logs.clean(clearAll = true)
        },
        open = { openDataDirectory(File(dataDir)) },
    )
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
    val installer = PluginInstallService(
        manager = manager,
        releases = releases,
        npmRegistry = npmRegistry,
        client = installHttpClient,
        cacheDir = "$dataDir/cache",
        settings = { settingsState.value.toAccelerator() },
        accelerateZipUrls = true,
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

    application {
        // 首次进入应用时在后台清理一次。目录或单个日志不可写时保留文件，不影响窗口启动。
        LaunchedEffect(logs) {
            runCatchingCancellable { logs.clean() }
                .onSuccess { result ->
                    if (result.failures > 0) logFailure("Desktop") { "有 ${result.failures} 个历史日志文件无法清理" }
                }
                .onFailure { failure -> logFailure("Desktop", failure) { "自动清理历史日志失败" } }
        }
        DisposableEffect(releases, dandanplay) {
            onDispose {
                releases.close()
                dandanplay?.close()
            }
        }
        val scope = rememberCoroutineScope()
        val appUpdater = remember {
            val target = desktopUpdateTarget()
            AppUpdateService(
                currentVersion = desktopAppVersion(),
                target = target,
                client = installHttpClient,
                // MSI 放在系统临时目录以便系统回收。安装前会再次校验文件，缓存失效时可重新下载。
                cacheDir = File(System.getProperty("java.io.tmpdir"), "Plugscape/app-updates").absolutePath,
                accelerator = { settingsState.value.toAccelerator() },
                handOff = if (target == AppUpdateTarget.WINDOWS_X64) {
                    { path, _ ->
                        val handoff = openWindowsAppInstaller(path)
                        exitApplication()
                        handoff
                    }
                } else null,
            )
        }
        val settings by settingsState.collectAsState()
        var inventory by remember { mutableStateOf(manager.inventory()) }
        var updates by remember {
            mutableStateOf(coordinator.availableUpdates(inventory.installed, settingsState.value.allowBetaUpdates))
        }
        var checksInProgress by remember { mutableIntStateOf(0) }
        // 自动检查恢复成功时只清除检查提示，保留删除插件或切换状态的操作反馈。
        var checkMessage by remember { mutableStateOf<String?>(null) }
        var managementMessage by remember { mutableStateOf<String?>(null) }
        var pickedZip by remember { mutableStateOf<PluginZipImport?>(null) }

        fun refreshUpdates() {
            updates = coordinator.availableUpdates(inventory.installed, settingsState.value.allowBetaUpdates)
        }

        fun refresh() {
            inventory = manager.inventory()
            refreshUpdates()
        }

        suspend fun refreshAfterInstall(install: suspend () -> InstalledPlugin): InstalledPlugin =
            // 重装可能已恢复包文件，但开关快照仍损坏。失败时也刷新管理页，显示剩余的修复操作。
            runCatchingCancellable { install() }.also { refresh() }.getOrThrow()

        fun updateSettings(update: AppSettings.() -> AppSettings) {
            val current = settingsState.value
            val saved = current.update()
            if (saved != current) {
                settingsStore.save(saved)
                settingsState.value = saved
                if (saved.allowBetaUpdates != current.allowBetaUpdates) refreshUpdates()
            }
        }

        /** 手动检查始终反馈本轮结果，读取安装记录或刷新列表失败时也要结束忙碌状态。 */
        fun checkPluginUpdates() {
            scope.launch {
                checksInProgress += 1
                managementMessage = null
                checkMessage = null
                try {
                    checkMessage = runCatchingCancellable {
                        val summary = coordinator.check(allowBeta = settingsState.value.allowBetaUpdates)
                        refresh()
                        summary.message()
                    }.getOrElse { failure ->
                        logFailure("PluginUpdate", failure) { "手动检查插件更新失败" }
                        "检查插件更新失败，请稍后重试"
                    }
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
                onError = {
                    if (checksInProgress == 0) checkMessage = "自动检查插件更新失败，请稍后重试"
                },
                check = {
                    val summary = coordinator.check(allowBeta = settings.allowBetaUpdates)
                    refresh()
                    if (checksInProgress == 0) checkMessage = summary.automaticFailureMessage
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
        LaunchedEffect(contentService, inventory) { contentService.releaseInactiveSessions() }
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
                startupNotice = settingsStore.recovery?.message,
                watchStore = watchStore,
                favoriteStore = favoriteStore,
                inventory = inventory,
                updateVersions = updates.mapValues { it.value.latestVersion.orEmpty() },
                releaseUpdatesNeedingAsset = updates.mapNotNull { (id, update) ->
                    update.releaseToSelect?.let { id to it }
                }.toMap(),
                checkingUpdates = checksInProgress > 0,
                updateMessage = managementMessage ?: checkMessage,
                settings = settings,
                appUpdater = appUpdater,
                dataDirectory = dataDirectory,
                onRecoverSourceState = { pluginId ->
                    manager.recoverPluginState(pluginId)
                    refresh()
                },
                onRemoveSource = { source ->
                    val pluginId = source.pluginId
                    uninstaller.uninstall(pluginId, contentService) {
                        withContext(Dispatchers.Main.immediate) { updateSettings { withoutHomePlugin(pluginId) } }
                    }
                    refresh()
                    managementMessage = "已删除 ${source.name}"
                },
                onToggleSource = { pluginId, enabled ->
                    scope.launch {
                        runCatchingCancellable {
                            manager.setEnabled(pluginId, enabled)
                            if (!enabled) contentService.releaseSession(pluginId)
                            refresh()
                        }.onFailure { failure ->
                            logFailure("Plugin/$pluginId", failure) { "切换插件启用状态失败，目标状态 $enabled" }
                            managementMessage = "保存插件状态失败：${failure.message}"
                        }
                    }
                },
                onSetSourceGlobalSearch = { pluginId, enabled ->
                    manager.setGlobalSearch(pluginId, enabled)
                    refresh()
                },
                onCheckUpdates = ::checkPluginUpdates,
                onPickPluginZip = {
                    choosePluginZip(window)?.let { file ->
                        pickedZip = PluginZipImport(
                            install = { pluginId, progress ->
                                refreshAfterInstall { installer.installZip(file.absolutePath, pluginId, progress) }
                            },
                            onHandled = { pickedZip = null },
                        )
                    }
                },
                pendingPluginZip = pickedZip,
                onInstallFromUrl = { url, pluginId, progress ->
                    refreshAfterInstall { installer.installUrl(url, pluginId, progress) }
                },
                releaseCatalog = releases,
                onInstallRelease = { asset, pluginId, progress ->
                    refreshAfterInstall { installer.installRelease(asset, pluginId, progress) }
                },
                onInstallNpm = { packageName, version, pluginId, progress ->
                    refreshAfterInstall { installer.installNpm(packageName, version, pluginId, progress) }
                },
                npmInstallRegistry = installer.resolveNpmInstallRegistry(),
                onUpdateSource = { pluginId, asset, progress ->
                    refreshAfterInstall {
                        // 按点击时的设置和安装来源重查，避免使用已过期的界面候选。
                        val candidate = manager.installed(pluginId)?.let {
                            coordinator.availableUpdate(it, settingsState.value.allowBetaUpdates)
                        }
                        installer.installUpdate(candidate, asset, progress)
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

private fun choosePluginZip(owner: Frame): File? {
    val dialog = FileDialog(owner, "选择插件 zip", FileDialog.LOAD)
    return try {
        dialog.setFilenameFilter { _, name -> name.endsWith(".zip", ignoreCase = true) }
        dialog.isVisible = true
        dialog.file?.let { File(dialog.directory, it) }
    } finally {
        dialog.dispose()
    }
}

/** 系统文件管理器可能需要冷启动，避免阻塞 Compose 窗口的事件线程。 */
private suspend fun openDataDirectory(directory: File): Unit = withContext(Dispatchers.IO) {
    check(directory.isDirectory) { "应用数据目录不可用" }
    val desktop = if (Desktop.isDesktopSupported()) Desktop.getDesktop() else null
    if (desktop?.isSupported(Desktop.Action.OPEN) == true) {
        desktop.open(directory)
        return@withContext
    }

    // 部分 Linux 桌面没有 AWT 的 GTK 集成，仍可通过 xdg-open 使用默认文件管理器。
    check(System.getProperty("os.name").equals("Linux", ignoreCase = true)) { "系统不支持打开目录" }
    val process = ProcessBuilder("xdg-open", directory.absolutePath).inheritIO().start()
    // 有些文件管理器会一直占用启动进程。只检查立即返回的失败，不等待用户关闭窗口。
    if (process.waitFor(2, TimeUnit.SECONDS)) {
        check(process.exitValue() == 0) { "xdg-open 退出码 ${process.exitValue()}" }
    }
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
