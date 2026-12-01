package com.muedsa.plugscape.ui.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import com.muedsa.plugscape.plugin.api.PluginPageRef

/** 一次认证失败绑定一个页面和原操作。用户返回时，同一次失败只保留手动入口。 */
internal class PluginAuthenticationRequest(
    private val page: PluginPageRef,
    private val retry: () -> Unit,
) {
    private var opened = false

    fun open(onAuthenticate: (PluginPageRef, () -> Unit) -> Boolean) {
        // 同时返回的认证请求可能暂时被栈顶挡住，实际打开后才消费这次自动跳转。
        if (onAuthenticate(page, retry)) opened = true
    }

    fun openOnce(onAuthenticate: (PluginPageRef, () -> Unit) -> Boolean) {
        if (!opened) open(onAuthenticate)
    }
}

/** 返回栈会保留被覆盖的界面。等原页面重新可见后，才处理该页面的新认证请求。 */
@Composable
internal fun AutoOpenPluginAuthentication(
    request: PluginAuthenticationRequest?,
    active: Boolean,
    onAuthenticate: ((PluginPageRef, () -> Unit) -> Boolean)?,
) {
    LaunchedEffect(request, active, onAuthenticate != null) {
        if (active && onAuthenticate != null) request?.openOnce(onAuthenticate)
    }
}
