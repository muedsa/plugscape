package com.muedsa.plugscape.input

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import com.muedsa.plugscape.ui.components.PhoneTextInput
import com.muedsa.plugscape.ui.components.PhoneTextInputUnavailable
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.Inet4Address

@Composable
internal fun rememberPhoneTextInput(context: Context): PhoneTextInput {
    val permissionRequest = remember { mutableStateOf<CompletableDeferred<Boolean>?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        permissionRequest.value?.complete(granted)
        permissionRequest.value = null
    }

    return remember(context, launcher) {
        PhoneTextInput { fields, onInput, onReady ->
            // Android 17 起，即使只接收手机发来的 TCP 连接，也需要局域网权限。
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.CINNAMON_BUN &&
                context.checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) != PackageManager.PERMISSION_GRANTED
            ) {
                val request = permissionRequest.value ?: CompletableDeferred<Boolean>().also { pending ->
                    // 系统权限窗口仍在打开时复用请求，避免重复调用同一个启动器。
                    permissionRequest.value = pending
                    try {
                        launcher.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
                    } catch (error: Exception) {
                        permissionRequest.value = null
                        throw error
                    }
                }
                if (!request.await()) {
                    throw PhoneTextInputUnavailable("请在电视的系统设置中允许 Plugscape 访问局域网。")
                }
            }
            val address = withContext(Dispatchers.IO) { findLanIpv4Address(context) }
                ?: throw PhoneTextInputUnavailable("电视没有可用的局域网 IPv4 地址，请检查 Wi-Fi 或有线网络。")
            serveLanPhoneInput(address, fields, onInput, onReady)
        }
    }
}

private fun findLanIpv4Address(context: Context): Inet4Address? {
    val manager = context.getSystemService(ConnectivityManager::class.java) ?: return null
    // 只在启动本次接收时读取网络快照。无默认路由时也能使用已连接的本地网络。
    @Suppress("DEPRECATION")
    val networks = listOfNotNull(manager.activeNetwork) + manager.allNetworks
    for (network in networks.distinct()) {
        val capabilities = manager.getNetworkCapabilities(network) ?: continue
        if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN) ||
            (!capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
                !capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))
        ) continue
        val address = manager.getLinkProperties(network)?.linkAddresses.orEmpty()
            .mapNotNull { it.address as? Inet4Address }
            .firstOrNull { !it.isAnyLocalAddress && !it.isLoopbackAddress && !it.isLinkLocalAddress }
        if (address != null) return address
    }
    return null
}
