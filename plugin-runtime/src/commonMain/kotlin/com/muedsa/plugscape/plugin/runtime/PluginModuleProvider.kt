@file:OptIn(com.muedsa.js.runtime.module.ExperimentalModuleApi::class)

package com.muedsa.plugscape.plugin.runtime

import com.muedsa.js.runtime.module.ModuleProvider
import com.muedsa.js.runtime.module.ModuleRequest
import com.muedsa.js.runtime.module.ModuleSource

internal const val SDK_SPECIFIER = "@plugscape/sdk"
internal const val PLUGIN_ENTRY_ID = "plugin://sample/main.js"

/**
 * 提供宿主内嵌的 SDK 虚拟模块，以及调用方已读入的入口脚本。
 * 已安装插件的入口由插件管理器按清单读取，模块标识在所有独立会话中一致。
 */
class PluginModuleProvider(
    private val entrySource: String,
    private val entryName: String = "main.js",
) : ModuleProvider {

    override suspend fun load(request: ModuleRequest): ModuleSource? =
        when (request.specifier) {
            SDK_SPECIFIER -> ModuleSource(
                id = SDK_SPECIFIER,
                source = SDK_SOURCE,
                sourceName = "sdk.js",
                url = SDK_SPECIFIER,
            )

            PLUGIN_ENTRY_ID -> ModuleSource(
                id = PLUGIN_ENTRY_ID,
                source = entrySource,
                sourceName = entryName,
                url = PLUGIN_ENTRY_ID,
            )

            else -> null
        }
}
