package com.muedsa.plugscape.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.muedsa.plugscape.core.AppSettings
import com.muedsa.plugscape.core.AppUpdateGateway
import com.muedsa.plugscape.core.DandanplayGateway
import com.muedsa.plugscape.core.EpisodeProgress
import com.muedsa.plugscape.core.FavoriteStore
import com.muedsa.plugscape.core.InstalledPlugin
import com.muedsa.plugscape.core.PluginInstallProgress
import com.muedsa.plugscape.core.PluginInstallProgressListener
import com.muedsa.plugscape.core.PluginInstallation
import com.muedsa.plugscape.core.PluginInventory
import com.muedsa.plugscape.core.PluginReleaseCatalog
import com.muedsa.plugscape.core.ReleaseAssetRef
import com.muedsa.plugscape.core.ReleaseRef
import com.muedsa.plugscape.core.ReleaseRepositoryRef
import com.muedsa.plugscape.core.SourceSearchGateway
import com.muedsa.plugscape.core.WatchStore
import com.muedsa.plugscape.core.logFailure
import com.muedsa.plugscape.core.runCatchingCancellable
import com.muedsa.plugscape.player.DesktopPlaybackConfig
import com.muedsa.plugscape.player.LocalDesktopPlaybackConfig
import com.muedsa.plugscape.plugin.api.PageResult
import com.muedsa.plugscape.plugin.api.PluginPageGateway
import com.muedsa.plugscape.plugin.api.PluginPageRef
import com.muedsa.plugscape.plugin.api.SourceGateway
import com.muedsa.plugscape.ui.components.LocalMediaImageLoader
import com.muedsa.plugscape.ui.components.PhoneInputHost
import com.muedsa.plugscape.ui.components.PhoneTextInput
import com.muedsa.plugscape.ui.components.rememberAppImageLoader
import com.muedsa.plugscape.ui.navigation.AppTab
import com.muedsa.plugscape.ui.navigation.DesktopBackPage
import com.muedsa.plugscape.ui.navigation.FocusRestoringScreen
import com.muedsa.plugscape.ui.navigation.ScreenLayers
import com.muedsa.plugscape.ui.navigation.StandardAppShell
import com.muedsa.plugscape.ui.navigation.TvAppShell
import com.muedsa.plugscape.ui.platform.PlatformBackHandler
import com.muedsa.plugscape.ui.screens.home.HomeScreen
import com.muedsa.plugscape.ui.screens.media.MediaRoute
import com.muedsa.plugscape.ui.screens.media.MediaTarget
import com.muedsa.plugscape.ui.screens.pages.PluginPageRoute
import com.muedsa.plugscape.ui.screens.pages.PluginSettingWrites
import com.muedsa.plugscape.ui.screens.search.SearchScreen
import com.muedsa.plugscape.ui.screens.settings.AppDataDirectory
import com.muedsa.plugscape.ui.screens.settings.SettingsScreen
import com.muedsa.plugscape.ui.screens.sources.InstallPluginDialog
import com.muedsa.plugscape.ui.screens.sources.OpenedPluginZipDialog
import com.muedsa.plugscape.ui.screens.sources.PluginBrowseScreen
import com.muedsa.plugscape.ui.screens.sources.PluginInstallAlertDialog
import com.muedsa.plugscape.ui.screens.sources.PluginInstallAttempt
import com.muedsa.plugscape.ui.screens.sources.PluginInstallOperation
import com.muedsa.plugscape.ui.screens.sources.PluginZipImport
import com.muedsa.plugscape.ui.screens.sources.SourcesScreen
import com.muedsa.plugscape.ui.theme.PlugscapeTheme
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds

/**
 * 共享界面入口，统一应用 [PlugscapeTheme]、一级导航、插件浏览和媒体页面。
 * 宿主注入内容、搜索和页面接口。插件页与媒体详情由同一个返回栈管理。
 * [onUpdateSettings] 将单项修改应用到宿主的最新快照，避免连续操作覆盖其他字段。
 * [npmInstallRegistry] 是宿主为新装 npm 插件解析出的实际查询地址。
 */
@Composable
fun App(
    status: String = "准备就绪",
    inventory: PluginInventory = PluginInventory(),
    updateVersions: Map<String, String> = emptyMap(),
    releaseUpdatesNeedingAsset: Map<String, ReleaseRef> = emptyMap(),
    checkingUpdates: Boolean = false,
    updateMessage: String? = null,
    settings: AppSettings = AppSettings(),
    appUpdater: AppUpdateGateway? = null,
    onToggleSource: (String, Boolean) -> Unit = { _, _ -> },
    onCheckUpdates: () -> Unit = {},
    onPickPluginZip: (() -> Unit)? = null,
    pendingPluginZip: PluginZipImport? = null,
    onInstallFromUrl: (suspend (
        url: String, expectedPluginId: String?, progress: PluginInstallProgressListener,
    ) -> InstalledPlugin)? = null,
    releaseCatalog: PluginReleaseCatalog? = null,
    onInstallRelease: (suspend (ReleaseAssetRef, String?, PluginInstallProgressListener) -> InstalledPlugin)? = null,
    onInstallNpm: (suspend (
        packageName: String, version: String?, expectedPluginId: String?, progress: PluginInstallProgressListener,
    ) -> InstalledPlugin)? = null,
    onUpdateSource: (suspend (String, ReleaseAssetRef?, PluginInstallProgressListener) -> InstalledPlugin)? = null,
    onUpdateSettings: (AppSettings.() -> AppSettings) -> Unit = {},
    sourceGateway: SourceGateway? = null,
    pageGateway: PluginPageGateway? = null,
    searchGateway: SourceSearchGateway? = null,
    isTv: Boolean = false,
    watchStore: WatchStore? = null,
    favoriteStore: FavoriteStore? = null,
    phoneTextInput: PhoneTextInput? = null,
    dandanplayGateway: DandanplayGateway? = null,
    desktopPlaybackConfig: DesktopPlaybackConfig? = null,
    onRemoveSource: (suspend (PluginInstallation) -> Unit)? = null,
    onRecoverSourceState: (suspend (String) -> Unit)? = null,
    onSetSourceGlobalSearch: (suspend (String, Boolean) -> Unit)? = null,
    npmInstallRegistry: String? = null,
    dataDirectory: AppDataDirectory? = null,
) {
    val scope = rememberCoroutineScope()
    val sources = inventory.installed
    LaunchedEffect(appUpdater, settings.autoCheckAppUpdates) {
        if (appUpdater == null || !settings.autoCheckAppUpdates) return@LaunchedEffect
        // 应用更新与插件调度独立，后台只检查可用版本，随当前宿主生命周期停止。
        delay(60.seconds)
        while (isActive) {
            appUpdater.check()
            delay(12.hours)
        }
    }
    val currentPageGateway by rememberUpdatedState(pageGateway)
    val pluginSettingWrites = remember(scope) { PluginSettingWrites(scope) { currentPageGateway } }
    val snackbarHostState = remember { SnackbarHostState() }
    val toggleSourceGlobalSearch: ((String, Boolean) -> Unit)? = onSetSourceGlobalSearch?.let { save ->
        { pluginId, enabled ->
            // 保存随 App 存活，切换到搜索页时可以完成正在写入的偏好。
            scope.launch {
                runCatchingCancellable { save(pluginId, enabled) }.onFailure { failure ->
                    logFailure("Plugin/$pluginId", failure) { "保存聚合搜索设置失败" }
                    snackbarHostState.currentSnackbarData?.dismiss()
                    snackbarHostState.showSnackbar("保存聚合搜索设置失败，请重试")
                }
            }
        }
    }
    var installRequest by rememberSaveable(stateSaver = RepairRequestSaver) { mutableStateOf<InstallRequest?>(null) }
    var installAttempt by remember { mutableStateOf<PluginInstallAttempt?>(null) }
    var stack by remember { mutableStateOf<List<BackStackEntry>>(emptyList()) }
    var tab by remember { mutableStateOf(AppTab.HOME) }
    val top = stack.lastOrNull()
    val baseActive = top == null
    val openInstall: (() -> Unit)? = if (
        onPickPluginZip != null || onInstallFromUrl != null || onInstallNpm != null ||
        (releaseCatalog != null && onInstallRelease != null)
    ) {
        { if (installRequest == null) installRequest = InstallRequest.New() }
    } else {
        null
    }
    val repositoriesToRebind = remember(sources, releaseCatalog, onInstallRelease != null) {
        if (releaseCatalog == null || onInstallRelease == null) {
            emptyMap()
        } else {
            sources.mapNotNull { plugin ->
                // 旧仓库安装有 ref，但还没有附件来源。仅为能识别平台和仓库的记录预填入口。
                val url = plugin.sourceUrl ?: return@mapNotNull null
                if (plugin.sourceRef == null || plugin.releaseOrigin != null) return@mapNotNull null
                releaseCatalog.providers.firstNotNullOfOrNull { releaseCatalog.parseRepository(it.id, url) }
                    ?.let { plugin.manifest.id to it }
            }.toMap()
        }
    }

    fun startInstall(initialProgress: PluginInstallProgress, install: PluginInstallOperation) {
        if (installAttempt?.isRunning == true) return
        val attempt = PluginInstallAttempt(initialProgress, install)
        installAttempt = attempt
        // 先进入 try/finally，首次读取刚开始就取消时也会清除本次弹窗。
        attempt.job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                attempt.run()
            } finally {
                if (installAttempt === attempt && attempt.isRunning) {
                    // 取消仍向上传播，避免为已经结束的任务保留进度弹窗。
                    installAttempt = null
                    installRequest = null
                }
            }
        }
    }

    fun dismissInstall() {
        val attempt = installAttempt
        if (attempt?.isRunning == true) return
        if (attempt == null) (installRequest as? InstallRequest.OpenedZip)?.zip?.onHandled?.invoke()
        installAttempt = null
        installRequest = null
    }

    LaunchedEffect(pendingPluginZip, installRequest, installAttempt) {
        val zip = pendingPluginZip ?: return@LaunchedEffect
        // 外部打开等待当前对话完成，系统文件选择则回到发起选择的安装表单。
        if (installAttempt != null) return@LaunchedEffect
        if (zip.requiresConfirmation) {
            if (installRequest == null) installRequest = InstallRequest.OpenedZip(zip)
        } else if (installRequest == null || installRequest is InstallRequest.New) {
            val request = installRequest as? InstallRequest.New ?: InstallRequest.New()
            installRequest = request
            startInstall(PluginInstallProgress.ReadingZip) { zip.install(request.expectedPluginId, it) }
            zip.onHandled()
        }
    }

    fun push(route: AppRoute) {
        stack = stack + BackStackEntry(route)
    }

    fun pop(entry: BackStackEntry) {
        if (stack.lastOrNull() === entry) stack = stack.dropLast(1)
    }

    fun openSource(pluginId: String) {
        push(AppRoute.Browse(pluginId))
    }

    fun openMedia(pluginId: String, mediaId: String, resumeEpisode: EpisodeProgress? = null) {
        val name = sources.firstOrNull { it.manifest.id == pluginId }?.manifest?.name
            ?: pluginId
        push(AppRoute.Media(MediaTarget(pluginId, name, mediaId, resumeEpisode)))
    }

    /** 自定义页和媒体详情共用导航与提示。只接收当前栈顶发出的界面结果。 */
    fun handlePageResult(entry: BackStackEntry, pluginId: String, result: PageResult) {
        if (stack.lastOrNull() !== entry) return
        when (result) {
            is PageResult.OpenPage -> push(AppRoute.PluginPage(PluginPageRef(pluginId, result.pageId, result.args)))
            is PageResult.OpenMedia -> openMedia(pluginId, result.mediaId)
            is PageResult.Close -> {
                pop(entry)
                (entry.route as? AppRoute.PluginPage)?.onComplete?.invoke(result.result)
            }

            is PageResult.Toast -> if (result.message.isNotBlank()) {
                scope.launch {
                    // 轮询也可能产生提示，用新消息替换正在显示的消息，避免积压过期提示。
                    snackbarHostState.currentSnackbarData?.dismiss()
                    snackbarHostState.showSnackbar(result.message)
                }
            }

            is PageResult.Update, PageResult.None -> Unit
        }
    }

    fun authenticateFrom(
        entry: BackStackEntry?,
        baseTab: AppTab? = null,
    ): ((PluginPageRef, () -> Unit) -> Boolean)? {
        // 外部 ZIP 也能在插件页打开。安装弹窗关闭后，待处理的验证请求可以重新尝试导航。
        if (pageGateway == null || installRequest != null) return null
        return { page, onComplete ->
            // 用当前栈顶校验发起方，避免多个并发结果在一次重组前叠加验证页。
            val originActive = stack.lastOrNull() === entry && (entry != null || tab == baseTab) && installRequest == null
            val pageInStack = stack.any {
                val reference = (it.route as? AppRoute.PluginPage)?.reference
                reference != null && reference.pluginId == page.pluginId && reference.pageId == page.pageId
            }
            if (originActive && !pageInStack) {
                push(AppRoute.PluginPage(page, onComplete = { onComplete() }))
                true
            } else false
        }
    }

    PlatformBackHandler(enabled = installRequest != null, onBack = ::dismissInstall)
    PlatformBackHandler(enabled = top != null && top.route !is AppRoute.Media && installRequest == null) {
        top?.let { pop(it) }
    }

    val appContent: @Composable () -> Unit = {
        val colors = MaterialTheme.colorScheme
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = colors.background,
            contentColor = colors.onBackground,
        ) {
            ScreenLayers {
                FocusRestoringScreen(isTv = isTv, active = baseActive && installRequest == null) {
                    val content: @Composable ColumnScope.() -> Unit = {
                        when (tab) {
                            AppTab.HOME -> HomeScreen(
                                inventory = inventory,
                                pluginOrder = settings.homePluginOrder,
                                channelSubscriptions = settings.homeChannelSubscriptions,
                                watchStore = watchStore.takeIf { sourceGateway != null },
                                gateway = sourceGateway,
                                modifier = Modifier.weight(1f).fillMaxWidth(),
                                isTv = isTv,
                                onOpenSource = ::openSource,
                                onSavePluginOrder = { onUpdateSettings { copy(homePluginOrder = it) } },
                                onSaveChannelSubscriptions = { onUpdateSettings { copy(homeChannelSubscriptions = it) } },
                                onOpenMedia = { sourceId, mediaId -> openMedia(sourceId, mediaId) },
                                onOpenRecent = { openMedia(it.sourceId, it.mediaId, it.episode) },
                                onSearch = { tab = AppTab.SEARCH },
                                onManageSources = { tab = AppTab.SOURCES },
                                onAuthenticate = authenticateFrom(null, AppTab.HOME),
                                active = baseActive && installRequest == null,
                                onInstall = openInstall,
                            )

                            AppTab.SOURCES -> SourcesScreen(
                                sources = inventory.entries,
                                updateVersions = updateVersions,
                                checkingUpdates = checkingUpdates,
                                updateMessage = updateMessage,
                                isTv = isTv,
                                onToggleSource = onToggleSource,
                                onToggleSourceGlobalSearch = toggleSourceGlobalSearch,
                                onOpenSource = ::openSource,
                                onRemoveSource = onRemoveSource,
                                onRecoverSourceState = onRecoverSourceState,
                                onReinstall = openInstall?.let {
                                    { pluginId -> installRequest = InstallRequest.New(pluginId) }
                                },
                                onCheckUpdates = onCheckUpdates,
                                onInstall = openInstall,
                                onUpdateSource = onUpdateSource?.let { update ->
                                    { pluginId ->
                                        val release = releaseUpdatesNeedingAsset[pluginId]
                                        if (release != null && releaseCatalog != null) {
                                            installRequest = InstallRequest.Update(pluginId, release)
                                        } else {
                                            installRequest = InstallRequest.Update(pluginId, null)
                                            startInstall(PluginInstallProgress.ResolvingPackage) { progress ->
                                                update(pluginId, null, progress)
                                            }
                                        }
                                    }
                                },
                                rebindableSources = repositoriesToRebind.keys,
                                onRebindSource = { pluginId ->
                                    repositoriesToRebind[pluginId]?.let { repository ->
                                        installRequest = InstallRequest.Rebind(pluginId, repository)
                                    }
                                },
                            )

                            AppTab.SEARCH -> SearchScreen(
                                modifier = Modifier.weight(1f),
                                isTv = isTv,
                                gateway = searchGateway,
                                onOpenMedia = { push(AppRoute.Media(it)) },
                                onAuthenticate = authenticateFrom(null, AppTab.SEARCH),
                                active = baseActive && installRequest == null,
                            )

                            AppTab.SETTINGS -> SettingsScreen(settings, isTv, appUpdater, dataDirectory, onUpdateSettings)
                        }
                    }
                    if (isTv) {
                        TvAppShell(selected = tab, onSelect = { tab = it }, content = content)
                    } else {
                        StandardAppShell(
                            selected = tab,
                            onSelect = { tab = it },
                            status = status,
                            checkingUpdates = checkingUpdates,
                            content = content,
                        )
                    }
                }
                stack.forEach { entry ->
                    key(entry) {
                        val active = entry === top
                        when (val route = entry.route) {
                            is AppRoute.Browse -> FocusRestoringScreen(isTv = isTv, active = active) {
                                DesktopBackPage(onBack = { pop(entry) }) {
                                    val plugin = sources.firstOrNull { it.manifest.id == route.pluginId }
                                    if (plugin != null && sourceGateway != null) {
                                        PluginBrowseScreen(
                                            plugin = plugin,
                                            gateway = sourceGateway,
                                            searchGateway = searchGateway,
                                            favoriteStore = favoriteStore,
                                            watchStore = watchStore,
                                            isTv = isTv,
                                            active = active,
                                            onOpenMedia = { mediaId, episode -> openMedia(route.pluginId, mediaId, episode) },
                                            onOpenPage = pageGateway?.let {
                                                { pageId -> push(AppRoute.PluginPage(PluginPageRef(route.pluginId, pageId))) }
                                            },
                                            onAuthenticate = authenticateFrom(entry),
                                        )
                                    } else {
                                        Text("插件不可用")
                                    }
                                }
                            }

                            is AppRoute.Media -> FocusRestoringScreen(isTv = isTv, active = active) {
                                if (sourceGateway != null) {
                                    val target = route.target
                                    MediaRoute(
                                        target = target,
                                        gateway = sourceGateway,
                                        pageGateway = pageGateway,
                                        dandanplayGateway = dandanplayGateway,
                                        danmakuSettings = settings.danmaku,
                                        skipSegmentsEnabled = settings.skipSegmentsEnabled,
                                        httpDebugLogging = settings.httpDebugLogging,
                                        isTv = isTv,
                                        active = active,
                                        onAuthenticate = authenticateFrom(entry),
                                        watchStore = watchStore,
                                        favoriteStore = favoriteStore,
                                        onOpenRelated = { mediaId ->
                                            if (stack.lastOrNull() === entry) {
                                                stack = stack.dropLast(1) + BackStackEntry(
                                                    AppRoute.Media(target.copy(mediaId = mediaId, resumeEpisode = null)),
                                                )
                                            }
                                        },
                                        onPageResult = { result -> handlePageResult(entry, target.sourceId, result) },
                                        onBack = { pop(entry) },
                                    )
                                }
                            }

                            is AppRoute.PluginPage -> if (pageGateway != null) {
                                DesktopBackPage(onBack = { pop(entry) }) {
                                    val pluginId = route.reference.pluginId
                                    PluginPageRoute(
                                        reference = route.reference,
                                        gateway = pageGateway,
                                        settingWrites = pluginSettingWrites,
                                        isTv = isTv,
                                        active = active,
                                        onAuthenticate = authenticateFrom(entry),
                                        onOpenMedia = { openMedia(pluginId, it) },
                                        onResult = { result -> handlePageResult(entry, pluginId, result) },
                                    )
                                }
                            } else {
                                Surface(modifier = Modifier.fillMaxSize()) {}
                            }
                        }
                    }
                }
            }

            Box(Modifier.fillMaxSize().safeDrawingPadding()) {
                SnackbarHost(
                    hostState = snackbarHostState,
                    modifier = Modifier.align(Alignment.BottomCenter).padding(horizontal = 24.dp, vertical = 12.dp),
                )
            }

            val request = installRequest
            if (request != null) key(request) {
                val attempt = installAttempt
                val retry: () -> Unit = {
                    if (attempt === installAttempt && attempt?.result?.isFailure == true) {
                        startInstall(attempt.initialProgress, attempt.install)
                    }
                }
                val openInstalled: ((String) -> Unit)? = sourceGateway?.let {
                    { pluginId ->
                        if (attempt === installAttempt && attempt?.result?.isSuccess == true) {
                            dismissInstall()
                            openSource(pluginId)
                        }
                    }
                }
                when {
                    request is InstallRequest.OpenedZip -> OpenedPluginZipDialog(
                        isTv = isTv,
                        attempt = attempt,
                        onRetry = retry,
                        onOpenPlugin = openInstalled,
                        onDismiss = ::dismissInstall,
                        onInstall = {
                            startInstall(PluginInstallProgress.ReadingZip) { request.zip.install(null, it) }
                            request.zip.onHandled()
                        },
                    )

                    request is InstallRequest.Update && request.release == null -> {
                        if (attempt != null) PluginInstallAlertDialog(
                            attempt = attempt,
                            isTv = isTv,
                            updating = true,
                            onOpenPlugin = openInstalled,
                            onRetry = retry,
                            onEdit = null,
                            onDismiss = ::dismissInstall,
                        )
                    }

                    else -> {
                        val newInstall = request as? InstallRequest.New
                        val repairId = newInstall?.expectedPluginId
                        val rebind = request as? InstallRequest.Rebind
                        val update = request as? InstallRequest.Update
                        InstallPluginDialog(
                            canPickFile = newInstall != null && onPickPluginZip != null,
                            repairId = repairId,
                            npmRegistry = npmInstallRegistry,
                            isTv = isTv,
                            onPickFile = { onPickPluginZip?.invoke() },
                            onInstallUrl = onInstallFromUrl?.takeIf { newInstall != null }?.let { install ->
                                { url -> startInstall(PluginInstallProgress.Downloading()) { install(url, repairId, it) } }
                            },
                            releaseCatalog = releaseCatalog,
                            onInstallRelease = if (update != null) {
                                onUpdateSource?.let { install ->
                                    { asset ->
                                        startInstall(PluginInstallProgress.ResolvingPackage) { install(update.pluginId, asset, it) }
                                    }
                                }
                            } else {
                                onInstallRelease?.let { install ->
                                    { asset ->
                                        startInstall(PluginInstallProgress.ResolvingPackage) {
                                            install(asset, rebind?.pluginId ?: repairId, it)
                                        }
                                    }
                                }
                            },
                            onInstallNpm = onInstallNpm?.takeIf { newInstall != null }?.let { install ->
                                { pkg, version ->
                                    startInstall(PluginInstallProgress.ResolvingPackage) { install(pkg, version, repairId, it) }
                                }
                            },
                            initialRepository = rebind?.repository,
                            lockedRelease = update?.release,
                            attempt = attempt,
                            onRetry = retry,
                            onEdit = {
                                if (attempt === installAttempt && attempt?.result?.isFailure == true) installAttempt = null
                            },
                            onOpenPlugin = openInstalled,
                            onDismiss = ::dismissInstall,
                        )
                    }
                }
            }
        }
    }
    CompositionLocalProvider(
        LocalMediaImageLoader provides rememberAppImageLoader(settings.httpDebugLogging),
        LocalDesktopPlaybackConfig provides desktopPlaybackConfig,
    ) {
        PlugscapeTheme(isTv = isTv) {
            PhoneInputHost(phoneTextInput.takeIf { isTv }, content = appContent)
        }
    }
}

private sealed interface InstallRequest {
    /** 从异常记录进入时锁定插件 ID，切换安装来源、返回修改和重试都保留同一目标。 */
    data class New(val expectedPluginId: String? = null) : InstallRequest
    data class Rebind(val pluginId: String, val repository: ReleaseRepositoryRef) : InstallRequest
    data class Update(val pluginId: String, val release: ReleaseRef?) : InstallRequest
    data class OpenedZip(val zip: PluginZipImport) : InstallRequest
}

/** Android 可能在文件选择期间重建 Activity。只还原重装目标，不能把选中的包当成普通新装。 */
private val RepairRequestSaver = Saver<InstallRequest?, String>(
    save = { (it as? InstallRequest.New)?.expectedPluginId },
    restore = { InstallRequest.New(it) },
)

private sealed interface AppRoute {
    data class Browse(val pluginId: String) : AppRoute
    data class Media(val target: MediaTarget) : AppRoute
    data class PluginPage(
        val reference: PluginPageRef,
        val onComplete: ((Map<String, String>) -> Unit)? = null,
    ) : AppRoute
}

/** 同一个页面可以多次入栈，各实例分别保留表单、滚动和焦点。 */
private class BackStackEntry(val route: AppRoute)
