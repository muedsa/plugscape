package com.muedsa.plugscape.plugin.runtime

/** 安装、更新与加载使用的插件 API 主版本。 */
internal object PluginApiVersion {
    const val MAJOR = "1"

    fun supports(apiVersion: String): Boolean = apiVersion.substringBefore('.') == MAJOR
}
