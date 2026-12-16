package io.github.ipmonitor

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import java.net.Inet4Address
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

class NetworkMonitor(context: Context) {
    private val manager = context.getSystemService(ConnectivityManager::class.java)
    private val mutable = MutableStateFlow(ConnectionSnapshot())
    val connection = mutable.asStateFlow()
    // 即使類型與內網 IP 相同，預設 Network 更換也需觸發重查。
    private val changes = MutableStateFlow(0L)
    val revision = changes.asStateFlow()
    @Volatile private var registered = false
    var onPathChange: (() -> Unit)? = null
    private var lastNetwork: Network? = null
    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = refresh()
        override fun onLost(network: Network) = refresh(lost = network)
        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) = refresh()
        override fun onLinkPropertiesChanged(network: Network, props: LinkProperties) = refresh()
    }
    @Synchronized
    private fun refresh(lost: Network? = null) {
        if (!registered) return
        // onLost 回呼當下 activeNetwork 可能仍回傳剛失去的網路，需排除，否則斷線要等很久才反映。
        val network = manager.activeNetwork?.takeIf { it != lost }
        val caps = network?.let(manager::getNetworkCapabilities)
        val vpn = caps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
        var type = classify(caps)
        if (vpn && type == ConnType.OTHER) {
            @Suppress("DEPRECATION")
            val underlying = manager.allNetworks.asSequence().filter { it != network }
                .mapNotNull { manager.getNetworkCapabilities(it) }
                .filter { !it.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
                    it.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) }
                .toList()
            // VPN 未揭露底層傳輸時，優先採用仍具網際網路能力的實體網路。
            type = underlying.firstOrNull { it.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) }
                ?.let(::classify) ?: underlying.firstOrNull()?.let(::classify) ?: ConnType.OTHER
        }
        val ip = network?.let(manager::getLinkProperties)?.linkAddresses
            ?.firstOrNull { it.address is Inet4Address && !it.address.isLoopbackAddress }
            ?.address?.hostAddress
        val snapshot = ConnectionSnapshot(if (network == null) ConnType.NONE else type, vpn, ip)
        if (network != lastNetwork || snapshot != mutable.value) {
            lastNetwork = network
            onPathChange?.invoke()
            mutable.value = snapshot
            changes.value += 1
        }
    }
    fun start() {
        if (registered) return
        manager.registerDefaultNetworkCallback(callback, android.os.Handler(android.os.Looper.getMainLooper()))
        registered = true
        refresh()
    }
    fun stop() {
        if (!registered) return
        manager.unregisterNetworkCallback(callback)
        registered = false
    }
    private fun classify(caps: NetworkCapabilities?): ConnType = when {
        caps == null -> ConnType.OTHER
        caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> ConnType.WIFI
        caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> ConnType.CELLULAR
        caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> ConnType.ETHERNET
        else -> ConnType.OTHER
    }
}
