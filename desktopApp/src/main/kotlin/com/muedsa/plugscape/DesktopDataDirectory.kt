package com.muedsa.plugscape

import java.awt.Desktop
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Windows 优先沿用漫游目录。没有 APPDATA 时与其他桌面平台一样使用用户主目录。 */
internal fun defaultDataDir(
    osName: String = System.getProperty("os.name").orEmpty(),
    appData: String? = System.getenv("APPDATA"),
    userHome: String = System.getProperty("user.home"),
): String = if (osName.startsWith("Windows", ignoreCase = true) && !appData.isNullOrBlank()) {
    File(appData, "Plugscape").absolutePath
} else {
    File(userHome, ".plugscape").absolutePath
}

/** 系统文件管理器可能需要冷启动，避免阻塞 Compose 窗口的事件线程。 */
internal suspend fun openDataDirectory(
    directory: File,
    osName: String = System.getProperty("os.name"),
    desktopOpen: (File) -> Boolean = ::tryDesktopOpen,
    start: (ProcessBuilder) -> Process = ProcessBuilder::start,
): Unit = withContext(Dispatchers.IO) {
    check(directory.isDirectory) { "应用数据目录不可用" }
    if (desktopOpen(directory)) return@withContext

    // 部分 Linux 桌面没有 AWT 的 GTK 集成，仍可通过 xdg-open 使用默认文件管理器。
    check(osName.equals("Linux", ignoreCase = true)) { "系统不支持打开目录" }
    val process = start(ProcessBuilder("xdg-open", directory.absolutePath).inheritIO())
    // 有些文件管理器会一直占用启动进程。只检查立即返回的失败，不等待用户关闭窗口。
    if (process.waitFor(2, TimeUnit.SECONDS)) {
        val code = process.exitValue()
        check(code == 0) { "xdg-open 退出码 $code" }
    }
}

/** 仅当系统未提供打开目录的能力时返回 false，权限等实际打开错误由设置页提示。 */
private fun tryDesktopOpen(directory: File): Boolean {
    if (!Desktop.isDesktopSupported()) return false
    val desktop = Desktop.getDesktop()
    if (!desktop.isSupported(Desktop.Action.OPEN)) return false
    desktop.open(directory)
    return true
}
