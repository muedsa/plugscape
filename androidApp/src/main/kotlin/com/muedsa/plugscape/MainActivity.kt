package com.muedsa.plugscape

import android.content.ActivityNotFoundException
import android.content.ContentResolver
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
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
import com.muedsa.plugscape.core.logFailure
import com.muedsa.plugscape.core.runCatchingCancellable
import com.muedsa.plugscape.plugin.runtime.AcceleratorSettings
import com.muedsa.plugscape.plugin.runtime.DefaultPluginManager
import com.muedsa.plugscape.plugin.runtime.PluginUninstaller
import com.muedsa.plugscape.plugin.runtime.DownloadUrlResolver
import com.muedsa.plugscape.plugin.runtime.content.DandanplayService
import com.muedsa.plugscape.plugin.runtime.content.PluginContentService
import com.muedsa.plugscape.plugin.runtime.content.SearchCoordinator
import com.muedsa.plugscape.plugin.runtime.createAppHttpClient
import com.muedsa.plugscape.plugin.runtime.db.SqlFavoriteStore
import com.muedsa.plugscape.plugin.runtime.db.SqlWatchStore
import com.muedsa.plugscape.plugin.runtime.install.InstallErrorCode
import com.muedsa.plugscape.plugin.runtime.install.InstallException
import com.muedsa.plugscape.plugin.runtime.install.InstallOutcome
import com.muedsa.plugscape.plugin.runtime.install.NpmPluginInstallService
import com.muedsa.plugscape.plugin.runtime.install.NpmRegistryClient
import com.muedsa.plugscape.plugin.runtime.install.NpmUpdateChecker
import com.muedsa.plugscape.plugin.runtime.install.PackageDownloadResult
import com.muedsa.plugscape.plugin.runtime.install.PluginPackageDownloader
import com.muedsa.plugscape.plugin.runtime.install.PluginUpdateTarget
import com.muedsa.plugscape.plugin.runtime.install.ReleasePluginService
import com.muedsa.plugscape.plugin.runtime.install.SqlPluginVersionStore
import com.muedsa.plugscape.plugin.runtime.update.CoroutineUpdateScheduler
import com.muedsa.plugscape.plugin.runtime.update.PluginUpdateCoordinator
import com.muedsa.plugscape.plugin.runtime.update.ReleaseUpdateChecker
import com.muedsa.plugscape.plugin.runtime.update.SqlPluginUpdateStore
import com.muedsa.plugscape.input.rememberPhoneTextInput
import com.muedsa.plugscape.ui.App
import com.muedsa.plugscape.ui.screens.sources.OpenedPluginZipDialog
import java.io.File
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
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

            /** 安装和手动检查共用忙碌状态。使用计数保留并发任务的状态，任务取消时也会归还计数。 */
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
            LaunchedEffect(contentService, sources) { contentService.releaseInactiveSessions() }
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

            /** 两个本地入口共用安装器。用独立缓存文件承接内容 URI，结束或取消后清理。 */
            fun installPluginZip(uri: Uri, onResult: (String) -> Unit = {}) {
                launchChecking {
                    message = null
                    val result = runCatchingCancellable {
                        val installed = withContext(Dispatchers.IO) {
                            val file = File.createTempFile("plugin-", ".zip", cacheDir)
                            try {
                                contentResolver.openInputStream(uri)?.use { input ->
                                    file.outputStream().use { output -> input.copyTo(output) }
                                } ?: error("无法读取所选文件")
                                manager.installFromZip(file.absolutePath)
                            } finally {
                                file.delete()
                            }
                        }
                        refresh()
                        "已安装 ${installed.manifest.name} ${installed.version}"
                    }.getOrElse { error ->
                        if (error !is InstallException) {
                            logFailure("PluginInstall", error) { "导入本地插件文件失败" }
                        }
                        "安装失败：${error.message}"
                    }
                    message = result
                    onResult(result)
                }
            }

            val installLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.OpenDocument(),
            ) { uri ->
                if (uri != null) installPluginZip(uri)
            }

            App(
                watchStore = watchStore,
                favoriteStore = favoriteStore,
                isTv = isTv,
                phoneTextInput = if (isTv) rememberPhoneTextInput(this@MainActivity) else null,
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
                onInstallFromFile = if (canPickFile) {
                    {
                        try {
                            installLauncher.launch(
                                arrayOf("application/zip", "application/octet-stream"),
                            )
                        } catch (_: ActivityNotFoundException) {
                            message = "系统没有文件选择器，请改用 URL 安装"
                        }
                    }
                } else {
                    null
                },
                onInstallFromUrl = { rawUrl ->
                    val url = rawUrl.trim()
                    if (!url.startsWith("https://")) {
                        message = "仅支持 https 的插件 zip URL"
                    } else {
                        launchChecking {
                            message = null
                            val file = File(cacheDir, "plugin-url-${System.currentTimeMillis()}.zip")
                            message = try {
                                when (
                                    val download = withContext(Dispatchers.IO) {
                                        PluginPackageDownloader(installHttpClient).download(url, file.absolutePath)
                                    }
                                ) {
                                    is PackageDownloadResult.Failure ->
                                        "下载失败：${download.message}"

                                    is PackageDownloadResult.Success -> {
                                        val installed = withContext(Dispatchers.IO) {
                                            manager.installFromZip(download.path)
                                        }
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
                        val outcome = withContext(Dispatchers.IO) {
                            NpmPluginInstallService(
                                registry = npmRegistry,
                                downloader = PluginPackageDownloader(
                                    client = installHttpClient,
                                    resolver = DownloadUrlResolver(settings.toAccelerator()),
                                ),
                                installer = manager.installer(),
                                cacheDir = cacheDir.absolutePath,
                            ).install(packageName, settings.npmRegistry, version)
                        }
                        message = when (outcome) {
                            is InstallOutcome.Success -> {
                                refresh()
                                "已安装 ${outcome.record.version}"
                            }

                            is InstallOutcome.Failure -> "安装失败：${outcome.message}"
                        }
                    }
                },
                onCheckUpdates = {
                    launchChecking {
                        message = null
                        coordinator.check(allowBeta = settings.allowBetaUpdates)
                        refresh()
                        message = "检查完成：${updates.size} 个可更新"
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
                                        InstallOutcome.Failure(InstallErrorCode.IO, "缺少 NPM tarball 信息")
                                    } else {
                                        withContext(Dispatchers.IO) {
                                            NpmPluginInstallService(
                                                registry = npmRegistry,
                                                downloader = PluginPackageDownloader(
                                                    client = installHttpClient,
                                                    resolver = DownloadUrlResolver(settings.toAccelerator()),
                                                ),
                                                installer = manager.installer(),
                                                cacheDir = cacheDir.absolutePath,
                                            ).installResolved(
                                                tarballUrl = tarball,
                                                integrity = state.latestIntegrity,
                                                version = latestVersion,
                                                expectedUpdate = update,
                                            )
                                        }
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
                searchGateway = searchCoordinator,
            )

            pendingPluginZip?.let { uri ->
                OpenedPluginZipDialog(
                    isTv = isTv,
                    onDismiss = { pendingPluginZip = null },
                    onInstall = {
                        pendingPluginZip = null
                        Toast.makeText(this@MainActivity, "正在安装插件…", Toast.LENGTH_SHORT).show()
                        // 外部入口可以出现在任意页面，安装结果也要在当前页面可见。
                        installPluginZip(uri) { result ->
                            Toast.makeText(this@MainActivity, result, Toast.LENGTH_LONG).show()
                        }
                    },
                )
            }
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
