package com.muedsa.plugscape.ui.screens.sources

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.muedsa.plugscape.core.runCatchingCancellable
import com.muedsa.plugscape.plugin.api.CatalogConfig
import com.muedsa.plugscape.plugin.api.CatalogGroup
import com.muedsa.plugscape.plugin.api.PluginError
import com.muedsa.plugscape.ui.navigation.PluginAuthenticationRequest
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** 目录配置和已选条件随插件页保留，内容查询失败或切换页签时沿用。 */
internal class CatalogFilters {
    var config by mutableStateOf<CatalogConfig?>(null)
        private set
    var selection by mutableStateOf<Map<String, List<String>>>(emptyMap())
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var auth by mutableStateOf<PluginAuthenticationRequest?>(null)
        private set
    var attempt by mutableIntStateOf(0)
        private set

    val missingRequired: CatalogGroup?
        get() = config?.groups?.firstOrNull { it.required && selection[it.key].isNullOrEmpty() }

    /** 未取得配置与插件明确返回空筛选组含义不同。只有后者可以用空映射查询。 */
    val querySelection: Map<String, List<String>>?
        get() = selection.takeIf { config != null && missingRequired == null }

    /** 手动重试与验证成功都回到配置加载阶段，避免直接用空条件请求目录。 */
    fun retryConfig() {
        if (error == null) return
        error = null
        auth = null
        attempt++
    }

    /** 仅在本次取得新配置时返回 true，由页面按默认选择尝试一次首屏查询。 */
    suspend fun loadConfig(load: suspend () -> CatalogConfig): Boolean {
        if (config != null) return false
        error = null
        auth = null
        val result = runCatchingCancellable { load() }
        // 离开目录会取消加载。即使插件稍后才返回，也不能覆盖重新进入时的新配置或触发查询。
        currentCoroutineContext().ensureActive()
        val loaded = result.getOrElse { failure ->
            error = failure.message?.takeIf { it.isNotBlank() } ?: "目录配置加载失败"
            auth = (failure as? PluginError.AuthRequired)?.page?.let {
                PluginAuthenticationRequest(it, ::retryConfig)
            }
            return false
        }
        // 必选组完全没有选项时，用户无法自行补齐条件，保留重新获取配置的入口。
        val unavailable = loaded.groups.firstOrNull { it.required && it.options.isEmpty() }
        if (unavailable != null) {
            error = "「${unavailable.title}」暂无可选项，无法查询目录"
            return false
        }
        selection = loaded.groups.associate { group ->
            group.key to group.options.filter { it.selected }.map { it.value }
        }
        config = loaded
        return true
    }

    /** 多选允许暂时清空以便重新选择，必选校验统一在提交前执行。 */
    fun select(group: CatalogGroup, value: String): Boolean {
        val current = selection[group.key].orEmpty()
        val updated = when {
            !group.multiple -> listOf(value)
            value in current -> current - value
            else -> current + value
        }
        if (updated == current) return false
        selection = selection + (group.key to updated)
        return true
    }
}
