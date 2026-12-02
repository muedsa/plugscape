package com.muedsa.plugscape.plugin.runtime.install

import com.muedsa.plugscape.core.ReleaseAssetRef
import com.muedsa.plugscape.core.ReleaseOrigin
import com.muedsa.plugscape.core.VersionedReleaseAssetName
import com.muedsa.plugscape.plugin.runtime.update.SemVer

/** 从已校验清单的实际版本推断独立的版本段。无法唯一定位时保留完整文件名匹配。 */
internal fun ReleaseAssetRef.toReleaseOrigin(manifestVersion: String): ReleaseOrigin {
    if (SemVer.parse(manifestVersion) == null) return ReleaseOrigin(this)
    val version = Regex.escape(manifestVersion.removePrefix("v"))
    // v 属于文件名前缀。连在字母、数字或点分版本后的子串不当作独立版本。
    val pattern = Regex("""(^|[^\p{L}\p{N}.])v?($version)(?=$|[^\p{L}\p{N}.])""")
    val match = pattern.findAll(name.substringBeforeLast('.')).singleOrNull()?.groups?.get(2)
        ?: return ReleaseOrigin(this)
    return ReleaseOrigin(
        asset = this,
        versionedName = VersionedReleaseAssetName(
            prefix = name.substring(0, match.range.first),
            suffix = name.substring(match.range.last + 1),
        ),
    )
}
