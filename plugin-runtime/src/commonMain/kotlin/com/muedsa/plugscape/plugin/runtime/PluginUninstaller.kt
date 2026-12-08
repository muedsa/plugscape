package com.muedsa.plugscape.plugin.runtime

import com.muedsa.plugscape.plugin.runtime.content.DandanplayService
import com.muedsa.plugscape.plugin.runtime.content.PluginContentService
import com.muedsa.plugscape.plugin.runtime.storage.PluginDataStores
import com.muedsa.plugscape.plugin.runtime.update.PluginUpdateCoordinator

/** Android 和桌面共用删除顺序。数据清理完成后，再提交安装记录及其数据库关联记录的删除。 */
class PluginUninstaller(
    private val manager: DefaultPluginManager,
    private val data: PluginDataStores,
    private val updates: PluginUpdateCoordinator,
    private val dandanplay: DandanplayService?,
) {
    suspend fun uninstall(pluginId: String, content: PluginContentService, clearHomeSettings: suspend () -> Unit) {
        content.whilePluginStopped(pluginId) {
            updates.whileUpdateWritesStopped {
                manager.uninstall(pluginId) {
                    data.clear(pluginId)
                    dandanplay?.clearBindings(pluginId)
                    clearHomeSettings()
                }
            }
        }
    }
}
