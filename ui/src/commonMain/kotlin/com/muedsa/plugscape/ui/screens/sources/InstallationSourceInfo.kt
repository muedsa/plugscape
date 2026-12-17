package com.muedsa.plugscape.ui.screens.sources

import com.muedsa.plugscape.core.InstalledPlugin
import com.muedsa.plugscape.core.PluginInstallation
import com.muedsa.plugscape.core.PluginReleaseCatalog
import com.muedsa.plugscape.core.ReleaseRepositoryRef

/** 卡片和管理弹窗共用同一份来源信息，只有旧仓库记录需要用户重新选择发行版附件。 */
internal data class InstallationSourceInfo(
    val label: String,
    val details: List<Pair<String, String>> = emptyList(),
    val rebindRepository: ReleaseRepositoryRef? = null,
)

internal fun PluginInstallation.installationSourceInfo(catalog: PluginReleaseCatalog?): InstallationSourceInfo {
    val release = releaseOrigin?.asset?.release
    val npm = npmOrigin
    // npm 的压缩包可以托管在 GitHub，判断渠道要以安装时保存的仓库和包名为准。
    if (release == null && npm != null) {
        return InstallationSourceInfo("npm", buildList {
            add("包名" to npm.packageName)
            npm.displayRegistryUrl()?.let { add("仓库地址" to it) }
        })
    }

    // 旧版 Git 安装只留有仓库地址和 ref，沿用平台适配器的解析结果，避免把分支名当成发行标签。
    val url = sourceUrl
    val repository = release?.repository ?: if (catalog != null && url != null && sourceRef != null) {
        catalog.providers.firstNotNullOfOrNull { catalog.parseRepository(it.id, url) }
    } else null
    if (repository != null) {
        val provider = catalog?.providers?.firstOrNull { it.id == repository.providerId }
        return InstallationSourceInfo(
            label = provider?.name ?: repository.providerId,
            details = buildList {
                add("来源仓库" to repository.key)
                if (release != null) add("发行版本" to release.tag)
            },
            rebindRepository = repository.takeIf { release == null && this is InstalledPlugin },
        )
    }

    // 本地 ZIP 和直接 URL 安装没有独立渠道记录。无法识别的历史地址可能带签名，不直接展示。
    return InstallationSourceInfo(if (url.isNullOrBlank() && sourceRef.isNullOrBlank()) "手动安装" else "来源未知")
}
