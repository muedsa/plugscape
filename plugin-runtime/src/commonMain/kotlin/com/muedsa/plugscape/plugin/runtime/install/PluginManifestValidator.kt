package com.muedsa.plugscape.plugin.runtime.install

import com.muedsa.plugscape.plugin.api.PluginManifest
import com.muedsa.plugscape.plugin.api.SettingField
import com.muedsa.plugscape.plugin.runtime.PluginApiVersion
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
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

    // 安装和重新读取已安装清单使用相同的 JSON 规则。宽松模式会把 true、123 等当成字符串默认值。
    // 错误会展示给用户，只保留字段路径和原因，避免把相邻的密码等配置原文一并显示。
    @OptIn(ExperimentalSerializationApi::class)
    val json = Json {
        ignoreUnknownKeys = true
        exceptionsWithDebugInfo = false
    }

    private val ID_PATTERN = Regex("^[a-z0-9._-]{3,64}$")
    private val settingTypes = setOf(
        "text", "textarea", "password", "number", "switch", "checkbox", "select", "multiselect", "hidden",
    )
    // 只接受十进制和科学计数法，避免 JVM 特有的十六进制浮点数和类型后缀在 JS 中产生不同的值。
    private val decimal = Regex("""[+-]?(?:[0-9]+(?:\.[0-9]*)?|\.[0-9]+)(?:[eE][+-]?[0-9]+)?""")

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
        validateSettings(manifest.settings)
        entryFile(manifest, packageRoot, fileSystem)
    }

    /** 只检查静态声明，不读取用户已保存的值，也不要求必填项在安装时就有默认值。 */
    fun validateSettings(fields: List<SettingField>) {
        if (fields.isEmpty()) return
        val keys = mutableSetOf<String>()
        fields.forEachIndexed { index, field ->
            fun invalid(path: String, reason: String): Nothing =
                throw InstallException(InstallErrorCode.INVALID_PACKAGE, "plugin.json 的 settings[$index].$path $reason")

            // 隐藏字段也会进入 settings.get 和页面上下文，必须与可见字段共用同一套键。
            if (field.key.isBlank()) invalid("key", "不能为空")
            if (!keys.add(field.key)) invalid("key", "与前面的设置键重复")
            if (field.type !in settingTypes) invalid("type", "不是宿主支持的设置类型")
            if ((field.type == "select" || field.type == "multiselect") && field.options.isEmpty()) {
                invalid("options", "必须提供至少一个选项")
            }
            val values = mutableSetOf<String>()
            field.options.forEachIndexed { optionIndex, option ->
                if (option.label.isBlank()) invalid("options[$optionIndex].label", "不能为空")
                // 空字符串也可表示“自动”，按照存储时的原始字符串比较，不裁剪或转换大小写。
                if (!values.add(option.value)) invalid("options[$optionIndex].value", "与同一设置的其他选项重复")
            }

            val default = field.default ?: return@forEachIndexed
            when (field.type) {
                "switch", "checkbox" -> if (default != "true" && default != "false") {
                    invalid("default", "必须是字符串 true 或 false")
                }
                "number" -> if (!decimal.matches(default) || default.toDoubleOrNull()?.isFinite() != true) {
                    invalid("default", "必须是有限的十进制数字字符串")
                }
                "select" -> if (default !in values) invalid("default", "必须是已声明的选项值")
                "multiselect" -> {
                    // 先按列表解析以发现重复选择。不能直接转为集合，也不能用逗号分隔带标点的选项。
                    val selected = try {
                        json.decodeFromString<List<String>>(default)
                    } catch (_: SerializationException) {
                        invalid("default", "必须是由字符串数组编码而成的 JSON 字符串")
                    }
                    if (selected.any { it !in values }) invalid("default", "包含未声明的选项值")
                    if (selected.distinct().size != selected.size) invalid("default", "不能重复选择同一选项")
                }
            }
        }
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
