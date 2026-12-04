package io.github.supermonster003.autojs6.plugin.mcp.server.server

import java.net.Inet4Address
import java.net.InetAddress

/**
 * Pure snapshot of a network interface so address selection can be unit-tested on the JVM without
 * Android's `NetworkInterface` or `ConnectivityManager`.
 */
data class NetworkInterfaceSnapshot(
    val name: String,
    val isUp: Boolean,
    val isLoopback: Boolean,
    val isPointToPoint: Boolean,
    val supportsMulticast: Boolean,
    val addresses: List<InetAddress>,
)

/**
 * Pure IPv4 address filtering for physical LANs and opt-in virtual/overlay LANs (Tailscale,
 * Headscale, WireGuard, ZeroTier, EasyTier, Nebula, corporate VPNs).
 */
object LanAddresses {

    private val CELLULAR_INTERFACE_PREFIXES = listOf(
        "rmnet",
        "r_rmnet",
        "v4-rmnet",
        "v4-ccmni",
        "v4-pdp",
        "v4-wwan",
        "clat",
        "ccmni",
        "pdp",
        "wwan",
        "seth_lte",
        "seth_w",
        "epdg",
        "ims",
        "radio",
        "oem_data",
        "umts",
        "gprs",
        "cdma",
    )

    private val PSEUDO_INTERFACE_PREFIXES = listOf(
        "dummy",
        "sit",
        "ip6tnl",
        "gre",
        "ifb",
        "ip_vti",
        "ip6_vti",
        "erspan",
    )

    fun isPhysicalLanInterface(iface: NetworkInterfaceSnapshot): Boolean =
        iface.isUp && !iface.isLoopback && !iface.isPointToPoint && iface.supportsMulticast

    fun isPhysicalLanIpv4(address: InetAddress): Boolean =
        address is Inet4Address &&
            !address.isLoopbackAddress &&
            !address.isLinkLocalAddress &&
            !address.isAnyLocalAddress

    /**
     * Private and CGNAT IPv4 ranges commonly used by overlay and VPN networks:
     * - `10.0.0.0/8` (RFC 1918)
     * - `172.16.0.0/12` (RFC 1918)
     * - `192.168.0.0/16` (RFC 1918)
     * - `100.64.0.0/10` (RFC 6598 CGNAT: Tailscale, Headscale, NetBird, EasyTier)
     *
     * Public addresses and RFC 2544 benchmarking/fake-IP (`198.18.0.0/15`) are excluded.
     */
    fun isVirtualLanIpv4(address: InetAddress): Boolean {
        if (address !is Inet4Address ||
            address.isLoopbackAddress ||
            address.isLinkLocalAddress ||
            address.isAnyLocalAddress ||
            address.isMulticastAddress
        ) {
            return false
        }
        val bytes = address.address
        if (bytes.size != 4) return false
        val b0 = bytes[0].toInt() and 0xFF
        val b1 = bytes[1].toInt() and 0xFF
        return when {
            b0 == 10 -> true
            b0 == 172 && b1 in 16..31 -> true
            b0 == 192 && b1 == 168 -> true
            b0 == 100 && b1 in 64..127 -> true
            else -> false
        }
    }

    fun isCellularInterfaceName(name: String): Boolean {
        val lower = name.trim().lowercase()
        return CELLULAR_INTERFACE_PREFIXES.any { lower.startsWith(it) }
    }

    fun isIgnoredPseudoInterfaceName(name: String): Boolean {
        val lower = name.trim().lowercase()
        return PSEUDO_INTERFACE_PREFIXES.any { lower.startsWith(it) }
    }

    /**
     * Collects allowed local-network IPv4 addresses from [interfaces]. When [includeVirtualLan] is
     * true, private/CGNAT IPv4 addresses on non-cellular virtual/VPN interfaces and
     * [vpnAddresses] from `ConnectivityManager` (`TRANSPORT_VPN`) are included as well.
     */
    fun selectAddresses(
        interfaces: Collection<NetworkInterfaceSnapshot>,
        includeVirtualLan: Boolean = false,
        vpnAddresses: Collection<InetAddress> = emptyList(),
        cellularInterfaceNames: Set<String> = emptySet(),
    ): Set<String> {
        val result = linkedSetOf<String>()
        val cellularNames = cellularInterfaceNames.mapTo(HashSet()) { it.trim().lowercase() }

        for (iface in interfaces) {
            if (isPhysicalLanInterface(iface)) {
                iface.addresses.filter(::isPhysicalLanIpv4).mapNotNullTo(result) { it.hostAddress }
            } else if (includeVirtualLan && iface.isUp && !iface.isLoopback) {
                val lowerName = iface.name.trim().lowercase()
                if (lowerName !in cellularNames &&
                    !isCellularInterfaceName(lowerName) &&
                    !isIgnoredPseudoInterfaceName(lowerName)
                ) {
                    iface.addresses.filter(::isVirtualLanIpv4).mapNotNullTo(result) { it.hostAddress }
                }
            }
        }

        if (includeVirtualLan) {
            vpnAddresses.filter(::isVirtualLanIpv4).mapNotNullTo(result) { it.hostAddress }
        }

        return result
    }
}
