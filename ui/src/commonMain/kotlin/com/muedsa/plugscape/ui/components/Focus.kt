package com.muedsa.plugscape.ui.components

import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.LocalPinnableContainer
import androidx.compose.ui.layout.PinnableContainer
import androidx.compose.ui.layout.onPlaced

internal val LocalTvFocus = staticCompositionLocalOf<TvFocusHistory?> { null }
internal val LocalTvRailFocus = staticCompositionLocalOf<FocusRequester?> { null }

/**
 * 记录一个焦点组中最后聚焦的控件，并可同步到外层页面。
 * 惰性列表中的目标会被暂时固定，防止滚出可见区后无法恢复焦点。目标变化或离开组合时释放固定句柄。
 */
internal class TvFocusHistory(private val parent: TvFocusHistory? = null) {
    private var lastFocused: FocusRequester? = null
    private var pinned: PinnableContainer.PinnedHandle? = null
    private val changes = mutableLongStateOf(0)

    // 请求发出后如果用户已移动焦点，迟到的结果不再自动定位。读最外层计数也能识别移到侧栏。
    // 控件因刷新被卸载不算一次移动，仍允许删除后定位相邻项。
    val generation: Long get() = parent?.generation ?: changes.longValue

    fun record(requester: FocusRequester, container: PinnableContainer?) {
        if (lastFocused !== requester) {
            if (parent == null) changes.longValue++
            pinned?.release()
            lastFocused = requester
            pinned = container?.pin()
        }
        parent?.record(requester, container)
    }

    fun forget(requester: FocusRequester) {
        if (lastFocused === requester) {
            pinned?.release()
            pinned = null
            lastFocused = null
        }
        parent?.forget(requester)
    }

    fun restore(): Boolean = lastFocused?.requestFocus() == true
}

/** 一旦焦点移走，旧请求就永久失效，后续每次按方向键无需再重组整页。 */
@Composable
internal fun TvFocusHistory?.unchangedSince(generation: Long?): Boolean {
    if (this == null || generation == null) return false
    return remember(this, generation) { derivedStateOf { this.generation == generation } }.value
}

/** 记录页面中最后获得焦点的控件，供 TV 返回页面时恢复。 */
@Composable
internal fun Modifier.rememberTvFocus(enabled: Boolean): Modifier {
    val history = LocalTvFocus.current ?: return this
    if (!enabled) return this
    val requester = remember { FocusRequester() }
    val container = LocalPinnableContainer.current
    DisposableEffect(history, requester) {
        onDispose { history.forget(requester) }
    }
    return focusRequester(requester).onFocusChanged {
        if (it.isFocused) history.record(requester, container)
    }
}

/** 只重定向上下键跨组进入。左右导航、弹窗关闭和页面返回仍能直接请求组内任意控件。 */
internal fun Modifier.tvVerticalEntry(enabled: Boolean, target: FocusRequester): Modifier =
    if (enabled) verticalEntry { target.requestFocus() }.focusGroup() else this

private fun Modifier.verticalEntry(enter: () -> Unit): Modifier = focusProperties {
    onEnter = {
        if (requestedFocusDirection == FocusDirection.Up || requestedFocusDirection == FocusDirection.Down) {
            enter()
        }
    }
}

/** 只给主内容调用 item。行末的管理操作仍可横向访问，但不会取代用户上次浏览的内容。 */
internal class TvRowFocus(val group: Modifier, val item: (Int) -> Modifier)
private val NoRowFocus = TvRowFocus(Modifier) { Modifier }

/**
 * 在独立横栏之间移动时按内容 ID 恢复焦点。只保存 ID 和下标，外层 LazyColumn 回收整行时
 * 不需要为每一行固定一个卡片。首次进入优先已选项，内容被删除时选原位置的下一项或末项。
 * 连续网格不要逐行使用此规则，交给 Compose 按列寻找最近的卡片。
 */
@Composable
internal fun rememberTvRowFocus(
    enabled: Boolean,
    keys: List<String>,
    selectedKey: String? = null,
    listState: LazyListState? = null,
    entryRequester: FocusRequester? = null,
): TvRowFocus {
    if (!enabled || keys.isEmpty()) return NoRowFocus
    var lastKey by rememberSaveable { mutableStateOf<String?>(null) }
    var lastIndex by rememberSaveable { mutableIntStateOf(0) }
    val targetKey = lastKey ?: selectedKey
    val targetIndex = targetKey?.let(keys::indexOf)?.takeIf { it >= 0 } ?: lastIndex.coerceIn(keys.indices)
    val requester = entryRequester ?: remember { FocusRequester() }
    var pending by remember(keys) { mutableStateOf(false) }
    val group = Modifier.verticalEntry {
        // 重排可能把目标移出横向视口。先让本次方向键进入本组，下一次布局再定位目标。
        // 只在用户主动切行时滚动，列表异步刷新本身不触发请求。
        if (listState != null && listState.layoutInfo.visibleItemsInfo.none { it.index == targetIndex }) {
            pending = true
            listState.requestScrollToItem(targetIndex)
        } else {
            requester.requestFocus()
        }
    }.onFocusChanged {
        if (!it.hasFocus) pending = false
    }
    // LazyRow 内部已经有焦点组，普通 Row 需要显式分组。
    return TvRowFocus(if (listState == null) group.focusGroup() else group) { index ->
        val entry = when {
            index != targetIndex -> Modifier
            pending -> Modifier.requestFocusOnPlacement(requester) { pending = false }
            else -> Modifier.focusRequester(requester)
        }
        entry.onFocusChanged {
            if (it.isFocused && (!pending || index == targetIndex)) {
                lastKey = keys[index]
                lastIndex = index
            }
        }
    }
}

/** 等到控件放置后再请求焦点，避免在布局节点尚未就绪时恢复失败。 */
internal fun Modifier.requestFocusOnPlacement(
    requester: FocusRequester,
    onFocused: () -> Unit,
): Modifier = focusRequester(requester).onPlaced {
    if (requester.requestFocus()) {
        onFocused()
    }
}
