package com.golfcam.app.data.ssh

import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import java.net.Inet4Address
import java.net.InetAddress

class DiscoveryEngineTest {
    @Test
    fun subnetEnumerationUsesActualPrefixAndExcludesReservedAndPhoneAddresses() {
        val subnet = Ipv4Subnet(ip("192.168.50.42"), 24)

        val addresses = subnet.addresses()

        assertEquals("192.168.50.0/24", subnet.label())
        assertEquals(253, addresses.size)
        assertFalse("192.168.50.0" in addresses)
        assertFalse("192.168.50.42" in addresses)
        assertFalse("192.168.50.255" in addresses)
        assertTrue("192.168.50.1" in addresses)
        assertTrue("192.168.50.254" in addresses)
    }

    @Test
    fun cachedIpSuccessDoesNotScanSubnet() = runTest {
        var networkRequests = 0
        val engine = engine(
            network = {
                networkRequests++
                subnet(listOf("10.0.0.3"))
            },
            open = setOf("10.0.0.10", "10.0.0.11"),
            hostnames = mapOf("10.0.0.10" to "golfcam1", "10.0.0.11" to "golfcam2")
        )

        val result = engine.discover("10.0.0.10", "10.0.0.11")

        assertEquals(DiscoveredCameras("10.0.0.10", "10.0.0.11"), result)
        assertEquals(1, networkRequests)
    }

    @Test
    fun cachedIpFailureFallsBackToSubnetScan() = runTest {
        var networkRequests = 0
        val engine = engine(
            network = {
                networkRequests++
                subnet(listOf("10.0.0.20", "10.0.0.21"))
            },
            open = setOf("10.0.0.20", "10.0.0.21"),
            hostnames = mapOf("10.0.0.20" to "golfcam1", "10.0.0.21" to "golfcam2")
        )

        val result = engine.discover("10.0.0.10", "10.0.0.11")

        assertEquals(DiscoveredCameras("10.0.0.20", "10.0.0.21"), result)
        assertEquals(1, networkRequests)
    }

    @Test
    fun tcpPortMatchWithWrongHostnameIsNotAccepted() = runTest {
        val engine = engine(
            network = { subnet(listOf("10.0.0.2", "10.0.0.3", "10.0.0.4")) },
            open = setOf("10.0.0.2", "10.0.0.3", "10.0.0.4"),
            hostnames = mapOf(
                "10.0.0.2" to "printer",
                "10.0.0.3" to "golfcam1",
                "10.0.0.4" to "golfcam2"
            )
        )

        val result = engine.discover(null, null)

        assertEquals("10.0.0.3", result.faceIp)
        assertEquals("10.0.0.4", result.dtlIp)
    }

    @Test
    fun findsBothCamerasAndPublishesDiagnostics() = runTest {
        val progress = mutableListOf<DiscoveryDiagnostics>()
        val engine = engine(
            network = { subnet((2..80).map { "10.0.0.$it" }) },
            open = setOf("10.0.0.8", "10.0.0.45"),
            hostnames = mapOf("10.0.0.8" to "golfcam1", "10.0.0.45" to "golfcam2"),
            progress = progress::add
        )

        val result = engine.discover(null, null)

        assertEquals(DiscoveredCameras("10.0.0.8", "10.0.0.45"), result)
        assertTrue(progress.any { it.stage == DiscoveryStage.FOUND_FACE })
        assertTrue(progress.any { it.stage == DiscoveryStage.FOUND_DTL })
        assertEquals(DiscoveryStage.COMPLETE, progress.last().stage)
        assertEquals(2, progress.last().tcpPort22Matches)
    }

    @Test
    fun noActiveWifiProducesUsefulFailure() = runTest {
        val progress = mutableListOf<DiscoveryDiagnostics>()
        val engine = engine(
            network = { error("No active Wi-Fi network.") },
            progress = progress::add
        )

        val error = runCatching { engine.discover(null, null) }.exceptionOrNull()

        assertNotNull(error)
        assertTrue(error!!.message.orEmpty().contains("No active Wi-Fi"))
        assertEquals(DiscoveryStage.FAILED, progress.last().stage)
    }

    private fun engine(
        network: WifiNetworkProvider,
        open: Set<String> = emptySet(),
        hostnames: Map<String, String> = emptyMap(),
        progress: (DiscoveryDiagnostics) -> Unit = {}
    ) = DiscoveryEngine(
        networkProvider = network,
        tcpProbe = TcpPortProbe { address, _, _ -> address in open },
        sshProbe = SshHostnameProbe { address ->
            HostnameProbeResult(hostname = hostnames[address])
        },
        onProgress = progress
    )

    private fun subnet(candidates: List<String>) =
        WifiSubnetInfo("10.0.0.100", 24, "10.0.0.0/24", candidates)

    private fun ip(value: String) = InetAddress.getByName(value) as Inet4Address
}
