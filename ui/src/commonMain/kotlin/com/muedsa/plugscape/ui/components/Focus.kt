package com.muedsa.plugscape.ui.components

import androidx.compose.foundation.focusGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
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

    fun record(requester: FocusRequester, container: PinnableContainer?) {
        if (lastFocused !== requester) {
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

/** 返回列表行与首张卡片的焦点修饰符。纵向换行时，优先恢复该行上次聚焦的卡片。 */
@Composable
internal fun rememberTvRowFocus(
    enabled: Boolean,
    lazy: Boolean = false,
): Pair<Modifier, Modifier> {
    if (!enabled) return Modifier to Modifier
    val rowRequester = remember { FocusRequester() }
    val firstCardRequester = remember { FocusRequester() }
    val rowModifier = Modifier.focusRequester(rowRequester).focusProperties {
        onExit = { rowRequester.saveFocusedChild() }
        onEnter = {
            val movingBetweenRows =
                requestedFocusDirection == FocusDirection.Up || requestedFocusDirection == FocusDirection.Down
            // 方向键切行走行内历史，页面返回和目录分页仍可直接请求指定卡片。
            if (movingBetweenRows && !rowRequester.restoreFocusedChild()) {
                firstCardRequester.requestFocus()
            }
        }
    }
    // LazyRow 自带焦点组；普通 Row 需要显式声明，才能保存和恢复其直接子项。
    return (if (lazy) rowModifier else rowModifier.focusGroup()) to Modifier.focusRequester(firstCardRequester)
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
