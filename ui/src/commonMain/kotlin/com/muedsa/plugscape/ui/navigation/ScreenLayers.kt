package com.muedsa.plugscape.ui.navigation

import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onGloballyPositioned
import com.muedsa.plugscape.ui.components.LocalPhoneInputPageActive
import com.muedsa.plugscape.ui.components.LocalTvFocus
import com.muedsa.plugscape.ui.components.TvFocusHistory

/** 叠放主页面和导航栈，返回后可继续使用下层页面的滚动位置和局部状态。 */
@Composable
internal fun ScreenLayers(content: @Composable () -> Unit) {
    Layout(
        modifier = Modifier.fillMaxSize(),
        content = content,
    ) { screens, constraints ->
        // 保留返回页的组合状态，只有最上层参与布局、命中测试和焦点搜索。
        val current = screens.last().measure(constraints)
        layout(current.width, current.height) { current.placeRelative(0, 0) }
    }
}

/** TV 页面重新激活并完成布局后，尝试恢复最后聚焦的控件。目标失效时交由焦点组选择可聚焦项。 */
@Composable
internal fun FocusRestoringScreen(
    isTv: Boolean,
    active: Boolean,
    contentKey: Any? = null,
    content: @Composable () -> Unit,
) {
    val history = remember { TvFocusHistory() }
    val requester = remember { FocusRequester() }
    var hasFocus by remember { mutableStateOf(false) }
    var restore by remember(active, isTv, contentKey) { mutableStateOf(active && isTv) }
    val focus = if (isTv) {
        Modifier
            .focusRequester(requester)
            .onFocusChanged { hasFocus = it.hasFocus }
            .focusGroup()
            .then(
                if (restore) {
                    // 就绪时重新注册布局回调，页面大小不变也能为新挂载的控件请求焦点。
                    Modifier.onGloballyPositioned {
                        if (restore && (hasFocus || history.restore() || requester.requestFocus())) restore = false
                    }
                } else Modifier,
            )
    } else {
        Modifier
    }
    Box(Modifier.fillMaxSize().then(focus)) {
        CompositionLocalProvider(
            LocalTvFocus provides history.takeIf { isTv },
            LocalPhoneInputPageActive provides (active && LocalPhoneInputPageActive.current),
        ) { content() }
    }
}
