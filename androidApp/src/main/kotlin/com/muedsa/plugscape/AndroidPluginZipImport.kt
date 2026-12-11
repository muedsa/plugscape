package com.muedsa.plugscape

import android.content.ContentResolver
import android.net.Uri
import android.os.CancellationSignal
import com.muedsa.plugscape.core.logFailure
import com.muedsa.plugscape.plugin.runtime.install.InstallErrorCode
import com.muedsa.plugscape.plugin.runtime.install.InstallException
import com.muedsa.plugscape.plugin.runtime.install.MAX_PLUGIN_PACKAGE_BYTES
import java.io.File
import java.io.InputStream
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 文件选择和外部打开均从系统授予的 URI 读取，覆盖云盘提供的管道和带偏移的文件描述符。 */
internal suspend fun <T> ContentResolver.withPluginZip(
    uri: Uri,
    cacheDir: File,
    install: suspend (File) -> T,
): T {
    val signal = CancellationSignal()
    return withStagedPluginZip(
        cacheDir = cacheDir,
        cancelOpen = signal::cancel,
        openInput = {
            val descriptor = openAssetFileDescriptor(uri, "r", signal)
                ?: error("无法读取所选文件")
            try {
                // 由流接管描述符，按提供方声明的起始偏移和可读范围读取。
                descriptor.createInputStream()
            } catch (failure: Exception) {
                runCatching { descriptor.close() }.onFailure(failure::addSuppressed)
                throw failure
            }
        },
        install = install,
    )
}

/** 临时文件由本次导入持有，复制完整后才交给安装器。任何退出路径都清理缓存。 */
internal suspend fun <T> withStagedPluginZip(
    cacheDir: File,
    cancelOpen: () -> Unit,
    openInput: () -> InputStream,
    install: suspend (File) -> T,
): T = withContext(Dispatchers.IO) {
    val file = File.createTempFile("plugin-", ".zip", cacheDir)
    try {
        copyPluginZip(file, cancelOpen, openInput)
        ensureActive()
        install(file)
    } finally {
        if (!file.delete() && file.exists()) {
            logFailure("PluginInstall") { "清理本地插件导入临时文件失败" }
        }
    }
}

private suspend fun copyPluginZip(file: File, cancelOpen: () -> Unit, openInput: () -> InputStream) = coroutineScope {
    val activeInput = AtomicReference<InputStream?>()
    val copyFinished = CompletableDeferred<Unit>()
    launch(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) {
        try {
            copyFinished.await()
        } finally {
            // 复制线程可能正在等待提供方返回。另一个 I/O 协程关闭流并通知提供方取消。
            if (!copyFinished.isCompleted) {
                runCatching(cancelOpen)
                    .onFailure { logFailure("PluginInstall", it) { "通知文件提供方取消 ZIP 读取失败" } }
                runCatching { activeInput.get()?.close() }
                    .onFailure { logFailure("PluginInstall", it) { "取消 ZIP 导入时关闭文件流失败" } }
            }
        }
    }
    try {
        ensureActive()
        openInput().use { input ->
            activeInput.set(input)
            ensureActive()
            file.outputStream().use { output ->
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                var remaining = MAX_PLUGIN_PACKAGE_BYTES
                while (true) {
                    ensureActive()
                    // 到达上限后再读至多一个字节，以区分正好达标的 ZIP 和超限文件。
                    val readSize = minOf(buffer.size.toLong() - 1, remaining).toInt() + 1
                    val count = input.read(buffer, 0, readSize)
                    ensureActive()
                    if (count == -1) break
                    if (count > remaining) {
                        throw InstallException(
                            InstallErrorCode.INVALID_PACKAGE,
                            "插件 ZIP 超过 ${MAX_PLUGIN_PACKAGE_BYTES / (1024 * 1024)} MiB，请选择更小的文件",
                        )
                    }
                    output.write(buffer, 0, count)
                    remaining -= count
                }
            }
        }
    } catch (failure: Exception) {
        // 提供方取消打开或流被关闭时也可能抛出 I/O 异常，按任务的取消状态结算。
        ensureActive()
        throw failure
    } finally {
        activeInput.set(null)
        copyFinished.complete(Unit)
    }
}
