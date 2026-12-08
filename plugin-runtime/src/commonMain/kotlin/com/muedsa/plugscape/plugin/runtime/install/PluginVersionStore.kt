package com.muedsa.plugscape.plugin.runtime.install

import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okio.FileSystem
import okio.Path
import okio.buffer
import kotlin.random.Random

/** 保存插件版本。激活和降级上一条记录必须作为一次提交。 */
interface PluginVersionStore {
    fun all(): List<PluginVersionRecord>

    fun upsert(record: PluginVersionRecord)

    fun activate(record: PluginVersionRecord)

    fun remove(pluginId: String, installId: String)

    /** 删除全部版本及同一仓库保存的插件关联记录。 */
    fun removePlugin(pluginId: String)
}

@Serializable
internal data class PluginVersionSnapshot(
    val versions: List<PluginVersionRecord> = emptyList(),
)

/**
 * 文件型版本仓库，供独立运行管理器和测试使用。
 * 一次切换写入一份完整快照。替换失败时保留上一次提交。
 */
class FilePluginVersionStore(
    private val file: Path,
    private val fileSystem: FileSystem = FileSystem.SYSTEM,
    private val json: Json = Json {
        ignoreUnknownKeys = true
        prettyPrint = true
    },
) : PluginVersionStore {

    override fun all(): List<PluginVersionRecord> = load().versions

    override fun upsert(record: PluginVersionRecord) {
        val updated = load().versions
            .filterNot { it.pluginId == record.pluginId && it.installId == record.installId }
            .plus(record)
        save(updated)
    }

    override fun activate(record: PluginVersionRecord) {
        require(record.status == VersionStatus.ACTIVE)
        val previous = load().versions
            .filterNot { it.pluginId == record.pluginId && it.installId == record.installId }
            .map {
                if (it.pluginId == record.pluginId && it.status == VersionStatus.ACTIVE) {
                    it.copy(status = VersionStatus.PREVIOUS)
                } else {
                    it
                }
            }
        save(previous + record)
    }

    override fun remove(pluginId: String, installId: String) {
        val updated = load().versions.filterNot { it.pluginId == pluginId && it.installId == installId }
        save(updated)
    }

    override fun removePlugin(pluginId: String) {
        save(load().versions.filterNot { it.pluginId == pluginId })
    }

    private fun load(): PluginVersionSnapshot {
        if (!fileSystem.exists(file)) return PluginVersionSnapshot()
        val text = fileSystem.read(file) { readUtf8() }
        return runCatching { json.decodeFromString<PluginVersionSnapshot>(text) }
            .getOrElse { PluginVersionSnapshot() }
    }

    private fun save(versions: List<PluginVersionRecord>) {
        file.parent?.let { fileSystem.createDirectories(it) }
        val text = json.encodeToString(PluginVersionSnapshot(versions))
        val tmp = file.parent!! / "${file.name}.${Random.nextLong().toULong().toString(16)}.tmp"
        val sink = fileSystem.sink(tmp, mustCreate = true)
        try {
            sink.buffer().use { it.writeUtf8(text) }
            fileSystem.atomicMove(tmp, file)
        } catch (error: Throwable) {
            runCatching { fileSystem.delete(tmp, mustExist = false) }
            throw error
        }
    }
}
