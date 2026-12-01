package com.example.carwithin

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiNetworkSpecifier

/**
 * 用系统的「指定网络请求」加入仪表热点。
 *
 * 张雪车机的热点不允许在系统 WLAN 列表里直接连，只能像官方 App 那样按应用申请；
 * 这里用同样的 WifiNetworkSpecifier，连上后把 Network 交给投屏 socket 绑定。
 * 网络只在本次申请期间有效，退出应用/释放后系统会断开——与官方 App 的行为一致。
 */
internal class WifiJoiner(context: Context) {
    private val manager = context.applicationContext.getSystemService(ConnectivityManager::class.java)
    private var callback: ConnectivityManager.NetworkCallback? = null

    @Volatile
    var network: Network? = null
        private set

    val joined: Boolean get() = network != null

    fun join(ssid: String, password: String, onState: (String) -> Unit) {
        val manager = manager ?: run { onState("系统不支持 Wi-Fi 网络请求"); return }
        release()
        val specifier = WifiNetworkSpecifier.Builder()
            .setSsid(ssid)
            .apply { if (password.isNotEmpty()) setWpa2Passphrase(password) }
            .build()
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .setNetworkSpecifier(specifier)
            .build()
        val next = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                this@WifiJoiner.network = network
                onState("已加入仪表热点 $ssid")
            }

            override fun onUnavailable() {
                onState("无法加入 $ssid：请确认名称和密码；系统弹出确认框时请点允许")
            }

            override fun onLost(network: Network) {
                if (this@WifiJoiner.network == network) {
                    this@WifiJoiner.network = null
                    onState("仪表热点已断开")
                }
            }
        }
        try {
            manager.requestNetwork(request, next)
            callback = next
            onState("正在加入仪表热点 $ssid…")
        } catch (error: Exception) {
            onState("加入热点失败：" + (error.message ?: error.javaClass.simpleName))
        }
    }

    fun release() {
        callback?.let { pending -> runCatching { manager?.unregisterNetworkCallback(pending) } }
        callback = null
        network = null
    }
}
