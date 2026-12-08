package com.wallper.live.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import okhttp3.OkHttpClient

/**
 * Follows the default network so the app survives a VPN being switched on or off
 * (and Wi-Fi ↔ mobile hand-overs).
 *
 * Such a switch replaces the default network: connections opened on the old one
 * either fail or hang until a timeout. On every switch pooled connections are
 * dropped and requests still running are cancelled, so their retry logic reconnects
 * at once over the new route. [changes] then ticks, letting the UI retry what failed.
 */
class NetworkMonitor(context: Context, private val http: OkHttpClient) {

    private val _changes = MutableStateFlow(0)

    /** Increments whenever a new default network (or a VPN on/off) takes over. */
    val changes: StateFlow<Int> = _changes.asStateFlow()

    private val _online = MutableStateFlow(true)

    /** False while the device has no network at all (the gallery then says so). */
    val online: StateFlow<Boolean> = _online.asStateFlow()

    private var current: Network? = null
    private var vpn: Boolean? = null

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            // Coming back from no network at all counts as a switch too: what failed offline
            // (the catalog, a stream) is retried right away.
            val cameBack = !_online.value
            _online.value = true
            switchTo(network, vpn, cameBack)
        }

        override fun onLost(network: Network) = lost(network)

        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
            _online.value = true
            switchTo(network, capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN))
        }
    }

    init {
        context.getSystemService(ConnectivityManager::class.java)?.runCatching {
            // No callback arrives when there is no network to begin with.
            _online.value = activeNetwork != null
            registerDefaultNetworkCallback(callback)
        }
    }

    @Synchronized
    private fun lost(network: Network) {
        // The default network went away and nothing replaced it.
        if (current == null || current == network) _online.value = false
    }

    @Synchronized
    private fun switchTo(network: Network, isVpn: Boolean?, cameBack: Boolean = false) {
        val previous = current
        val wasVpn = vpn
        current = network
        vpn = isVpn
        val switched = previous != null && previous != network
        val vpnFlipped = wasVpn != null && isVpn != null && wasVpn != isVpn
        if (!switched && !vpnFlipped && !cameBack) return
        http.connectionPool.evictAll()
        http.dispatcher.cancelAll()
        _changes.update { it + 1 }
    }
}
