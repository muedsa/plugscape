package com.muedsa.plugscape.plugin.runtime

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DownloadUrlResolverTest {

    private val github = AcceleratorSettings(
        githubEnabled = true,
        githubPrefix = "https://gh-proxy.org/",
    )

    private val npm = AcceleratorSettings(
        npmEnabled = true,
        npmRegistry = "https://registry.npmmirror.com",
    )

    @Test
    fun rewritesGitHubArchive() {
        val result = DownloadUrlResolver(github).resolve(
            "https://github.com/owner/repo/archive/refs/tags/v1.3.0.zip",
            DownloadKind.GITHUB_DOWNLOAD,
        )
        assertEquals(
            "https://gh-proxy.org/https://github.com/owner/repo/archive/refs/tags/v1.3.0.zip",
            result.primary,
        )
        assertEquals(
            "https://github.com/owner/repo/archive/refs/tags/v1.3.0.zip",
            result.fallback,
        )
        assertTrue(result.accelerated)
    }

    @Test
    fun rewritesRawAndCodeload() {
        val resolver = DownloadUrlResolver(github)
        assertEquals(
            "https://gh-proxy.org/https://raw.githubusercontent.com/o/r/main/plugin.json",
            resolver.resolve(
                "https://raw.githubusercontent.com/o/r/main/plugin.json",
                DownloadKind.GITHUB_DOWNLOAD,
            ).primary,
        )
        assertEquals(
            "https://gh-proxy.org/https://codeload.github.com/o/r/tar.gz/abc",
            resolver.resolve(
                "https://codeload.github.com/o/r/tar.gz/abc",
                DownloadKind.GITHUB_DOWNLOAD,
            ).primary,
        )
    }

    @Test
    fun leavesOtherHostsUntouched() {
        val result = DownloadUrlResolver(github).resolve(
            "https://example.com/plugin.zip",
            DownloadKind.GITHUB_DOWNLOAD,
        )
        assertEquals("https://example.com/plugin.zip", result.primary)
        assertNull(result.fallback)
        assertFalse(result.accelerated)
    }

    @Test
    fun disabledAcceleratorKeepsDirect() {
        val result = DownloadUrlResolver(AcceleratorSettings()).resolve(
            "https://github.com/o/r/archive/v1.zip",
            DownloadKind.GITHUB_DOWNLOAD,
        )
        assertEquals("https://github.com/o/r/archive/v1.zip", result.primary)
        assertFalse(result.accelerated)
    }

    @Test
    fun credentialsAlwaysBypassAccelerator() {
        val result = DownloadUrlResolver(github).resolve(
            "https://github.com/o/r/archive/v1.zip",
            DownloadKind.GITHUB_DOWNLOAD,
            hasCredentials = true,
        )
        assertEquals("https://github.com/o/r/archive/v1.zip", result.primary)
        assertFalse(result.accelerated)
    }

    @Test
    fun rewritesNpmRegistryAndScopedPackage() {
        val result = DownloadUrlResolver(npm).resolve(
            "https://registry.npmjs.org/@scope%2Fplugin",
            DownloadKind.NPM_REGISTRY,
        )
        assertEquals("https://registry.npmmirror.com/@scope%2Fplugin", result.primary)
        assertEquals("https://registry.npmjs.org/@scope%2Fplugin", result.fallback)
        assertTrue(result.accelerated)
    }

    @Test
    fun rewritesNpmTarball() {
        val result = DownloadUrlResolver(npm).resolve(
            "https://registry.npmjs.org/@scope/plugin/-/plugin-1.0.0.tgz",
            DownloadKind.NPM_REGISTRY,
        )
        assertEquals(
            "https://registry.npmmirror.com/@scope/plugin/-/plugin-1.0.0.tgz",
            result.primary,
        )
    }

    @Test
    fun invalidPrefixFallsBackToDirect() {
        val settings = AcceleratorSettings(
            githubEnabled = true,
            githubPrefix = "http://gh-proxy.org/",
        )
        val result = DownloadUrlResolver(settings).resolve(
            "https://github.com/o/r/archive/v1.zip",
            DownloadKind.GITHUB_DOWNLOAD,
        )
        assertEquals("https://github.com/o/r/archive/v1.zip", result.primary)
        assertFalse(result.accelerated)
    }

    @Test
    fun githubApiIsNotRewritten() {
        val result = DownloadUrlResolver(github).resolve(
            "https://api.github.com/repos/o/r/tags",
            DownloadKind.GITHUB_API,
        )
        assertEquals("https://api.github.com/repos/o/r/tags", result.primary)
        assertFalse(result.accelerated)
    }
}
