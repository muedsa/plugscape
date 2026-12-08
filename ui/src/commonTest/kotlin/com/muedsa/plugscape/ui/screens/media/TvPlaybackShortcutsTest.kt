package com.muedsa.plugscape.ui.screens.media

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class TvPlaybackShortcutsTest {
    private val shortcuts = TvPlaybackShortcuts()

    @Test
    fun commitsHeldSeekOnlyOnReleaseAndUsesTheLatestDuration() {
        assertEquals(TvPlaybackCommand.ShowProgress, press(Key.DirectionRight))
        val preview = requireNotNull(shortcuts.preview)
        assertEquals(40_000L, preview.positionMs)
        assertEquals(TvPlaybackCommand.Consumed, press(Key.DirectionRight))
        assertEquals(40_000L, preview.positionMs)

        preview.advance(90_000L)
        preview.advance(90_000L)
        assertEquals(60_000L, preview.positionMs)
        assertEquals(TvPlaybackCommand.Seek(55_000L), release(Key.DirectionRight, durationMs = 55_000L))
        assertNull(shortcuts.preview)
        assertNull(release(Key.DirectionRight))
    }

    @Test
    fun seeksBackToZeroAndConsumesShortcutsWhenSeekIsUnavailable() {
        assertEquals(TvPlaybackCommand.ShowProgress, press(Key.DirectionLeft, positionMs = 4_000L))
        assertEquals(TvPlaybackCommand.Seek(0L), release(Key.DirectionLeft))

        assertEquals(TvPlaybackCommand.ShowProgress, press(Key.DirectionRight, durationMs = null))
        assertNull(shortcuts.preview)
        assertEquals(TvPlaybackCommand.Consumed, release(Key.DirectionRight, durationMs = null))
    }

    @Test
    fun opensControlsAndDispatchesPlaybackActionOnlyFromWatching() {
        assertEquals(TvPlaybackCommand.Consumed, press(Key.DirectionCenter))
        assertEquals(TvPlaybackCommand.Consumed, press(Key.DirectionCenter))
        assertEquals(TvPlaybackCommand.PrimaryAction, release(Key.DirectionCenter))
        assertEquals(TvPlaybackCommand.Consumed, press(Key.DirectionDown))
        assertEquals(TvPlaybackCommand.OpenControls, release(Key.DirectionDown))

        assertNull(press(Key.DirectionRight, watching = false))
        assertNull(press(Key.DirectionCenter, watching = false))
        assertNull(release(Key.DirectionCenter, watching = false))
    }

    @Test
    fun cancelledGestureConsumesReleaseAfterFocusMovesToControls() {
        assertEquals(TvPlaybackCommand.ShowProgress, press(Key.DirectionRight))
        shortcuts.cancel()
        assertNull(shortcuts.preview)
        assertEquals(TvPlaybackCommand.Consumed, press(Key.DirectionRight, watching = false))
        assertEquals(TvPlaybackCommand.Consumed, release(Key.DirectionRight, watching = false))
        assertNull(press(Key.DirectionRight, watching = false))
    }

    @Test
    fun liveWindowConsumesSeekKeysAndUsesThePrimaryAction() {
        for (key in listOf(Key.DirectionLeft, Key.DirectionRight)) {
            assertEquals(TvPlaybackCommand.Consumed, press(key, live = true))
            assertNull(shortcuts.preview)
            assertEquals(TvPlaybackCommand.Consumed, release(key, live = true))
        }
        assertEquals(TvPlaybackCommand.Consumed, press(Key.DirectionCenter, live = true))
        assertEquals(TvPlaybackCommand.Consumed, press(Key.DirectionCenter, live = true))
        assertEquals(TvPlaybackCommand.PrimaryAction, release(Key.DirectionCenter, live = true))
        assertEquals(TvPlaybackCommand.Consumed, press(Key.DirectionDown, live = true))
        assertEquals(TvPlaybackCommand.OpenControls, release(Key.DirectionDown, live = true))
    }

    @Test
    fun ignoresPendingSeekWhenPlayerDetectsLiveBeforeRelease() {
        assertEquals(TvPlaybackCommand.ShowProgress, press(Key.DirectionRight))
        assertEquals(TvPlaybackCommand.Consumed, release(Key.DirectionRight, live = true))
        assertNull(shortcuts.preview)
    }

    private fun press(
        key: Key,
        watching: Boolean = true,
        durationMs: Long? = 90_000L,
        positionMs: Long = 30_000L,
        live: Boolean = false,
    ) = shortcuts.handle(key, KeyEventType.KeyDown, watching, live, durationMs) { positionMs }

    private fun release(key: Key, watching: Boolean = true, durationMs: Long? = 90_000L, live: Boolean = false) =
        shortcuts.handle(key, KeyEventType.KeyUp, watching, live, durationMs) { error("松开按键时应使用预览位置") }
}
