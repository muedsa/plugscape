package com.muedsa.plugscape.plugin.runtime.update

import com.muedsa.plugscape.core.NpmOrigin
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toPath

/** 按插件 ID 保存更新候选。npm 候选绑定到查询时的仓库和包名，并记录该版本的 tarball。 */
@Serializable
data class PluginUpdateState(
    val pluginId: String,
    val latestVersion: String? = null,
    val latestUrl: String? = null,
    val latestIntegrity: String? = null,
    val sourceKind: String? = null,
    val sourceUrl: String? = null,
    val sourceRef: String? = null,
    val lastCheckedAt: Long? = null,
    val releaseUpdate: ReleaseUpdateCandidate? = null,
    val npmOrigin: NpmOrigin? = null,
) {
    /** 附件匹配不唯一时，安装界面需要让用户在这个发行版内选择。 */
    val releaseToSelect get() = releaseUpdate?.takeIf { it.asset == null }?.release
}

interface PluginUpdateStore {
    fun plugin(pluginId: String): PluginUpdateState?

    fun putPlugin(state: PluginUpdateState)
}

@Serializable
internal data class UpdateSnapshot(
    val plugins: Map<String, PluginUpdateState> = emptyMap(),
)

/**
 * 使用单个 JSON 文件保存更新快照，供独立使用和测试。宿主可注入 SQLDelight 实现。
 */
class FilePluginUpdateStore(
    private val file: Path,
    private val fileSystem: FileSystem = FileSystem.SYSTEM,
    private val json: Json = Json {
        ignoreUnknownKeys = true
        prettyPrint = true
    },
) : PluginUpdateStore {

    constructor(
        filePath: String,
        fileSystem: FileSystem = FileSystem.SYSTEM,
        json: Json = Json {
            ignoreUnknownKeys = true
            prettyPrint = true
        },
    ) : this(filePath.toPath(), fileSystem, json)

    override fun plugin(pluginId: String): PluginUpdateState? = load().plugins[pluginId]

    override fun putPlugin(state: PluginUpdateState) {
        val snapshot = load()
        save(snapshot.copy(plugins = snapshot.plugins + (state.pluginId to state)))
    }

    private fun load(): UpdateSnapshot {
        if (!fileSystem.exists(file)) return UpdateSnapshot()
        val text = fileSystem.read(file) { readUtf8() }
        return runCatching { json.decodeFromString<UpdateSnapshot>(text) }
            .getOrElse { UpdateSnapshot() }
    }

    private fun save(snapshot: UpdateSnapshot) {
        file.parent?.let { fileSystem.createDirectories(it) }
        val text = json.encodeToString(snapshot)
        val tmp = file.parent!! / "${file.name}.tmp"
        fileSystem.write(tmp) { writeUtf8(text) }
        runCatching {
            fileSystem.atomicMove(tmp, file)
        }.getOrElse {
            fileSystem.write(file) { writeUtf8(text) }
            fileSystem.delete(tmp, mustExist = false)
        }
    }
}
