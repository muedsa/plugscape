package com.muedsa.plugscape.ui.screens.home

import com.muedsa.plugscape.core.InstalledPlugin
import com.muedsa.plugscape.plugin.api.ChannelRef
import com.muedsa.plugscape.plugin.api.PluginChannel
import com.muedsa.plugscape.plugin.api.PluginManifest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class HomeChannelsTest {
    @Test
    fun selectsOnlySubscribedChannelsInUserOrderAndRestoresEnabledSources() {
        val first = InstalledPlugin(
            PluginManifest(
                "com.test.first", "第一个插件", "1.0.0", "1.0",
                entry = "main.js",
                channels = listOf(PluginChannel("popular", "热门"), PluginChannel("latest", "最新")),
            ),
        )
        val second = InstalledPlugin(
            PluginManifest(
                "com.test.second", "第二个插件", "1.0.0", "1.0",
                entry = "main.js",
                channels = listOf(PluginChannel("popular", "热门")),
            ),
            enabled = false,
        )
        val firstPopular = ChannelRef(first.manifest.id, "popular")
        val firstLatest = ChannelRef(first.manifest.id, "latest")
        val secondPopular = ChannelRef(second.manifest.id, "popular")
        val removed = ChannelRef(first.manifest.id, "removed")

        val available = availableHomeChannels(listOf(first, second))
        assertEquals(setOf(firstPopular, firstLatest, secondPopular), available.keys)
        assertTrue(subscribedHomeChannels(available, emptyList()).isEmpty())

        val subscriptions = listOf(secondPopular, firstLatest, removed, firstPopular, firstLatest)
        assertEquals(
            listOf(firstLatest, firstPopular),
            subscribedHomeChannels(available, subscriptions).map { it.ref },
        )
        val reenabled = availableHomeChannels(listOf(first, second.copy(enabled = true)))
        assertEquals(
            listOf(secondPopular, firstLatest, firstPopular),
            subscribedHomeChannels(reenabled, subscriptions).map { it.ref },
        )
    }
}
