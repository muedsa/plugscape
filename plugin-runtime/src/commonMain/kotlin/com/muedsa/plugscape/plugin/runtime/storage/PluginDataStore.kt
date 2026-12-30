package com.muedsa.plugscape.plugin.runtime.storage

import com.muedsa.plugscape.plugin.runtime.install.sha256
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toPath
import kotlin.random.Random

/** 按插件 ID 保存状态。更新在仓库中完成读改写，供多个 JS 会话共用。 */
interface PluginDataStore {
    suspend fun read(pluginId: String): Map<String, String>

    suspend fun update(pluginId: String, transform: (Map<String, String>) -> Map<String, String>)

    suspend fun clear(pluginId: String) = update(pluginId) { emptyMap() }
}

/** 插件状态和宿主的手动弹幕匹配记录各用独立命名空间，绑定记录不向插件开放。 */
class PluginDataStores(
    val storage: PluginDataStore = MemoryPluginDataStore(),
    val settings: PluginDataStore = MemoryPluginDataStore(),
    val secrets: PluginDataStore = MemoryPluginDataStore(),
    internal val cookies: PluginDataStore = MemoryPluginDataStore(),
    internal val dandanplayBindings: PluginDataStore = MemoryPluginDataStore(),
) {
    internal suspend fun clear(pluginId: String) {
        storage.clear(pluginId)
        settings.clear(pluginId)
        secrets.clear(pluginId)
        cookies.clear(pluginId)
        // 当前构建可能没有配置代理，也要清理此前版本持久化的手动匹配。
        dandanplayBindings.clear(pluginId)
    }

    companion object {
        fun persistent(
            dataDir: String,
            secretProtection: PluginDataProtection,
            hostDataDir: String = dataDir,
        ): PluginDataStores {
            val directory = dataDir.toPath() / "plugin-data"
            return PluginDataStores(
                storage = FilePluginDataStore(directory / "storage"),
                settings = FilePluginDataStore(directory / "settings", protection = secretProtection),
                secrets = FilePluginDataStore(directory / "secrets", protection = secretProtection),
                cookies = FilePluginDataStore(directory / "cookies", protection = secretProtection),
                dandanplayBindings = FilePluginDataStore(hostDataDir.toPath() / "host-data" / "dandanplay" / "bindings"),
            )
        }
    }
}

class MemoryPluginDataStore : PluginDataStore {
    private val lock = Mutex()
    private val values = mutableMapOf<String, Map<String, String>>()

    override suspend fun read(pluginId: String): Map<String, String> = lock.withLock {
        values[pluginId].orEmpty()
    }

    override suspend fun update(pluginId: String, transform: (Map<String, String>) -> Map<String, String>) {
        lock.withLock { values[pluginId] = transform(values[pluginId].orEmpty()).toMap() }
    }

    override suspend fun clear(pluginId: String) {
        lock.withLock { values.remove(pluginId) }
    }
}

/** 由宿主提供的凭据保护。插件 ID 参与加解密以绑定对应插件。 */
interface PluginDataProtection {
    fun protect(pluginId: String, bytes: ByteArray): ByteArray
    fun unprotect(pluginId: String, bytes: ByteArray): ByteArray
}

/** 每个插件在各命名空间内有独立快照，先写临时文件后原子替换。 */
internal class FilePluginDataStore(
    private val directory: Path,
    private val protection: PluginDataProtection? = null,
    private val fileSystem: FileSystem = FileSystem.SYSTEM,
) : PluginDataStore {
    private val lock = Mutex()

    override suspend fun read(pluginId: String): Map<String, String> = withContext(Dispatchers.IO) {
        lock.withLock { readSnapshot(pluginId) }
    }

    /** 原子替换保证同步读取看到完整的旧快照或新快照。供已安装插件的同步查询使用。 */
    internal fun readSnapshot(pluginId: String): Map<String, String> = load(pathFor(pluginId), pluginId)

    override suspend fun update(pluginId: String, transform: (Map<String, String>) -> Map<String, String>) {
        withContext(Dispatchers.IO) {
            lock.withLock {
                val path = pathFor(pluginId)
                val values = load(path, pluginId)
                val updated = transform(values)
                if (updated == values) return@withLock
                save(path, pluginId, updated)
            }
        }
    }

    /** 用户选择恢复开关时重新读一次，只替换确实无法解析的快照。普通 I/O 错误继续上报。 */
    internal suspend fun recoverInvalidSnapshot(pluginId: String, replacement: Map<String, String>): Unit =
        withContext(Dispatchers.IO) {
            lock.withLock {
                val path = pathFor(pluginId)
                try {
                    load(path, pluginId)
                } catch (_: SerializationException) {
                    save(path, pluginId, replacement)
                }
            }
        }

    private fun save(path: Path, pluginId: String, values: Map<String, String>) {
        val bytes = Json.encodeToString(values).encodeToByteArray()
        val encoded = protection?.protect(pluginId, bytes) ?: bytes
        fileSystem.createDirectories(directory)
        val temporary = directory / "${path.name}.${Random.nextLong().toULong().toString(16)}.tmp"
        try {
            fileSystem.write(temporary) { write(encoded) }
            fileSystem.atomicMove(temporary, path)
        } finally {
            fileSystem.delete(temporary, mustExist = false)
        }
    }

    override suspend fun clear(pluginId: String) = withContext(Dispatchers.IO) {
        lock.withLock {
            // 删除快照无需解密，凭据损坏或密钥遗失时依然可以卸载插件。
            val path = pathFor(pluginId)
            fileSystem.delete(path, mustExist = false)
            // 进程可能在原子替换前退出，仅清理该插件残留的临时快照。
            fileSystem.listOrNull(directory).orEmpty().forEach { temporary ->
                if (temporary.name.startsWith("${path.name}.") && temporary.name.endsWith(".tmp")) {
                    fileSystem.delete(temporary, mustExist = false)
                }
            }
        }
    }

    private fun load(path: Path, pluginId: String): Map<String, String> {
        if (!fileSystem.exists(path)) return emptyMap()
        val bytes = fileSystem.read(path) { readByteArray() }
        return Json.decodeFromString((protection?.unprotect(pluginId, bytes) ?: bytes).decodeToString())
    }

    private fun pathFor(pluginId: String): Path {
        val name = sha256(pluginId.encodeToByteArray()).toHexString()
        return directory / "$name.json"
    }
}
