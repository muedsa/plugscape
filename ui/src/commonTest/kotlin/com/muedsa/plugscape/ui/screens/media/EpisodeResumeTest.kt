package com.muedsa.plugscape.ui.screens.media

import com.muedsa.plugscape.core.EpisodeProgress
import com.muedsa.plugscape.core.progressFor
import com.muedsa.plugscape.plugin.api.Episode
import com.muedsa.plugscape.plugin.api.MediaDetail
import com.muedsa.plugscape.plugin.api.PlaySource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class EpisodeResumeTest {
    @Test
    fun resumesWithSharedIdentityWhenOriginalLineIsMissing() {
        val other = Episode("1", "特别篇")
        val replacement = Episode("backup-4", "第 1 集", canonicalEpisodeId = "s01e01")
        val detail = MediaDetail("media", "作品", playSources = listOf(
            PlaySource("extras", "特别篇", listOf(other)),
            PlaySource("backup", "备用线路", listOf(replacement)),
        ))
        val progress = EpisodeProgress("1", positionMs = 15_000, lineId = "main", canonicalEpisodeId = "s01e01")

        assertEquals(replacement to "backup", detail.findEpisode(progress))
        assertNull(detail.findEpisode(progress.copy(canonicalEpisodeId = null)))
    }

    @Test
    fun prefersOriginalLineAfterAnEpisodeIdChanges() {
        val replacement = Episode("new-id", "第 1 集", canonicalEpisodeId = "s01e01")
        val backup = Episode("1", "第 1 集", canonicalEpisodeId = "s01e01")
        val detail = MediaDetail("media", "作品", playSources = listOf(
            PlaySource("backup", "备用线路", listOf(backup)),
            PlaySource("main", "主线路", listOf(replacement)),
        ))
        val progress = EpisodeProgress("1", positionMs = 15_000, lineId = "main", canonicalEpisodeId = "s01e01")

        assertEquals(replacement to "main", detail.findEpisode(progress))
    }

    @Test
    fun findsOldProgressOnlyOnItsOriginalLineUntilSharedProgressExists() {
        val episode = Episode("1", "第 1 集", canonicalEpisodeId = "s01e01")
        val original = EpisodeProgress("1", positionMs = 15_000, lineId = "main")
        val oldProgress = mapOf(original.progressKey to original)
        assertEquals(original, oldProgress.progressFor(episode, "main"))
        assertNull(oldProgress.progressFor(episode, "backup"))

        val shared = original.copy(episodeId = "backup-4", lineId = "backup", canonicalEpisodeId = "s01e01", positionMs = 19_000)
        val upgraded = oldProgress + (shared.progressKey to shared)
        assertEquals(shared, upgraded.progressFor(episode, "main"))
        assertEquals(shared, upgraded.progressFor(episode.copy(id = "backup-4"), "backup"))
    }
}
