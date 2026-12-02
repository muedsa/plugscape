package com.muedsa.plugscape.plugin.runtime.update

import com.muedsa.plugscape.core.PluginRelease
import com.muedsa.plugscape.core.PluginReleaseCatalog
import com.muedsa.plugscape.core.ReleaseAssetRef
import com.muedsa.plugscape.core.ReleaseOrigin
import com.muedsa.plugscape.core.ReleaseRef
import kotlinx.serialization.Serializable

/** 记录检查时绑定的来源。没有唯一文件名匹配时，用户在同一发行版内选择附件。 */
@Serializable
data class ReleaseUpdateCandidate(
    val origin: ReleaseOrigin,
    val release: ReleaseRef,
    val asset: ReleaseAssetRef? = null,
) {
    val version: String get() = release.tag.removePrefix("v")
}

class ReleaseUpdateChecker(private val catalog: PluginReleaseCatalog) {

    suspend fun check(origin: ReleaseOrigin, installedVersion: String): ReleaseUpdateCandidate? {
        val installed = SemVer.parse(installedVersion) ?: return null
        val repository = origin.asset.release.repository
        val newer = mutableListOf<Pair<SemVer, PluginRelease>>()
        val seen = mutableSetOf<String>()
        var cursor: String? = null
        do {
            val page = catalog.listReleases(repository, cursor)
            val releases = page.releases.filter { seen.add(it.ref.key) }
            for (release in releases) {
                if (release.preRelease || release.hasZipAssets == false) continue
                val version = SemVer.parse(release.ref.tag) ?: continue
                if (version > installed && version.preRelease.isEmpty()) newer += version to release
            }
            // 代理可能返回同一个满页。遇到重复页就停止，避免循环请求。
            cursor = page.nextCursor.takeUnless { page.releases.isNotEmpty() && releases.isEmpty() }
        } while (cursor != null)

        // 标签发布时间和版本号顺序可以不同，按 SemVer 选择有上传 ZIP 的最高正式版。
        for ((_, release) in newer.sortedByDescending { it.first }) {
            val assets = catalog.listAssets(release.ref)
            if (assets.isEmpty()) continue
            val name = origin.assetNameFor(release.ref.tag.removePrefix("v"))
            val asset = assets.singleOrNull { it.ref.name == name }?.ref
            return ReleaseUpdateCandidate(origin, release.ref, asset)
        }
        return null
    }
}
