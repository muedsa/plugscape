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

internal fun desktopUpdateTarget(): AppUpdateTarget = if (
    System.getProperty("os.name").startsWith("Windows", ignoreCase = true) &&
    System.getProperty("os.arch").lowercase() in setOf("amd64", "x86_64")
) AppUpdateTarget.WINDOWS_X64 else AppUpdateTarget.MANUAL

/** 使用系统的交互式 MSI 安装器。进程成功启动后由桌面入口按正常退出路径关闭。 */
internal suspend fun openWindowsAppInstaller(path: String): AppInstallerHandoff = withContext(Dispatchers.IO) {
    val windows = System.getenv("SystemRoot") ?: error("找不到 Windows 系统目录。")
    val installer = File(windows, "System32/msiexec.exe")
    check(installer.isFile) { "找不到 Windows Installer。" }
    ProcessBuilder(installer.absolutePath, "/i", File(path).absolutePath).start()
    AppInstallerHandoff.OPENED
}
