package com.muedsa.plugscape.ui.components

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import com.muedsa.plugscape.core.FavoriteMedia
import com.muedsa.plugscape.core.FavoriteStore
import com.muedsa.plugscape.core.InstalledPlugin
import com.muedsa.plugscape.core.SourceSearchGateway
import com.muedsa.plugscape.core.SourceSearchResult
import com.muedsa.plugscape.core.SourceSearchStatus
import com.muedsa.plugscape.plugin.api.Episode
import com.muedsa.plugscape.plugin.api.MediaDetail
import com.muedsa.plugscape.plugin.api.MediaRow
import com.muedsa.plugscape.plugin.api.MediaSummary
import com.muedsa.plugscape.plugin.api.PageAction
import com.muedsa.plugscape.plugin.api.PluginManifest
import com.muedsa.plugscape.ui.navigation.FocusRestoringScreen
import com.muedsa.plugscape.ui.navigation.ScreenLayers
import com.muedsa.plugscape.ui.screens.home.HomePluginSection
import com.muedsa.plugscape.ui.screens.library.LibraryContent
import com.muedsa.plugscape.ui.screens.library.LibraryPage
import com.muedsa.plugscape.ui.screens.media.MediaDetailScreen
import com.muedsa.plugscape.ui.screens.search.SearchScreen
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** 使用真实 Compose 焦点搜索，验证上下换行与左右浏览、显式恢复之间不会互相覆盖。 */
@OptIn(ExperimentalComposeUiApi::class)
class TvRowFocusTest {
    private val start = FocusRequester()
    private lateinit var manager: FocusManager
    private lateinit var scene: ImageComposeScene
    private var nanos = 0L
    private var focused = ""

    @Composable
    private fun Item(id: String, modifier: Modifier = Modifier) {
        Box(modifier.size(80.dp, 40.dp).onFocusChanged { if (it.isFocused) focused = id }.focusable())
    }

    private fun render() {
        repeat(20) {
            nanos += 16_666_667L
            scene.render(nanos).close()
        }
    }

    private fun withScene(
        content: @Composable () -> Unit,
        width: Int = 320,
        height: Int = 240,
        autoFocus: Boolean = false,
        run: () -> Unit,
    ) {
        scene = ImageComposeScene(width, height, coroutineContext = Dispatchers.Unconfined) {
            manager = LocalFocusManager.current
            Column { content() }
        }
        try {
            render()
            if (!autoFocus) assertTrue(start.requestFocus())
            render()
            run()
        } finally {
            scene.close()
        }
    }

    private fun move(direction: FocusDirection, expected: String) {
        assertTrue(manager.moveFocus(direction), "无法从 $focused 向 $direction 移动")
        render()
        assertEquals(expected, focused, "向 $direction 移动")
    }

    private fun SemanticsNode.focusedNode(): SemanticsNode? =
        if (config.getOrNull(SemanticsProperties.Focused) == true) this
        else children.firstNotNullOfOrNull { it.focusedNode() }

    private fun currentNode() = scene.semanticsOwners.firstNotNullOf { it.rootSemanticsNode.focusedNode() }

    private fun click() {
        assertTrue(currentNode().config[SemanticsActions.OnClick].action!!.invoke())
        render()
    }

    private fun expectText(text: String, direction: FocusDirection? = null) {
        if (direction != null) assertTrue(manager.moveFocus(direction), "无法向 $direction 移动至 $text")
        render()
        val actual = currentNode().config.getOrNull(SemanticsProperties.Text)?.firstOrNull()?.text
        assertEquals(text, actual, "方向 $direction")
    }

    private fun mediaRow(name: String) = MediaRow(
        title = name,
        items = List(5) { MediaSummary(id = "$it", title = "$name-$it") },
    )

    @Test
    fun homeUsesPluginAndChannelHistoryAfterVerticalRecycling() {
        val plugins = listOf("A", "B", "C").map { InstalledPlugin(PluginManifest(it, it, "1", "1.0", "main.js")) }
        withScene({
            LazyColumn {
                item(key = "header") {
                    Column {
                        Item("横幅", Modifier.fillMaxWidth().focusRequester(start))
                        HomePluginSection(plugins, isTv = true, onOpenSource = {}, onManage = {})
                    }
                }
                repeat(10) {
                    mediaSection("row$it", mediaRow("R$it"), 760.dp, MediaGridMode.TV) {}
                }
            }
        }, width = 760, height = 310) {
            expectText("A", FocusDirection.Down)
            expectText("B", FocusDirection.Right)
            expectText("C", FocusDirection.Right)
            expectText("管理首页", FocusDirection.Right)
            expectText("R0-0", FocusDirection.Down)
            expectText("R0-1", FocusDirection.Right)
            for (index in 1..9) expectText("R$index-0", FocusDirection.Down)
            for (index in 8 downTo 1) expectText("R$index-0", FocusDirection.Up)
            expectText("R0-1", FocusDirection.Up)
            expectText("C", FocusDirection.Up)
            move(FocusDirection.Up, "横幅")
        }
    }

    @Test
    fun detailRestoresEpisodeAcrossActionsRangesAndRelatedContent() {
        val detail = MediaDetail(
            id = "work",
            title = "作品",
            episodes = (1..30).map { Episode("$it", "E$it") },
            actions = listOf(PageAction("favorite", "自定义")),
            rows = listOf(mediaRow("相关")),
        )
        withScene({
            MediaDetailScreen(
                detail = detail,
                onPlay = { _, _ -> },
                isTv = true,
                initialEpisodeId = "15",
                onToggleFavorite = {},
                onDetailAction = { _, _ -> },
            )
        }, width = 940, height = 660, autoFocus = true) {
            expectText("E15")
            expectText("E9", FocusDirection.Up)
            expectText("E3", FocusDirection.Up)
            expectText("1–18", FocusDirection.Up)
            expectText("收藏", FocusDirection.Up)
            expectText("自定义", FocusDirection.Right)
            expectText("1–18", FocusDirection.Down)
            expectText("E3", FocusDirection.Down)
            expectText("E9", FocusDirection.Down)
            expectText("E15", FocusDirection.Down)
            expectText("相关-0", FocusDirection.Down)
            expectText("E15", FocusDirection.Up)
        }
    }

    @Test
    fun returningFromDetailFollowsTheRecordOrItsNeighbor() {
        var detail by mutableStateOf(false)
        val favorites = MutableStateFlow(List(24) { FavoriteMedia("test", "Test", "$it", "F$it") })
        val store = object : FavoriteStore {
            override fun favorites(sourceId: String?) = favorites
            override fun contains(sourceId: String, mediaId: String) = flowOf(true)
            override suspend fun toggle(media: FavoriteMedia) = error("不应调用")
            override suspend fun remove(sourceId: String, mediaId: String) = error("不应调用")
        }
        withScene({
            ScreenLayers {
                FocusRestoringScreen(true, !detail) {
                    Column {
                        Text("收藏", Modifier.focusRequester(start).rememberTvFocus(true).focusable())
                        LibraryContent(
                            page = LibraryPage.FAVORITES,
                            sourceId = "test",
                            favoriteStore = store,
                            watchStore = null,
                            isTv = true,
                            active = !detail,
                            onOpenMedia = { _, _ -> detail = true },
                            onEmpty = { start.requestFocus() },
                        )
                    }
                }
                if (detail) FocusRestoringScreen(true, true) { Item("详情") }
            }
        }, width = 430, height = 220) {
            for (index in 0..6) expectText("F${index * 2}", FocusDirection.Down)
            expectText("F13", FocusDirection.Right)
            click()
            favorites.value = favorites.value.filterNot { it.mediaId == "13" }
            render()
            detail = false
            expectText("F14")
            click()
            favorites.value = favorites.value.sortedByDescending { it.mediaId == "14" }
            render()
            detail = false
            expectText("F14")
            click()
            favorites.value = emptyList()
            render()
            detail = false
            expectText("收藏")
        }
    }

    @Test
    fun delayedSearchDoesNotPullFocusBackFromAnotherControl() {
        val response = CompletableDeferred<SourceSearchResult>()
        val gateway = object : SourceSearchGateway {
            override fun search(query: String, page: Int, sourceId: String?) = flow { emit(response.await()) }
            override fun searchSource(sourceId: String, query: String, page: Int) = error("不应调用")
        }
        withScene({
            FocusRestoringScreen(true, true) {
                Column {
                    Text("页签", Modifier.focusRequester(start).rememberTvFocus(true).focusable())
                    SearchScreen(gateway, onOpenMedia = {}, onAuthenticate = null, isTv = true)
                }
            }
        }, width = 740, height = 330) {
            assertTrue(manager.moveFocus(FocusDirection.Down))
            render()
            assertTrue(currentNode().config[SemanticsActions.SetText].action!!.invoke(AnnotatedString("test")))
            render()
            expectText("搜索", FocusDirection.Right)
            click()
            expectText("页签", FocusDirection.Up)
            response.complete(SourceSearchResult("test", "Test", SourceSearchStatus.SUCCESS, mediaRow("R").items))
            expectText("页签")
            assertTrue(manager.moveFocus(FocusDirection.Down))
            render()
            expectText("R-0", FocusDirection.Down)
        }
    }

    @Test
    fun auxiliaryButtonIsReachableWithoutReplacingPrimaryHistory() {
        val more = FocusRequester()
        withScene({
            Item("横幅", Modifier.fillMaxWidth().focusRequester(start))
            val state = rememberLazyListState()
            val keys = listOf("A", "B", "C")
            val focus = rememberTvRowFocus(true, keys, listState = state)
            LazyRow(focus.group, state = state) {
                itemsIndexed(keys) { index, id -> Item(id, focus.item(index)) }
                item { Item("管理", Modifier.focusRequester(more)) }
            }
            Item("渠道", Modifier.fillMaxWidth())
        }) {
            move(FocusDirection.Down, "A")
            move(FocusDirection.Right, "B")
            move(FocusDirection.Down, "渠道")
            move(FocusDirection.Up, "B")
            move(FocusDirection.Right, "C")
            move(FocusDirection.Right, "管理")
            move(FocusDirection.Up, "横幅")
            move(FocusDirection.Down, "C")
            assertTrue(more.requestFocus())
            assertEquals("管理", focused)
        }
    }

    @Test
    fun selectedThenRememberedThenNeighborAfterRemoval() {
        var keys by mutableStateOf(listOf("A", "B", "C", "D"))
        withScene({
            Item("顶部", Modifier.focusRequester(start))
            val focus = rememberTvRowFocus(true, keys, selectedKey = "B")
            Row(focus.group) {
                keys.forEachIndexed { index, id -> key(id) { Item(id, focus.item(index)) } }
            }
        }) {
            move(FocusDirection.Down, "B")
            move(FocusDirection.Right, "C")
            move(FocusDirection.Up, "顶部")
            keys = listOf("C", "A", "B", "D")
            render()
            assertEquals("顶部", focused)
            move(FocusDirection.Down, "C")
            move(FocusDirection.Up, "顶部")
            keys = listOf("A", "B", "D")
            render()
            move(FocusDirection.Down, "A")
        }
    }

    @Test
    fun lazyRowRestoresOffscreenKeyAfterSorting() {
        var keys by mutableStateOf(List(16) { it.toString() })
        withScene({
            Item("上", Modifier.focusRequester(start))
            val state = rememberLazyListState()
            val focus = rememberTvRowFocus(true, keys, listState = state)
            LazyRow(focus.group, state = state) {
                itemsIndexed(keys, key = { _, id -> id }) { index, id -> Item(id, focus.item(index)) }
            }
        }) {
            move(FocusDirection.Down, "0")
            move(FocusDirection.Right, "1")
            move(FocusDirection.Up, "上")
            keys = (keys - "1") + "1"
            render()
            assertEquals("上", focused)
            move(FocusDirection.Down, "1")
            move(FocusDirection.Left, "15")
        }
    }

    @Test
    fun fixedEntryIgnoresAuxiliaryFocusAndGridKeepsColumn() {
        withScene({
            val primary = remember { FocusRequester() }
            Row(Modifier.tvVerticalEntry(true, primary)) {
                Item("主体", Modifier.focusRequester(primary))
                Item("更多", Modifier.focusRequester(start))
            }
            listOf(listOf("1", "2", "3"), listOf("4", "5", "6"), listOf("7", "8")).forEach { items ->
                MediaGridRow(items, isTv = true, cardWidth = 80.dp) { id, modifier -> Item(id, modifier) }
            }
        }) {
            move(FocusDirection.Down, "2")
            move(FocusDirection.Up, "主体")
            move(FocusDirection.Down, "1")
            move(FocusDirection.Right, "2")
            move(FocusDirection.Right, "3")
            move(FocusDirection.Down, "6")
            move(FocusDirection.Down, "8")
            move(FocusDirection.Up, "5")
        }
    }
}
