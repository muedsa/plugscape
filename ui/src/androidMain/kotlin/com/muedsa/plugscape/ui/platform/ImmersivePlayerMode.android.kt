package com.muedsa.plugscape.ui.platform

import android.content.pm.ActivityInfo
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

/** 播放期间隐藏系统栏并按需保持屏幕常亮，手机同时进入横屏。 */
@Composable
actual fun ImmersivePlayerMode(enabled: Boolean, isTv: Boolean, keepScreenOn: Boolean) {
    val activity = LocalActivity.current ?: return
    val view = LocalView.current
    DisposableEffect(enabled, activity, view) {
        val controller = WindowCompat.getInsetsController(activity.window, view)
        if (enabled) {
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            controller.show(WindowInsetsCompat.Type.systemBars())
        }
        onDispose {
            controller.show(WindowInsetsCompat.Type.systemBars())
        }
    }
    if (enabled && keepScreenOn) {
        DisposableEffect(view) {
            // 仅在需要常亮时向当前窗口请求，暂停或离开后恢复 View 原有的设置。
            val previousKeepScreenOn = view.keepScreenOn
            view.keepScreenOn = true
            onDispose { view.keepScreenOn = previousKeepScreenOn }
        }
    }
    if (enabled && !isTv) {
        DisposableEffect(activity) {
            // 仅在播放页进入和离开时请求方向。更换剧集、回源地址或窗口重排不会重新发起请求。
            val previousOrientation = activity.requestedOrientation
            activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            onDispose {
                activity.requestedOrientation = previousOrientation
            }
        }
    }
}
