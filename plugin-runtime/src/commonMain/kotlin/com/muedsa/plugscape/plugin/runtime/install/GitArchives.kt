package com.muedsa.plugscape.plugin.runtime.install

enum class GitProvider {
    GITHUB,
    GITLAB,
    GITEA,
    UNKNOWN,
}

data class GitRepository(
    val host: String,
    val owner: String,
    val repo: String,
    val provider: GitProvider,
) {
    val webUrl: String get() = "https://$host/$owner/$repo"
}

/** 按 Git 托管平台构造归档、标签 API 和原始清单地址。仓库来源统一保留为 HTTPS 网页地址。 */
object GitArchives {

    fun parse(repoUrl: String): GitRepository? {
        val trimmed = repoUrl.trim().removeSuffix("/").removeSuffix(".git")
        val withoutScheme = when {
            trimmed.startsWith("https://", ignoreCase = true) -> trimmed.substring(8)
            trimmed.startsWith("http://", ignoreCase = true) -> trimmed.substring(7)
            else -> return null
        }
        val segments = withoutScheme.split('/').filter { it.isNotBlank() }
        if (segments.size < 3) return null
        val host = segments[0].lowercase()
        val owner = segments[1]
        val repo = segments[2]
        if (owner.isBlank() || repo.isBlank()) return null
        return GitRepository(
            host = host,
            owner = owner,
            repo = repo,
            provider = when (host) {
                "github.com", "www.github.com" -> GitProvider.GITHUB
                "gitlab.com", "www.gitlab.com" -> GitProvider.GITLAB
                else -> if (host.contains("gitea")) GitProvider.GITEA else GitProvider.UNKNOWN
            },
        )
    }

    fun archiveUrl(repository: GitRepository, ref: String): String? {
        if (ref.isBlank() || ref.startsWith("/") || ref.split('/').contains("..")) return null
        return when (repository.provider) {
            GitProvider.GITHUB -> "https://github.com/${repository.owner}/${repository.repo}/archive/$ref.zip"
            GitProvider.GITLAB ->
                "https://${repository.host}/${repository.owner}/${repository.repo}/-/archive/$ref/${repository.repo}-$ref.zip"

            GitProvider.GITEA, GitProvider.UNKNOWN ->
                "https://${repository.host}/${repository.owner}/${repository.repo}/archive/$ref.zip"
        }
    }

    fun tagsApiUrl(repository: GitRepository): String? = when (repository.provider) {
        GitProvider.GITHUB -> "https://api.github.com/repos/${repository.owner}/${repository.repo}/tags?per_page=100"
        GitProvider.GITLAB ->
            "https://${repository.host}/api/v4/projects/${repository.owner}%2F${repository.repo}/repository/tags?per_page=100"

        GitProvider.GITEA, GitProvider.UNKNOWN ->
            "https://${repository.host}/api/v1/repos/${repository.owner}/${repository.repo}/tags?per_page=100"
    }

    fun rawManifestUrl(repository: GitRepository, branch: String): String? {
        if (branch.isBlank() || branch.startsWith("/") || branch.contains("..")) return null
        return when (repository.provider) {
            GitProvider.GITHUB ->
                "https://raw.githubusercontent.com/${repository.owner}/${repository.repo}/$branch/plugin.json"

            GitProvider.GITLAB ->
                "https://${repository.host}/${repository.owner}/${repository.repo}/-/raw/$branch/plugin.json"

            GitProvider.GITEA, GitProvider.UNKNOWN ->
                "https://${repository.host}/${repository.owner}/${repository.repo}/raw/branch/$branch/plugin.json"
        }
    }
}
