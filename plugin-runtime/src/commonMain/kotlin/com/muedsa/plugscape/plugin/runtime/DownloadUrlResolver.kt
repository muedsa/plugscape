package com.muedsa.plugscape.plugin.runtime

/**
 * 由调用方标识请求用途，供加速策略区分归档下载、API 与 registry 请求。
 */
enum class DownloadKind {
    GITHUB_DOWNLOAD,
    GITHUB_API,
    NPM_REGISTRY,
    OTHER,
}

data class AcceleratorSettings(
    val githubEnabled: Boolean = false,
    val githubPrefix: String = DEFAULT_GITHUB_PREFIX,
    val npmEnabled: Boolean = false,
    val npmRegistry: String = DEFAULT_NPM_REGISTRY,
    val fallbackDirect: Boolean = true,
) {
    companion object {
        const val DEFAULT_GITHUB_PREFIX = "https://gh-proxy.org/"
        const val DEFAULT_NPM_REGISTRY = "https://registry.npmmirror.com"
        internal const val OFFICIAL_NPM_REGISTRY = "https://registry.npmjs.org"
    }
}

/** 解析得到的首选地址，以及可由调用方尝试的直连地址。 */
data class ResolvedUrl(
    val primary: String,
    val fallback: String?,
    val accelerated: Boolean,
)

/**
 * 为公开的 GitHub 请求加代理前缀，或把 npm 官方 registry 地址换成镜像。
 * 由调用方通过 hasCredentials 标记含凭据请求以强制直连。加速配置无效时也使用原地址。
 * 允许回退时一并返回原地址，由发起请求的服务决定何时重试。
 */
class DownloadUrlResolver(
    private val settings: AcceleratorSettings,
) {

    fun resolve(
        url: String,
        kind: DownloadKind,
        hasCredentials: Boolean = false,
    ): ResolvedUrl {
        if (hasCredentials) return direct(url)

        return when (kind) {
            DownloadKind.GITHUB_DOWNLOAD -> resolveGitHub(url, GITHUB_DOWNLOAD_HOSTS)
            DownloadKind.GITHUB_API -> resolveGitHub(url, GITHUB_API_HOSTS)
            DownloadKind.NPM_REGISTRY -> resolveNpm(url)
            else -> direct(url)
        }
    }

    private fun resolveGitHub(url: String, allowedHosts: Set<String>): ResolvedUrl {
        if (!settings.githubEnabled) return direct(url)
        val prefix = normalizePrefix(settings.githubPrefix) ?: return direct(url)
        val host = hostOf(url) ?: return direct(url)
        if (host !in allowedHosts) return direct(url)

        return ResolvedUrl(
            primary = prefix + url,
            fallback = if (settings.fallbackDirect) url else null,
            accelerated = true,
        )
    }

    private fun resolveNpm(url: String): ResolvedUrl {
        if (!settings.npmEnabled) return direct(url)
        val registry = normalizeBase(settings.npmRegistry) ?: return direct(url)
        val official = AcceleratorSettings.OFFICIAL_NPM_REGISTRY
        if (!url.startsWith(official, ignoreCase = true)) {
            return direct(url)
        }
        val rewritten = registry + url.substring(official.length)
        return ResolvedUrl(
            primary = rewritten,
            fallback = if (settings.fallbackDirect) url else null,
            accelerated = true,
        )
    }

    private fun direct(url: String) = ResolvedUrl(primary = url, fallback = null, accelerated = false)

    private fun normalizePrefix(raw: String): String? {
        val value = normalizeBase(raw) ?: return null
        return if (value.endsWith("/")) value else "$value/"
    }

    private fun normalizeBase(raw: String): String? {
        val value = raw.trim().trimEnd('/')
        if (!value.startsWith("https://", ignoreCase = true)) return null
        // 禁止 userinfo（https://user@host/...）
        val authority = value.removePrefix("https://")
        if (authority.isEmpty() || authority.contains('@')) return null
        return value
    }

    private fun hostOf(url: String): String? {
        val schemeEnd = url.indexOf("://")
        if (schemeEnd < 0) return null
        val start = schemeEnd + 3
        val pathStart = url.indexOf('/', start).let { if (it < 0) url.length else it }
        var authority = url.substring(start, pathStart)
        if (authority.contains('@')) authority = authority.substringAfterLast('@')
        return authority.substringBefore(':').lowercase()
    }

    private companion object {
        val GITHUB_API_HOSTS = setOf("api.github.com")

        val GITHUB_DOWNLOAD_HOSTS = setOf(
            "github.com",
            "www.github.com",
            "codeload.github.com",
            "raw.githubusercontent.com",
            "objects.githubusercontent.com",
            "release-assets.githubusercontent.com",
            "github-releases.githubusercontent.com",
            "gist.github.com",
            "gist.githubusercontent.com",
        )
    }
}
