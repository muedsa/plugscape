package com.muedsa.plugscape

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.AccessDeniedException
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.rules.TemporaryFolder

/** 在同一台 CI 主机上覆盖各平台分支，不修改全局系统属性，也不需要真实图形桌面。 */
class DesktopDataDirectoryTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val home by lazy { temp.newFolder("用户 主目录") }
    private val roaming by lazy { temp.newFolder("漫游 数据 & 100%") }
    private val directory by lazy { temp.newFolder("应用 数据 & (100%)") }

    @Test
    fun windowsPrefersRoamingDataAndFallsBackToHome() {
        val expected = roaming.resolve("Plugscape")
        assertEquals(expected.absolutePath, defaultDataDir("Windows 11", roaming.path, home.path))
        assertFalse(expected.exists(), "路径选择不应创建应用目录")
        for (missing in listOf(null, "", "   ")) {
            assertEquals(home.resolve(".plugscape").absolutePath, defaultDataDir("Windows 10", missing, home.path))
        }
    }

    @Test
    fun nonWindowsPlatformsIgnoreAppData() {
        for (system in listOf("Linux", "Mac OS X")) {
            assertEquals(home.resolve(".plugscape").absolutePath, defaultDataDir(system, roaming.path, home.path))
        }
    }

    @Test
    fun desktopOpenTakesPriorityAndKeepsTheOriginalPath() = runBlocking {
        val caller = Thread.currentThread()
        for (system in listOf("Windows 11", "Mac OS X", "Linux")) {
            val opened = mutableListOf<File>()
            openDataDirectory(directory, system, desktopOpen = {
                assertFalse(caller === Thread.currentThread(), "打开文件管理器不能阻塞界面线程")
                opened += it
                true
            }) { error("已有系统打开能力时不应启动其他进程") }
            assertEquals(listOf(directory), opened)
        }
    }

    @Test
    fun missingDirectoryAndRegularFileNeverReachAnOpener() = runBlocking {
        for (invalid in listOf(home.resolve("不存在"), temp.newFile("普通文件"))) {
            val error = assertFailsWith<IllegalStateException> {
                openDataDirectory(invalid, "Linux", { error("不能交给 Desktop") }) { error("不能启动进程") }
            }
            assertEquals("应用数据目录不可用", error.message)
        }
    }

    @Test
    fun desktopFailureIsPropagatedInsteadOfOpeningTheDirectoryTwice() = runBlocking {
        val failure = AccessDeniedException(directory.path)
        val actual = assertFailsWith<AccessDeniedException> {
            openDataDirectory(directory, "Linux", { throw failure }) { error("目录被拒绝时不能重复打开") }
        }
        assertSame(failure, actual)
    }

    @Test
    fun onlyLinuxFallsBackToXdgOpen() = runBlocking {
        for (system in listOf("Windows 11", "Mac OS X")) {
            val failure = assertFailsWith<IllegalStateException> {
                openDataDirectory(directory, system, { false }) { error("不应使用 xdg-open") }
            }
            assertEquals("系统不支持打开目录", failure.message)
        }
    }

    @Test
    fun linuxPassesOneAbsolutePathAndDoesNotWaitForTheWindowToClose() = runBlocking {
        for (code in listOf(0, null)) {
            val opener = DirectoryProcess(code)
            openDataDirectory(directory, "Linux", { false }) { builder ->
                assertEquals(listOf("xdg-open", directory.absolutePath), builder.command())
                opener
            }
            assertEquals(listOf(2L to TimeUnit.SECONDS), opener.waits)
            assertEquals(code != null, opener.exitCodeRead)
        }
    }

    @Test
    fun linuxReportsBothLaunchFailureAndImmediateErrorExit() = runBlocking {
        val missing = IOException("找不到 xdg-open")
        val launchFailure = assertFailsWith<IOException> {
            openDataDirectory(directory, "Linux", { false }) { throw missing }
        }
        assertEquals(missing.message, launchFailure.message)
        assertSame(missing, launchFailure.cause ?: launchFailure)
        val opener = DirectoryProcess(3)
        val failure = assertFailsWith<IllegalStateException> {
            openDataDirectory(directory, "Linux", { false }) { opener }
        }
        assertEquals("xdg-open 退出码 3", failure.message)
        assertTrue(opener.exitCodeRead)
    }

    /** null 代表文件管理器仍在运行。模拟等待立刻返回，防止测试依赖操作系统调度或真实超时。 */
    private class DirectoryProcess(private val code: Int?) : Process() {
        val waits = mutableListOf<Pair<Long, TimeUnit>>()
        var exitCodeRead = false

        override fun waitFor(timeout: Long, unit: TimeUnit): Boolean {
            waits += timeout to unit
            return code != null
        }

        override fun exitValue(): Int {
            exitCodeRead = true
            return checkNotNull(code) { "进程运行中不能读取退出码" }
        }

        override fun waitFor(): Int = error("不能一直等待文件管理器关闭")
        override fun destroy(): Unit = error("不能关闭用户的文件管理器")
        override fun getInputStream(): InputStream = error("不应读取标准输出")
        override fun getErrorStream(): InputStream = error("不应读取错误输出")
        override fun getOutputStream(): OutputStream = error("不应写入标准输入")
    }
}
