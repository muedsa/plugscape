package com.muedsa.plugscape

import com.muedsa.plugscape.plugin.runtime.update.AppInstallerHandoff
import com.muedsa.plugscape.plugin.runtime.update.AppUpdateTarget
import java.io.File
import java.util.Properties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 与 Compose 的 packageVersion 来自同一 Gradle 属性，开发运行也能取得真实构建版本。 */
internal fun desktopAppVersion(): String {
    val stream = checkNotNull(Thread.currentThread().contextClassLoader.getResourceAsStream("plugscape-version.properties"))
    return stream.use { Properties().apply { load(it) }.getProperty("version") }
}

/** 发行版只提供 Windows x64 安装包，其他桌面平台仍可查看发布页。 */
internal fun desktopUpdateTarget(
    osName: String = System.getProperty("os.name"),
    architecture: String = System.getProperty("os.arch"),
): AppUpdateTarget = if (
    osName.startsWith("Windows", ignoreCase = true) && architecture.lowercase() in setOf("amd64", "x86_64")
) AppUpdateTarget.WINDOWS_X64 else AppUpdateTarget.MANUAL

/** 系统可回收安装包，更新服务在交给安装器前会重新校验缓存文件。 */
internal fun desktopUpdateCacheDir(tempDir: String = System.getProperty("java.io.tmpdir")): String =
    File(tempDir, "Plugscape/app-updates").absolutePath

/** 进程创建失败时将错误交给更新服务，保留应用窗口和重试入口。 */
internal fun desktopInstallerHandoff(
    target: AppUpdateTarget,
    systemRoot: String? = System.getenv("SystemRoot"),
    start: (ProcessBuilder) -> Unit = { it.start() },
    exitApplication: () -> Unit,
): (suspend (String, String) -> AppInstallerHandoff)? {
    if (target != AppUpdateTarget.WINDOWS_X64) return null
    return { path, _ ->
        val result = withContext(Dispatchers.IO) {
            // 不从当前工作目录或 PATH 查找同名程序。缓存也可能在校验完成后被系统回收。
            check(!systemRoot.isNullOrBlank() && File(systemRoot).isAbsolute) { "找不到 Windows 系统目录。" }
            val installer = File(systemRoot, "System32/msiexec.exe")
            check(installer.isFile) { "找不到 Windows Installer。" }
            val msi = File(path).absoluteFile
            if (!msi.isFile) return@withContext AppInstallerHandoff.PACKAGE_MISSING
            start(ProcessBuilder(installer.absolutePath, "/i", msi.path))
            AppInstallerHandoff.OPENED
        }
        // 回到调用方的界面线程再退出。安装器需要用户交互，不能等到安装完成才释放应用文件。
        if (result == AppInstallerHandoff.OPENED) exitApplication()
        result
    }
}
