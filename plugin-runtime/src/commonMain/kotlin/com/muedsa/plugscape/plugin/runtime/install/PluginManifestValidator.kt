package com.muedsa.plugscape.plugin.runtime.install

import com.muedsa.plugscape.plugin.api.PluginManifest
import com.muedsa.plugscape.plugin.runtime.PluginApiVersion
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toPath

private val windowsDeviceName = Regex(
    "CON|PRN|AUX|NUL|(?:COM|LPT)[1-9¹²³]",
    RegexOption.IGNORE_CASE,
)

/** 插件包在不同平台间通用，路径段按 Windows 和 Unix 均可安全使用的规则校验。 */
internal fun isPortablePathComponent(value: String): Boolean =
    value.isNotBlank() &&
        !value.endsWith('.') &&
        !value.endsWith(' ') &&
        value.none { it.code < 32 || it in "/\\:*?\"<>|" } &&
        !windowsDeviceName.matches(value.substringBefore('.').trimEnd())

/** 避免 Okio 按当前平台解读另一平台的路径分隔符，先校验再组装相对路径。 */
internal fun packageRelativePath(value: String, field: String): Path {
    val normalizedSeparators = value.replace('\\', '/')
    val parts = normalizedSeparators.split('/').filterNot { it.isEmpty() || it == "." }
    if (value.isBlank() || normalizedSeparators.startsWith('/') || !parts.all(::isPortablePathComponent)) {
        throw InstallException(InstallErrorCode.INVALID_PACKAGE, "invalid $field path")
    }
    return parts.joinToString("/").ifEmpty { "." }.toPath()
}

/** 归一后的路径必须仍指向调用方指定的文件，拒绝符号链接、目录联接和平台别名。 */
internal fun FileSystem.checkPackagePath(path: Path) {
    if (canonicalize(path) != path) {
        throw InstallException(InstallErrorCode.INVALID_PACKAGE, "path resolves outside its declared location: $path")
    }
}

/** 校验安装包清单、宿主支持的 API 主版本与入口路径。 */
internal object PluginManifestValidator {

    private val ID_PATTERN = Regex("^[a-z0-9._-]{3,64}$")

    fun validateId(pluginId: String) {
        if (!ID_PATTERN.matches(pluginId) || !isPortablePathComponent(pluginId)) {
            throw InstallException(InstallErrorCode.INVALID_PACKAGE, "invalid plugin id: $pluginId")
        }
    }

    fun validate(manifest: PluginManifest, packageRoot: Path, fileSystem: FileSystem) {
        validateId(manifest.id)
        if (!isPortablePathComponent(manifest.version)) {
            throw InstallException(InstallErrorCode.INVALID_PACKAGE, "invalid plugin version")
        }
        val pageIds = mutableSetOf<String>()
        if (manifest.pages.any { it.id.isBlank() || it.title.isBlank() || !pageIds.add(it.id) }) {
            throw InstallException(InstallErrorCode.INVALID_PACKAGE, "invalid or duplicate plugin page")
        }
        val channelIds = mutableSetOf<String>()
        if (manifest.channels.any { it.id.isBlank() || it.title.isBlank() || !channelIds.add(it.id) }) {
            throw InstallException(InstallErrorCode.INVALID_PACKAGE, "渠道 ID 和标题不能为空，渠道 ID 必须唯一")
        }
        if (!PluginApiVersion.supports(manifest.apiVersion)) {
            throw InstallException(
                InstallErrorCode.UNSUPPORTED_API,
                "unsupported apiVersion ${manifest.apiVersion}; host supports ${PluginApiVersion.MAJOR}.x",
            )
        }
        entryFile(manifest, packageRoot, fileSystem)
    }

    fun entryFile(manifest: PluginManifest, packageRoot: Path, fileSystem: FileSystem): Path {
        val path = packageRoot.resolve(packageRelativePath(manifest.entry, "entry"), normalize = true)
        if (fileSystem.metadataOrNull(path)?.isRegularFile != true) {
            throw InstallException(
                InstallErrorCode.INVALID_PACKAGE,
                "entry '${manifest.entry}' not found in plugin package",
            )
        }
        fileSystem.checkPackagePath(path)
        return path
    }
}
