package com.muedsa.plugscape

import com.muedsa.plugscape.plugin.runtime.update.AppInstallerHandoff
import com.muedsa.plugscape.plugin.runtime.update.AppUpdateTarget
import com.muedsa.plugscape.plugin.runtime.update.SemVer
import java.io.File
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.rules.TemporaryFolder

/** 直接检查交给 ProcessBuilder 的参数，测试中绝不调用系统安装器或关闭应用。 */
class DesktopAppUpdateTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val windows by lazy { temp.newFolder("系统 目录 % &") }
    private val installer by lazy { windows.resolve("System32/msiexec.exe") }
    private val msi by lazy { temp.newFile("Plugscape 更新包 (x64) & 100%.msi") }

    private fun createInstaller() {
        assertTrue(installer.parentFile.mkdirs())
        assertTrue(installer.createNewFile())
    }

    @Test
    fun packagedVersionCanBeParsedByTheUpdateService() {
        // 读取 Gradle 实际处理的资源，防止打包时遗漏占位符替换。版本升级不需要改测试常量。
        val version = desktopAppVersion()
        assertNotNull(SemVer.parse(version), "无法识别构建版本 $version")
    }

    @Test
    fun onlyWindowsX64OffersAnInstaller() {
        for (arch in listOf("amd64", "AMD64", "x86_64")) {
            assertEquals(AppUpdateTarget.WINDOWS_X64, desktopUpdateTarget("Windows 11", arch))
        }
        for ((system, arch) in listOf(
            "Windows 10" to "x86", "Windows 11" to "aarch64", "Linux" to "amd64",
            "Mac OS X" to "x86_64", "Mac OS X" to "aarch64",
        )) {
            val target = desktopUpdateTarget(system, arch)
            assertEquals(AppUpdateTarget.MANUAL, target, "$system $arch")
            assertNull(desktopInstallerHandoff(target, systemRoot = null, start = { error("不应创建进程") }) {
                error("手动更新不应退出应用")
            })
        }
    }

    @Test
    fun installationCacheStaysUnderTheSystemTemporaryDirectory() {
        val root = temp.newFolder("临时 目录 & 100%")
        val cache = File(desktopUpdateCacheDir(root.path))
        assertEquals(root.resolve("Plugscape").resolve("app-updates").absoluteFile, cache)
        assertFalse(cache.exists(), "仅查询缓存路径不应写入磁盘")
    }

    @Test
    fun interactiveInstallerReceivesSeparateArgumentsBeforeExitOnTheCallingThread() = runBlocking {
        createInstaller()
        val packageFile = msi
        val caller = Thread.currentThread()
        val events = mutableListOf<String>()
        val handoff = assertNotNull(desktopInstallerHandoff(AppUpdateTarget.WINDOWS_X64, windows.path, start = {
            // 包含空格、百分号和 & 的路径必须作为单个参数，不能拼成 shell 命令或自行加引号。
            assertEquals(listOf(installer.absolutePath, "/i", packageFile.absolutePath), it.command())
            assertFalse(caller === Thread.currentThread(), "进程创建不能阻塞界面线程")
            events += "start"
        }) {
            assertSame(caller, Thread.currentThread())
            events += "exit"
        })
        assertEquals(AppInstallerHandoff.OPENED, handoff(packageFile.path, "1.2.3"))
        assertEquals(listOf("start", "exit"), events)
    }

    @Test
    fun missingSystemDirectoryOrInstallerKeepsTheWindowOpen() = runBlocking {
        suspend fun rejected(root: String?, expected: String) {
            val handoff = assertNotNull(desktopInstallerHandoff(AppUpdateTarget.WINDOWS_X64, root, start = {
                error("文件不可用时不应启动安装器")
            }) { error("交接失败时不应退出") })
            assertEquals(expected, assertFailsWith<IllegalStateException> { handoff(msi.path, "1.2.3") }.message)
        }

        for (root in listOf(null, "", "  ", "relative")) {
            rejected(root, "找不到 Windows 系统目录。")
        }
        rejected(windows.path, "找不到 Windows Installer。")
    }

    @Test
    fun missingPackageRequestsAnotherDownloadWithoutStartingTheInstaller() = runBlocking {
        createInstaller()
        val handoff = assertNotNull(desktopInstallerHandoff(AppUpdateTarget.WINDOWS_X64, windows.path, start = {
            error("不能使用缺失的安装包启动安装器")
        }) { error("安装包失效时不应退出") })
        // 模拟共享服务刚校验完，缓存文件就被系统清理或路径被目录占用。
        assertTrue(msi.delete())
        assertEquals(AppInstallerHandoff.PACKAGE_MISSING, handoff(msi.path, "1.2.3"))
        assertTrue(msi.mkdir())
        assertEquals(AppInstallerHandoff.PACKAGE_MISSING, handoff(msi.path, "1.2.3"))
    }

    @Test
    fun processFailureCanBeRetriedWithoutPrematureExit() = runBlocking {
        createInstaller()
        val denied = IOException("模拟系统拒绝启动")
        var attempts = 0
        var exits = 0
        val handoff = assertNotNull(desktopInstallerHandoff(AppUpdateTarget.WINDOWS_X64, windows.path, start = {
            if (++attempts == 1) throw denied
        }) { exits++ })
        val failure = assertFailsWith<IOException> { handoff(msi.path, "1.2.3") }
        // 协程恢复跨线程堆栈时可能复制 IOException，原始异常仍须保留在异常链中。
        assertEquals(denied.message, failure.message)
        assertSame(denied, failure.cause ?: failure)
        assertEquals(0, exits)
        assertTrue(msi.isFile)
        assertEquals(AppInstallerHandoff.OPENED, handoff(msi.path, "1.2.3"))
        assertEquals(2, attempts)
        assertEquals(1, exits)
    }

    @Test
    fun cancellationDoesNotReportSuccessfulHandoffOrExit() = runBlocking {
        createInstaller()
        var exited = false
        val handoff = assertNotNull(desktopInstallerHandoff(AppUpdateTarget.WINDOWS_X64, windows.path, start = {
            throw CancellationException("取消安装")
        }) { exited = true })
        assertFailsWith<CancellationException> { handoff(msi.path, "1.2.3") }
        assertFalse(exited)
    }
}
