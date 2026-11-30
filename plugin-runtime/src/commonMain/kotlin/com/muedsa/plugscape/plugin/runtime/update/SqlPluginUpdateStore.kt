package com.muedsa.plugscape.plugin.runtime.update

import com.muedsa.plugscape.plugin.runtime.db.PluginDatabase

/** 使用 SQLDelight 按插件 ID 持久化来源候选，重启后仍能使用上次检查的结果。 */
class SqlPluginUpdateStore(
    private val database: PluginDatabase,
) : PluginUpdateStore {

    override fun plugin(pluginId: String): PluginUpdateState? = database.pluginUpdateQueries
        .selectPlugin(pluginId) { id, latestVersion, latestUrl, latestIntegrity, sourceKind, sourceUrl, sourceRef, lastCheckedAt ->
            PluginUpdateState(
                pluginId = id,
                latestVersion = latestVersion,
                latestUrl = latestUrl,
                latestIntegrity = latestIntegrity,
                sourceKind = sourceKind,
                sourceUrl = sourceUrl,
                sourceRef = sourceRef,
                lastCheckedAt = lastCheckedAt,
            )
        }
        .executeAsOneOrNull()

    override fun putPlugin(state: PluginUpdateState) {
        database.pluginUpdateQueries.upsertPlugin(
            plugin_id = state.pluginId,
            latest_version = state.latestVersion,
            latest_url = state.latestUrl,
            latest_integrity = state.latestIntegrity,
            source_kind = state.sourceKind,
            source_url = state.sourceUrl,
            source_ref = state.sourceRef,
            last_checked_at = state.lastCheckedAt,
        )
    }
}
