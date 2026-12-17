package com.muedsa.plugscape.ui.screens.sources

import com.muedsa.plugscape.core.InstalledPlugin
import com.muedsa.plugscape.core.NpmOrigin
import com.muedsa.plugscape.core.PluginReleaseCatalog
import com.muedsa.plugscape.core.ReleaseAssetRef
import com.muedsa.plugscape.core.ReleaseOrigin
import com.muedsa.plugscape.core.ReleaseProviderInfo
import com.muedsa.plugscape.core.ReleaseRef
import com.muedsa.plugscape.core.ReleaseRepositoryRef
import com.muedsa.plugscape.core.UnavailablePlugin
import com.muedsa.plugscape.plugin.api.PluginManifest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class InstallationSourceInfoTest {
    private val plugin = InstalledPlugin(PluginManifest("com.test.example", "示例", "1.0.0", "1.0", entry = "main.js"))
    private val github = ReleaseRepositoryRef("github", "author/demo", "https://github.com/author/demo")
    private val gitee = ReleaseRepositoryRef("gitee", "author/demo", "https://gitee.com/author/demo")
    private val catalog = object : PluginReleaseCatalog {
        override val providers = listOf(ReleaseProviderInfo("github", "GitHub"), ReleaseProviderInfo("gitee", "Gitee"))
        override fun parseRepository(providerId: String, input: String) =
            listOf(github, gitee).firstOrNull { it.providerId == providerId && it.webUrl == input }

        override suspend fun listReleases(repository: ReleaseRepositoryRef, cursor: String?) = error("展示来源不应联网")
        override suspend fun listAssets(release: ReleaseRef) = error("展示来源不应联网")
    }

    @Test
    fun usesProviderNameAndReleaseTagEvenWhenDisabled() {
        for ((repo, label) in listOf(github to "GitHub", gitee to "Gitee")) {
            val release = ReleaseRef(repo, "100", "plugin-v1.0.0")
            val origin = ReleaseOrigin(ReleaseAssetRef(release, "101", "demo.zip"))
            val info = plugin.copy(enabled = false, releaseOrigin = origin).installationSourceInfo(catalog)
            assertEquals(label, info.label)
            assertEquals(listOf("来源仓库" to "author/demo", "发行版本" to "plugin-v1.0.0"), info.details)
            assertNull(info.rebindRepository)
        }
    }

    @Test
    fun npmShowsTheRegistryWithoutCredentialsInsteadOfTheDownloadHost() {
        val npm = NpmOrigin("https://user:pw@mirror.example:8443/npm/team/?token=test#private", "@scope/demo")
        val info = plugin.copy(npmOrigin = npm, sourceUrl = github.webUrl, sourceRef = "1.0.0")
            .installationSourceInfo(catalog)
        assertEquals("npm", info.label)
        assertEquals(
            listOf("包名" to "@scope/demo", "仓库地址" to "https://mirror.example:8443/npm/team"),
            info.details,
        )
        assertNull(info.rebindRepository)
        assertEquals("https://registry.npmjs.org", npm.copy(registryUrl = "https://registry.npmjs.org/").displayRegistryUrl())
    }

    @Test
    fun onlyUsableLegacyRepositoriesCanBeRebound() {
        val info = plugin.copy(sourceUrl = gitee.webUrl, sourceRef = "main").installationSourceInfo(catalog)
        assertEquals("Gitee", info.label)
        assertEquals(listOf("来源仓库" to "author/demo"), info.details)
        assertEquals(gitee, info.rebindRepository)
        val broken = UnavailablePlugin(
            plugin.pluginId, plugin.version, UnavailablePlugin.Reason.PACKAGE,
            sourceUrl = gitee.webUrl, sourceRef = "main",
        ).installationSourceInfo(catalog)
        assertEquals(info.copy(rebindRepository = null), broken)
    }

    @Test
    fun distinguishesManualInstallFromUnrecognizedHistoryWithoutShowingRawAddresses() {
        assertEquals(InstallationSourceInfo("手动安装"), plugin.installationSourceInfo(null))
        val other = plugin.copy(sourceUrl = "https://other.example/file?signature=private", sourceRef = "ref")
        assertEquals(InstallationSourceInfo("来源未知"), other.installationSourceInfo(catalog))
    }
}
