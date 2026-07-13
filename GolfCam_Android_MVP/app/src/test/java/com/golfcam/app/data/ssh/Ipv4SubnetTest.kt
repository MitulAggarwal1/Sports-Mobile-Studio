package com.golfcam.app.data.ssh

import org.junit.Assert.*
import org.junit.Test
import java.net.Inet4Address
import java.net.InetAddress

class Ipv4SubnetTest {
    @Test
    fun slash24ContainsUsablePeersAndExcludesOwnNetworkAndBroadcast() {
        val subnet = CameraDiscoveryService.Ipv4Subnet(ip("192.168.50.42"), 24)

        val addresses = subnet.addresses()

        assertEquals(253, addresses.size)
        assertFalse("192.168.50.42" in addresses)
        assertFalse("192.168.50.0" in addresses)
        assertFalse("192.168.50.255" in addresses)
        assertTrue("192.168.50.1" in addresses)
        assertTrue("192.168.50.254" in addresses)
    }

    @Test
    fun slash30OnlyReturnsOtherUsableHost() {
        val subnet = CameraDiscoveryService.Ipv4Subnet(ip("10.0.0.1"), 30)

        assertEquals(listOf("10.0.0.2"), subnet.addresses())
    }

    @Test(expected = IllegalArgumentException::class)
    fun unsafeHugeSubnetIsRejected() {
        CameraDiscoveryService.Ipv4Subnet(ip("10.0.0.1"), 8).addresses()
    }

    private fun ip(value: String) = InetAddress.getByName(value) as Inet4Address
}
