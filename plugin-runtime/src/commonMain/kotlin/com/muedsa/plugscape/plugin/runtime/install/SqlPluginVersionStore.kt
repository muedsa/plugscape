package com.muedsa.plugscape.plugin.runtime.install

import com.muedsa.plugscape.core.ReleaseOrigin
import com.muedsa.plugscape.plugin.runtime.db.PluginDatabase
import com.muedsa.plugscape.plugin.runtime.db.decodeNpmSource
import com.muedsa.plugscape.plugin.runtime.db.decodeReleaseSource
import com.muedsa.plugscape.plugin.runtime.db.encodeNpmSource
import com.muedsa.plugscape.plugin.runtime.db.encodeReleaseSource

/** Android 和桌面宿主使用的 SQLDelight 版本仓库。安装器在这里记录版本切换，管理器据此查找激活入口。 */
class SqlPluginVersionStore(
    private val database: PluginDatabase,
) : PluginVersionStore {

    override fun all(): List<PluginVersionRecord> = database.pluginVersionQueries
        .selectAll { pluginId, installId, version, installPath, bundleSha256, sourceUrl, sourceRef, channel, status, installedAt ->
            val releaseOrigin = decodeReleaseSource<ReleaseOrigin>(sourceRef)
            val npmSource = decodeNpmSource(sourceRef)
            PluginVersionRecord(
                pluginId = pluginId,
                installId = installId,
                version = version,
                installPath = installPath,
                bundleSha256 = bundleSha256,
                sourceUrl = sourceUrl,
                sourceRef = if (npmSource != null) npmSource.version else releaseOrigin?.asset?.release?.tag ?: sourceRef,
                channel = channel,
                status = VersionStatus.valueOf(status),
                installedAt = installedAt,
                releaseOrigin = releaseOrigin,
                npmOrigin = npmSource?.origin,
            )
        }
        .executeAsList()

    override fun upsert(record: PluginVersionRecord) {
        database.pluginVersionQueries.upsert(
            plugin_id = record.pluginId,
            install_id = record.installId,
            version = record.version,
            install_path = record.installPath,
            bundle_sha256 = record.bundleSha256,
            source_url = record.sourceUrl,
            source_ref = record.releaseOrigin?.let { encodeReleaseSource(it) }
                ?: record.npmOrigin?.let { encodeNpmSource(it, record.sourceRef) }
                ?: record.sourceRef,
            channel = record.channel,
            status = record.status.name,
            installed_at = record.installedAt,
        )
    }

    override fun activate(record: PluginVersionRecord) {
        require(record.status == VersionStatus.ACTIVE)
        database.transaction {
            database.pluginVersionQueries.markPrevious(record.pluginId)
            upsert(record)
        }
    }

    override fun remove(pluginId: String, installId: String) {
        database.pluginVersionQueries.deleteVersion(pluginId, installId)
    }

    override fun removePlugin(pluginId: String) {
        database.transaction {
            database.pluginVersionQueries.deletePlugin(pluginId)
            database.pluginUpdateQueries.deletePlugin(pluginId)
            database.favoriteQueries.deleteForSource(pluginId)
            database.watchProgressQueries.deleteForSource(pluginId)
        }
    }
}
