package io.github.supermonster003.autojs6.plugin.mcp.server.server

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import java.net.InetAddress
import java.net.NetworkInterface

/**
 * Tracks the device's routable IPv4 addresses for the LAN allow list (roadmap P2.1): the current
 * set is read from the network interfaces, and a connectivity callback re-reads it whenever a
 * network appears, disappears, or changes its link properties. [onChanged] runs on the
 * connectivity callback thread only when the set actually changed.
 *
 * When [includeVirtualLan] is true, VPN/overlay networks (such as Tailscale or WireGuard) are also
 * observed by removing `NET_CAPABILITY_NOT_VPN` from the [NetworkRequest], and their private/CGNAT
 * IPv4 addresses are collected through [LanAddresses].
 */
class LanAddressWatcher(
    context: Context,
    private val includeVirtualLan: Boolean = false,
    private val onChanged: () -> Unit,
) {

    private val appContext = context.applicationContext
    private val connectivity = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager

    private var callback: ConnectivityManager.NetworkCallback? = null

    @Volatile
    var addresses: Set<String> = emptySet()
        private set

    @Synchronized
    fun start() {
        refresh()
        val manager = connectivity ?: return
        if (callback != null) return
        val requestBuilder = NetworkRequest.Builder()
        if (includeVirtualLan) {
            requestBuilder.removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
        }
        val networkCallback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = notifyIfChanged()
            override fun onLost(network: Network) = notifyIfChanged()
            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) = notifyIfChanged()
            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) = notifyIfChanged()
        }
        runCatching { manager.registerNetworkCallback(requestBuilder.build(), networkCallback) }
            .onSuccess { callback = networkCallback }
    }

    @Synchronized
    fun stop() {
        val registered = callback ?: return
        callback = null
        runCatching { connectivity?.unregisterNetworkCallback(registered) }
    }

    /** Re-reads the interfaces; true when the address set changed. */
    fun refresh(): Boolean {
        val next = currentAddresses(appContext, includeVirtualLan)
        val changed = next != addresses
        addresses = next
        return changed
    }

    private fun notifyIfChanged() {
        if (refresh()) onChanged()
    }

    companion object {

        /**
         * Non-loopback, non-link-local IPv4 addresses of the local network interfaces that are up.
         * Point-to-point links (VPN tunnels) and interfaces without multicast (cellular data) are
         * excluded by default unless [includeVirtualLan] is true, in which case non-cellular
         * overlay/VPN private & CGNAT IPv4 addresses are included as well.
         */
        fun currentAddresses(context: Context? = null, includeVirtualLan: Boolean = false): Set<String> {
            val snapshots = runCatching {
                NetworkInterface.getNetworkInterfaces()?.toList().orEmpty().mapNotNull { iface ->
                    runCatching {
                        NetworkInterfaceSnapshot(
                            name = iface.name.orEmpty(),
                            isUp = iface.isUp,
                            isLoopback = iface.isLoopback,
                            isPointToPoint = iface.isPointToPoint,
                            supportsMulticast = iface.supportsMulticast(),
                            addresses = iface.inetAddresses.toList(),
                        )
                    }.getOrNull()
                }
            }.getOrDefault(emptyList())

            val vpnAddresses = mutableListOf<InetAddress>()
            val cellularInterfaceNames = mutableSetOf<String>()

            if (includeVirtualLan && context != null) {
                val manager = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                if (manager != null) {
                    runCatching {
                        @Suppress("DEPRECATION")
                        manager.allNetworks.forEach { network ->
                            val caps = manager.getNetworkCapabilities(network) ?: return@forEach
                            val props = manager.getLinkProperties(network) ?: return@forEach
                            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
                                props.linkAddresses.mapNotNullTo(vpnAddresses) { it.address }
                            } else if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) {
                                props.interfaceName?.takeIf { it.isNotBlank() }?.let(cellularInterfaceNames::add)
                            }
                        }
                    }
                }
            }

            return LanAddresses.selectAddresses(
                interfaces = snapshots,
                includeVirtualLan = includeVirtualLan,
                vpnAddresses = vpnAddresses,
                cellularInterfaceNames = cellularInterfaceNames,
            )
        }
    }
}
