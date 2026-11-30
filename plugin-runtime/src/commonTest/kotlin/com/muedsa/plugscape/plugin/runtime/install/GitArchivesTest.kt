package com.muedsa.plugscape.plugin.runtime.install

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class GitArchivesTest {

    @Test
    fun parsesGitHubRepository() {
        val repository = assertNotNull(GitArchives.parse("https://github.com/owner/repo.git"))
        assertEquals("github.com", repository.host)
        assertEquals("owner", repository.owner)
        assertEquals("repo", repository.repo)
        assertEquals(GitProvider.GITHUB, repository.provider)
        assertEquals(
            "https://github.com/owner/repo/archive/v1.2.0.zip",
            GitArchives.archiveUrl(repository, "v1.2.0"),
        )
    }

    @Test
    fun parsesGitLabAndBuildsArchiveUrl() {
        val repository = assertNotNull(GitArchives.parse("https://gitlab.com/group/project"))
        assertEquals(GitProvider.GITLAB, repository.provider)
        assertEquals(
            "https://gitlab.com/group/project/-/archive/v1.0.0/project-v1.0.0.zip",
            GitArchives.archiveUrl(repository, "v1.0.0"),
        )
    }

    @Test
    fun rejectsInvalidRepositoryAndRef() {
        assertNull(GitArchives.parse("https://github.com/only-owner"))
        assertNull(GitArchives.parse("file:///tmp/repo"))
        val repository = assertNotNull(GitArchives.parse("https://github.com/owner/repo"))
        assertNull(GitArchives.archiveUrl(repository, "../evil"))
        assertNull(GitArchives.archiveUrl(repository, "/absolute"))
    }
}
