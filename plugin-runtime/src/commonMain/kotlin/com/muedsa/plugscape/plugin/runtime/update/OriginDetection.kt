package com.muedsa.plugscape.plugin.runtime.update

import com.muedsa.plugscape.core.NpmOrigin
import com.muedsa.plugscape.plugin.runtime.install.isNpmPackageName

/** 旧记录只保留归档地址。标准的包名路径允许沿用原来的更新查询，镜像前缀等歧义路径由重装补录。 */
internal fun legacyNpmOrigin(tarballUrl: String?): NpmOrigin? {
    if (tarballUrl == null) return null
    val withoutScheme = when {
        tarballUrl.startsWith("https://") -> tarballUrl.substring(8)
        tarballUrl.startsWith("http://") -> tarballUrl.substring(7)
        else -> return null
    }
    val host = withoutScheme.substringBefore('/')
    val path = withoutScheme.substringAfter('/', "")
    val marker = path.indexOf("/-/")
    if (host.isBlank() || marker <= 0) return null
    val packageName = path.substring(0, marker).trim('/').replace("%2F", "/").replace("%2f", "/")
    return if (isNpmPackageName(packageName)) NpmOrigin("https://$host", packageName) else null
}
