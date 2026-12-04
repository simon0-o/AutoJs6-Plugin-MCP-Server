package io.github.supermonster003.autojs6.plugin.mcp.server.server

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress

class LanAddressesTest {

    private fun addr(ip: String): InetAddress = InetAddress.getByName(ip)

    private fun iface(
        name: String,
        vararg ips: String,
        isUp: Boolean = true,
        isLoopback: Boolean = false,
        isPointToPoint: Boolean = false,
        supportsMulticast: Boolean = true,
    ) = NetworkInterfaceSnapshot(
        name = name,
        isUp = isUp,
        isLoopback = isLoopback,
        isPointToPoint = isPointToPoint,
        supportsMulticast = supportsMulticast,
        addresses = ips.map(::addr),
    )

    @Test
    fun physicalLanInterfacesAreSelectedRegardlessOfVirtualLanFlag() {
        val interfaces = listOf(
            iface("lo", "127.0.0.1", isLoopback = true),
            iface("wlan0", "192.168.3.213", "fe80::1"),
            iface("eth0", "10.0.0.12"),
            iface("down0", "192.168.10.5", isUp = false),
        )

        val expected = setOf("192.168.3.213", "10.0.0.12")
        assertEquals(expected, LanAddresses.selectAddresses(interfaces, includeVirtualLan = false))
        assertEquals(expected, LanAddresses.selectAddresses(interfaces, includeVirtualLan = true))
    }

    @Test
    fun tailscaleWireGuardAndZeroTierRequireVirtualLanOptIn() {
        val interfaces = listOf(
            iface("wlan0", "192.168.3.213"),
            iface("tun0", "100.64.1.2", "100.127.255.254", isPointToPoint = true, supportsMulticast = false),
            iface("wg0", "10.8.0.2", isPointToPoint = true, supportsMulticast = false),
            iface("zt0", "172.22.0.5", "192.168.192.10", isPointToPoint = false, supportsMulticast = false),
        )

        assertEquals(
            setOf("192.168.3.213"),
            LanAddresses.selectAddresses(interfaces, includeVirtualLan = false),
        )
        assertEquals(
            setOf("192.168.3.213", "100.64.1.2", "100.127.255.254", "10.8.0.2", "172.22.0.5", "192.168.192.10"),
            LanAddresses.selectAddresses(interfaces, includeVirtualLan = true),
        )
    }

    @Test
    fun connectivityManagerVpnAddressesAreIncludedOnlyWhenOptedIn() {
        val interfaces = listOf(iface("wlan0", "192.168.3.213"))
        val vpnAddrs = listOf(addr("100.100.5.9"), addr("172.16.4.8"))

        assertEquals(
            setOf("192.168.3.213"),
            LanAddresses.selectAddresses(interfaces, includeVirtualLan = false, vpnAddresses = vpnAddrs),
        )
        assertEquals(
            setOf("192.168.3.213", "100.100.5.9", "172.16.4.8"),
            LanAddresses.selectAddresses(interfaces, includeVirtualLan = true, vpnAddresses = vpnAddrs),
        )
    }

    @Test
    fun cellularPublicFakeIpAndPseudoInterfacesStayExcluded() {
        val interfaces = listOf(
            iface("rmnet_data0", "100.64.5.6", isPointToPoint = false, supportsMulticast = false),
            iface("ccmni0", "10.1.2.3", isPointToPoint = false, supportsMulticast = false),
            iface("custom_cell0", "172.16.0.10", isPointToPoint = false, supportsMulticast = false),
            iface("tun0", "8.8.8.8", "203.0.113.5", "198.18.0.1", "100.64.88.9", isPointToPoint = true, supportsMulticast = false),
            iface("dummy0", "192.168.55.1", isPointToPoint = false, supportsMulticast = false),
            iface("sit0", "10.20.30.40", isPointToPoint = true, supportsMulticast = false),
            iface("gre0", "172.17.0.1", isPointToPoint = true, supportsMulticast = false),
        )

        assertEquals(
            setOf("100.64.88.9"),
            LanAddresses.selectAddresses(
                interfaces = interfaces,
                includeVirtualLan = true,
                vpnAddresses = listOf(addr("1.1.1.1"), addr("198.19.0.2")),
                cellularInterfaceNames = setOf("custom_cell0"),
            ),
        )
    }

    @Test
    fun virtualLanIpv4ChecksExactCidrBoundaries() {
        assertFalse(LanAddresses.isVirtualLanIpv4(addr("100.63.255.255")))
        assertTrue(LanAddresses.isVirtualLanIpv4(addr("100.64.0.0")))
        assertTrue(LanAddresses.isVirtualLanIpv4(addr("100.127.255.255")))
        assertFalse(LanAddresses.isVirtualLanIpv4(addr("100.128.0.0")))

        assertFalse(LanAddresses.isVirtualLanIpv4(addr("172.15.255.255")))
        assertTrue(LanAddresses.isVirtualLanIpv4(addr("172.16.0.0")))
        assertTrue(LanAddresses.isVirtualLanIpv4(addr("172.31.255.255")))
        assertFalse(LanAddresses.isVirtualLanIpv4(addr("172.32.0.0")))

        assertTrue(LanAddresses.isVirtualLanIpv4(addr("10.0.0.1")))
        assertTrue(LanAddresses.isVirtualLanIpv4(addr("192.168.0.1")))
        assertFalse(LanAddresses.isVirtualLanIpv4(addr("198.18.0.1")))
        assertFalse(LanAddresses.isVirtualLanIpv4(addr("127.0.0.1")))
        assertFalse(LanAddresses.isVirtualLanIpv4(addr("169.254.1.1")))
        assertFalse(LanAddresses.isVirtualLanIpv4(addr("fd7a:115c:a1e0::1")))
    }
}
