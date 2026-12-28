package com.muedsa.plugscape.platform

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.CompletableDeferred

/**
 * 手机输入和局域网播放均按需申请 Android 17 的局域网权限。仅注册启动器，不在页面进入时弹窗。
 * 切换地址可能取消等待中的协程，已经打开的系统弹窗仍可交付结果给下一次请求。
 */
@Composable
fun rememberLocalNetworkPermission(): suspend () -> Boolean {
    val context = LocalContext.current
    val pending = remember { mutableStateOf<CompletableDeferred<Boolean>?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        pending.value?.complete(granted)
        pending.value = null
    }
    return remember(context, launcher) {
        suspend {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.CINNAMON_BUN ||
                context.checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED
            ) {
                true
            } else {
                val request = pending.value ?: CompletableDeferred<Boolean>().also {
                    pending.value = it
                    try {
                        launcher.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
                    } catch (error: Exception) {
                        pending.value = null
                        throw error
                    }
                }
                request.await()
            }
        }
    }
}
