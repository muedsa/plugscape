package com.muedsa.plugscape.core

import kotlinx.serialization.Serializable

data class ReleaseProviderInfo(val id: String, val name: String)

/** 仓库键由平台定义，网页地址用于展示和记录来源。 */
@Serializable
data class ReleaseRepositoryRef(val providerId: String, val key: String, val webUrl: String)

/** 标签用于展示和比较版本，发行版键供平台接口定位。 */
@Serializable
data class ReleaseRef(val repository: ReleaseRepositoryRef, val key: String, val tag: String)

data class PluginRelease(
    val ref: ReleaseRef,
    val title: String? = null,
    val preRelease: Boolean = false,
    /** 列表接口能确定附件情况时，可据此跳过只有源码归档的发行版。 */
    val hasZipAssets: Boolean? = null,
)

data class ReleasePage(val releases: List<PluginRelease>, val nextCursor: String? = null)

/** 保存平台附件标识，安装时重新解析下载地址。 */
@Serializable
data class ReleaseAssetRef(val release: ReleaseRef, val key: String, val name: String)

data class ReleaseAsset(val ref: ReleaseAssetRef, val size: Long? = null)

@Serializable
data class VersionedReleaseAssetName(val prefix: String, val suffix: String)

/** 已安装包绑定到发行版和具体附件，跨版本匹配时仅替换文件名中的版本段。 */
@Serializable
data class ReleaseOrigin(
    val asset: ReleaseAssetRef,
    val versionedName: VersionedReleaseAssetName? = null,
) {
    fun assetNameFor(version: String): String =
        versionedName?.let { it.prefix + version + it.suffix } ?: asset.name
}

/** 共享安装界面只读取统一的仓库、发行版和附件模型。 */
interface PluginReleaseCatalog {
    val providers: List<ReleaseProviderInfo>

    fun parseRepository(providerId: String, input: String): ReleaseRepositoryRef?

    suspend fun listReleases(repository: ReleaseRepositoryRef, cursor: String? = null): ReleasePage

    suspend fun listAssets(release: ReleaseRef): List<ReleaseAsset>
}
