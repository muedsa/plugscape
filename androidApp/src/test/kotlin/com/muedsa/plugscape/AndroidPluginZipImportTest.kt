package com.muedsa.plugscape

import com.muedsa.plugscape.plugin.runtime.install.InstallErrorCode
import com.muedsa.plugscape.plugin.runtime.install.InstallException
import com.muedsa.plugscape.plugin.runtime.install.MAX_PLUGIN_PACKAGE_BYTES
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AndroidPluginZipImportTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun acceptsAnUnknownLengthStreamAtTheLimit() = runBlocking {
        val cache = temp.newFolder()
        val size = withStagedPluginZip(cache, cancelOpen = {}, openInput = { GeneratedInput(MAX_PLUGIN_PACKAGE_BYTES) }) {
            it.length()
        }

        assertEquals(MAX_PLUGIN_PACKAGE_BYTES, size)
        assertTrue(cache.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun rejectsAnExtraByteBeforeCallingTheInstaller() = runBlocking {
        val cache = temp.newFolder()
        val input = GeneratedInput(MAX_PLUGIN_PACKAGE_BYTES + 8192)
        try {
            withStagedPluginZip(cache, cancelOpen = {}, openInput = { input }) {
                fail("超过上限的 ZIP 不应交给安装器")
            }
            fail("超过上限的 ZIP 应产生明确错误")
        } catch (error: InstallException) {
            assertEquals(InstallErrorCode.INVALID_PACKAGE, error.code)
        }

        assertEquals(MAX_PLUGIN_PACKAGE_BYTES + 1, input.bytesRead)
        assertTrue(cache.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun cancellingWhileOpeningWakesTheProviderAndCleansTheCache() = runBlocking {
        val cache = temp.newFolder()
        val opening = CompletableDeferred<Unit>()
        val cancelSignal = CountDownLatch(1)
        val task = launch {
            withStagedPluginZip(
                cacheDir = cache,
                cancelOpen = cancelSignal::countDown,
                openInput = {
                    opening.complete(Unit)
                    check(cancelSignal.await(10, TimeUnit.SECONDS)) { "文件提供方未收到取消通知" }
                    throw IOException("已取消打开")
                },
            ) { fail("取消后不应进入安装") }
        }
        try {
            withTimeout(5_000) {
                opening.await()
                task.cancelAndJoin()
            }
            assertEquals(0L, cancelSignal.count)
            assertTrue(task.isCancelled)
            assertTrue(cache.listFiles().orEmpty().isEmpty())
        } finally {
            cancelSignal.countDown()
        }
    }

    @Test
    fun cancellingABlockedReadClosesTheInputAndAllowsAnotherImport() = runBlocking {
        val cache = temp.newFolder()
        val reading = CompletableDeferred<Unit>()
        val closed = CountDownLatch(1)
        val input = object : InputStream() {
            private var sent = false

            override fun read(): Int = error("应使用分块读取")

            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                if (!sent) {
                    sent = true
                    buffer[offset] = 1
                    return 1
                }
                // 先落盘一个字节，再模拟提供方阻塞在下一次读取。
                reading.complete(Unit)
                check(closed.await(10, TimeUnit.SECONDS)) { "取消后文件流仍未关闭" }
                throw IOException("文件流已关闭")
            }

            override fun close() = closed.countDown()
        }
        val task = launch {
            withStagedPluginZip(cache, cancelOpen = {}, openInput = { input }) {
                fail("部分复制的 ZIP 不应交给安装器")
            }
        }
        try {
            withTimeout(5_000) {
                reading.await()
                assertEquals(1L, cache.listFiles().orEmpty().single().length())
                task.cancelAndJoin()
            }
            assertTrue(task.isCancelled)
            assertEquals(0L, closed.count)
            assertTrue(cache.listFiles().orEmpty().isEmpty())
        } finally {
            closed.countDown()
        }

        val contents = byteArrayOf(1, 2, 3)
        val retried = withStagedPluginZip(cache, cancelOpen = {}, openInput = { contents.inputStream() }) { it.readBytes() }
        assertArrayEquals(contents, retried)
        assertTrue(cache.listFiles().orEmpty().isEmpty())
    }

    /** 生成未知长度的流，验证实际上限而不在内存中分配整份 ZIP。 */
    private class GeneratedInput(private val length: Long) : InputStream() {
        var bytesRead = 0L
            private set

        override fun read(): Int = error("应使用分块读取")

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            val count = minOf(length.toLong(), this.length - bytesRead).toInt()
            if (count == 0) return -1
            buffer.fill(0, offset, offset + count)
            bytesRead += count
            return count
        }
    }
}
