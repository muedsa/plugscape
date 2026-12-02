package com.muedsa.plugscape.plugin.runtime.update

data class NpmPackageRef(
    val packageName: String,
    val registry: String,
)

/** 从 npm tarball 路径恢复包名和 registry 地址，保留作用域包名供更新查询。 */
fun npmPackageRef(tarballUrl: String): NpmPackageRef? {
    val withoutScheme = when {
        tarballUrl.startsWith("https://") -> tarballUrl.substring(8)
        tarballUrl.startsWith("http://") -> tarballUrl.substring(7)
        else -> return null
    }
    val host = withoutScheme.substringBefore('/')
    val path = withoutScheme.substringAfter('/', "")
    val marker = path.indexOf("/-/")
    if (host.isBlank() || marker <= 0) return null
    val packagePath = path.substring(0, marker).trim('/')
    if (packagePath.isBlank()) return null
    return NpmPackageRef(
        packageName = packagePath.replace("%2F", "/").replace("%2f", "/"),
        registry = "https://$host",
    )
}
