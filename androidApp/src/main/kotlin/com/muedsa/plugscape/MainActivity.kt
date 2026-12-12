package com.muedsa.plugscape

import android.content.ActivityNotFoundException
import android.content.ContentResolver
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.tooling.preview.Preview
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import com.muedsa.plugscape.core.AppSettings
import com.muedsa.plugscape.core.InstalledPlugin
import com.muedsa.plugscape.core.PluginInstallProgress
import com.muedsa.plugscape.core.PluginInstallProgressListener
import com.muedsa.plugscape.core.logFailure
import com.muedsa.plugscape.core.runCatchingCancellable
import com.muedsa.plugscape.plugin.runtime.AcceleratorSettings
import com.muedsa.plugscape.plugin.runtime.DefaultPluginManager
import com.muedsa.plugscape.plugin.runtime.PluginUninstaller
import com.muedsa.plugscape.plugin.runtime.content.DandanplayService
import com.muedsa.plugscape.plugin.runtime.content.PluginContentService
import com.muedsa.plugscape.plugin.runtime.content.SearchCoordinator
import com.muedsa.plugscape.plugin.runtime.createAppHttpClient
import com.muedsa.plugscape.plugin.runtime.db.SqlFavoriteStore
import com.muedsa.plugscape.plugin.runtime.db.SqlWatchStore
import com.muedsa.plugscape.plugin.runtime.install.InstallException
import com.muedsa.plugscape.plugin.runtime.install.NpmRegistryClient
import com.muedsa.plugscape.plugin.runtime.install.NpmUpdateChecker
import com.muedsa.plugscape.plugin.runtime.install.PluginInstallService
import com.muedsa.plugscape.plugin.runtime.install.ReleasePluginService
import com.muedsa.plugscape.plugin.runtime.install.SqlPluginVersionStore
import com.muedsa.plugscape.plugin.runtime.update.AppUpdateService
import com.muedsa.plugscape.plugin.runtime.update.AppUpdateTarget
import com.muedsa.plugscape.plugin.runtime.update.CoroutineUpdateScheduler
import com.muedsa.plugscape.plugin.runtime.update.PluginUpdateCoordinator
import com.muedsa.plugscape.plugin.runtime.update.ReleaseUpdateChecker
import com.muedsa.plugscape.plugin.runtime.update.SqlPluginUpdateStore
import com.muedsa.plugscape.input.rememberPhoneTextInput
import com.muedsa.plugscape.ui.App
import com.muedsa.plugscape.ui.screens.sources.PluginZipImport
import java.io.File
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Android 宿主入口。组装插件服务，统一处理应用内文件选择和文件管理器打开请求。 */
class MainActivity : ComponentActivity() {
    private var pendingPluginZip by mutableStateOf<Uri?>(null)

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // 已打开应用时通过同一个 Activity 接收文件，保留当前导航和播放会话。
        intent.openedPluginZip()?.let { pendingPluginZip = it }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(PENDING_PLUGIN_ZIP, pendingPluginZip?.toString())
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // 先切换到正式主题，再让系统栏和 Compose 使用该主题初始化。
        installSplashScreen()
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)

        // 重建时只恢复待处理的文件，避免重新安装上一次已经处理过的启动 Intent。
        pendingPluginZip = if (savedInstanceState == null) {
            intent.openedPluginZip()
        } else {
            savedInstanceState.getString(PENDING_PLUGIN_ZIP)?.let(Uri::parse)
        }

        val isTv = (resources.configuration.uiMode and Configuration.UI_MODE_TYPE_MASK) ==
            Configuration.UI_MODE_TYPE_TELEVISION
        // 手机以竖屏进入应用。播放页接管方向，离开播放后恢复到这里设置的方向。
        if (!isTv) requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT

        val database = (application as PlugscapeApplication).database
        val watchStore = SqlWatchStore(database, imageProtection = androidPluginDataProtection, requireInstalledSource = true)
        val favoriteStore = SqlFavoriteStore(database, imageProtection = androidPluginDataProtection, requireInstalledSource = true)
        val settingsStore = AndroidSettingsStore(this)
        val settingsState = MutableStateFlow(settingsStore.load())
        val httpClientFactory = { createAppHttpClient { settingsState.value.httpDebugLogging } }
        // 安装和更新共用同一个客户端，随发行版服务一起释放。插件会话各自拥有客户端与 Cookie。
        val installHttpClient = httpClientFactory()
        val appUpdater = AppUpdateService(
            currentVersion = BuildConfig.VERSION_NAME,
            target = AppUpdateTarget.ANDROID,
            client = installHttpClient,
            cacheDir = File(cacheDir, "app-updates").absolutePath,
            accelerator = { settingsState.value.toAccelerator() },
            handOff = { path, version -> openAppUpdateInstaller(path, version) },
        )
        val npmRegistry = NpmRegistryClient(installHttpClient)
        val manager = DefaultPluginManager(
            dataDir = filesDir.absolutePath,
            store = SqlPluginVersionStore(database),
            executionSettings = { settingsState.value.pluginExecution },
            httpClientFactory = httpClientFactory,
        )
        val releases = ReleasePluginService(
            installer = manager.installer(),
            cacheDir = cacheDir.absolutePath,
            settings = { settingsState.value.toAccelerator() },
            client = installHttpClient,
        )
        val installer = PluginInstallService(
            manager = manager,
            releases = releases,
            npmRegistry = npmRegistry,
            client = installHttpClient,
            cacheDir = cacheDir.absolutePath,
            settings = { settingsState.value.toAccelerator() },
        )
        val coordinator = PluginUpdateCoordinator(
            manager = manager,
            store = SqlPluginUpdateStore(database),
            releaseChecker = ReleaseUpdateChecker(releases),
            npmChecker = NpmUpdateChecker(npmRegistry),
        )
        val dandanplay = DandanplayService.persistent(filesDir.absolutePath)
        val data = androidPluginData(this)
        val uninstaller = PluginUninstaller(manager, data, coordinator, dandanplay)

        setContent {
            DisposableEffect(releases, dandanplay) {
                onDispose {
                    releases.close()
                    dandanplay?.close()
                }
            }
            val scope = rememberCoroutineScope()
            val settings by settingsState.collectAsState()
            var inventory by remember { mutableStateOf(manager.inventory()) }
            var updates by remember {
                mutableStateOf(coordinator.availableUpdates(inventory.installed, settingsState.value.allowBetaUpdates))
            }
            var checksInProgress by remember { mutableIntStateOf(0) }
            // 自动检查恢复成功时只清除检查提示，保留删除插件或切换状态的操作反馈。
            var checkMessage by remember { mutableStateOf<String?>(null) }
            var managementMessage by remember { mutableStateOf<String?>(null) }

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
            // 将新限制应用到新会话，同时复用插件数据仓库以维持 Cookie 和设置的串行读写。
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

            val canPickFile = remember {
                Intent(Intent.ACTION_OPEN_DOCUMENT).apply { type = "*/*" }
                    .resolveActivity(packageManager) != null
            }

            /** 文件选择与外部打开共用同一个 URI 读取过程。每次重试使用新的临时文件。 */
            suspend fun installPluginZip(
                uri: Uri,
                expectedPluginId: String?,
                onProgress: PluginInstallProgressListener,
            ): InstalledPlugin =
                runCatchingCancellable {
                    refreshAfterInstall {
                        contentResolver.withPluginZip(uri, cacheDir) { file ->
                            onProgress(PluginInstallProgress.PreparingPackage)
                            installer.installZip(file.absolutePath, expectedPluginId, onProgress)
                        }
                    }
                }.onFailure { error ->
                    if (error !is InstallException) logFailure("PluginInstall", error) { "导入本地插件文件失败" }
                }.getOrThrow()

            var pickedZip by remember { mutableStateOf<PluginZipImport?>(null) }
            val installLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.OpenDocument(),
            ) { uri ->
                if (uri != null) pickedZip = PluginZipImport(
                    install = { pluginId, progress -> installPluginZip(uri, pluginId, progress) },
                    onHandled = { pickedZip = null },
                )
            }
            val openedUri = pendingPluginZip
            val openedZip = remember(openedUri) {
                openedUri?.let { uri ->
                    PluginZipImport(
                        install = { pluginId, progress -> installPluginZip(uri, pluginId, progress) },
                        onHandled = { if (pendingPluginZip == uri) pendingPluginZip = null },
                        requiresConfirmation = true,
                    )
                }
            }

            App(
                watchStore = watchStore,
                favoriteStore = favoriteStore,
                isTv = isTv,
                phoneTextInput = if (isTv) rememberPhoneTextInput(this@MainActivity) else null,
                inventory = inventory,
                updateVersions = updates.mapValues { it.value.latestVersion.orEmpty() },
                releaseUpdatesNeedingAsset = updates.mapNotNull { (id, update) ->
                    update.releaseToSelect?.let { id to it }
                }.toMap(),
                checkingUpdates = checksInProgress > 0,
                updateMessage = managementMessage ?: checkMessage,
                settings = settings,
                appUpdater = appUpdater,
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
                onPickPluginZip = if (canPickFile) {
                    {
                        try {
                            installLauncher.launch(
                                arrayOf("application/zip", "application/octet-stream"),
                            )
                        } catch (failure: ActivityNotFoundException) {
                            throw IllegalStateException("系统没有文件选择器，请改用 URL 安装", failure)
                        }
                    }
                } else {
                    null
                },
                pendingPluginZip = pickedZip ?: openedZip,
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
                onCheckUpdates = ::checkPluginUpdates,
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
                searchGateway = searchCoordinator,
            )

        }
    }
}

private const val PENDING_PLUGIN_ZIP = "pendingPluginZip"

/** 外部打开使用系统授予的内容 URI。安装器读取并验证 ZIP 与插件清单。 */
private fun Intent.openedPluginZip(): Uri? = data?.takeIf { uri ->
    action == Intent.ACTION_VIEW && uri.scheme == ContentResolver.SCHEME_CONTENT
}

private fun AppSettings.toAccelerator(): AcceleratorSettings = AcceleratorSettings(
    githubEnabled = githubAcceleratorEnabled,
    githubPrefix = githubAcceleratorPrefix,
    npmEnabled = npmMirrorEnabled,
    npmRegistry = npmRegistry,
)

@Preview
@Composable
fun AppAndroidPreview() {
    App()
}
