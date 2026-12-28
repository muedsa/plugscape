package com.muedsa.plugscape.input

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.muedsa.plugscape.platform.rememberLocalNetworkPermission
import com.muedsa.plugscape.ui.components.PhoneTextInput
import com.muedsa.plugscape.ui.components.PhoneTextInputUnavailable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.Inet4Address

@Composable
internal fun rememberPhoneTextInput(context: Context): PhoneTextInput {
    val ensureAccess = rememberLocalNetworkPermission()
    return remember(context, ensureAccess) {
        PhoneTextInput { fields, onInput, onReady ->
            if (!ensureAccess()) {
                throw PhoneTextInputUnavailable("请在电视的系统设置中允许 Plugscape 访问局域网。")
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
