package com.muedsa.plugscape.ui.screens.home

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.muedsa.plugscape.core.InstalledPlugin
import com.muedsa.plugscape.core.runCatchingCancellable
import com.muedsa.plugscape.plugin.api.ChannelContent
import com.muedsa.plugscape.plugin.api.ChannelRef
import com.muedsa.plugscape.plugin.api.PluginChannel
import com.muedsa.plugscape.plugin.api.SourceGateway
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

internal data class HomeChannel(val plugin: InstalledPlugin, val declaration: PluginChannel) {
    val ref = ChannelRef(plugin.manifest.id, declaration.id)
    val title = "${plugin.manifest.name} · ${declaration.title}"
}

/** 长度区别渠道 ID 与惰性网格附加的标题、分行后缀。 */
internal fun ChannelRef.homeItemKey(): String = "channel:$sourceId:${channelId.length}:$channelId"

internal fun availableHomeChannels(sources: List<InstalledPlugin>): Map<ChannelRef, HomeChannel> =
    sources.flatMap { plugin -> plugin.manifest.channels.map { HomeChannel(plugin, it) } }
        .associateBy(HomeChannel::ref)

/** 以用户保存的顺序选出当前可加载的渠道。保留设置中那些暂时不可用的订阅。 */
internal fun subscribedHomeChannels(
    available: Map<ChannelRef, HomeChannel>,
    subscriptions: List<ChannelRef>,
): List<HomeChannel> = subscriptions.distinct().mapNotNull { ref -> available[ref]?.takeIf { it.plugin.enabled } }

internal data class HomeChannelLoad(
    val channel: HomeChannel,
    val result: Result<ChannelContent>?,
    val retry: () -> Unit,
)

/** 订阅身份对应独立请求状态，重排时移动已有状态，重试或更新安装实例时重新查询。 */
@Composable
internal fun rememberHomeChannelLoads(
    channels: List<HomeChannel>,
    gateway: SourceGateway,
): List<HomeChannelLoad> {
    val permits = remember(gateway) { Semaphore(4) }
    return channels.map { channel ->
        key(channel.ref) {
            var attempt by remember { mutableIntStateOf(0) }
            val result = remember(gateway, channel.plugin.installPath, channel.plugin.version, attempt) {
                mutableStateOf<Result<ChannelContent>?>(null)
            }
            LaunchedEffect(result) {
                result.value = permits.withPermit {
                    runCatchingCancellable { gateway.getChannel(channel.ref.sourceId, channel.ref.channelId) }
                }
            }
            HomeChannelLoad(channel, result.value, retry = { attempt++ })
        }
    }
}
