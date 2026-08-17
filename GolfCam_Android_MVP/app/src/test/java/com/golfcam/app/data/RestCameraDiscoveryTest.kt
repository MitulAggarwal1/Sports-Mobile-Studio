package com.golfcam.app.data

import com.golfcam.app.data.settings.CameraEndpoint
import com.golfcam.app.data.settings.GolfCamSettings
import com.golfcam.app.domain.CameraRole
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class RestCameraDiscoveryTest {
    @Test
    fun enumeratesActualSlash24SubnetWithoutPhoneNetworkOrBroadcast() {
        val candidates = enumerateSubnetCandidates("192.168.8.42", 24)

        assertEquals(253, candidates.size)
        assertTrue("192.168.8.1" in candidates)
        assertTrue("192.168.8.254" in candidates)
        assertFalse("192.168.8.0" in candidates)
        assertFalse("192.168.8.42" in candidates)
        assertFalse("192.168.8.255" in candidates)
    }

    @Test
    fun largeSubnetIsCappedAroundThePhoneAddress() {
        val candidates = enumerateSubnetCandidates("10.20.30.40", 16, maximumHosts = 20)

        assertEquals(20, candidates.size)
        assertTrue("10.20.30.41" in candidates)
        assertTrue("10.20.30.39" in candidates)
        assertTrue(candidates.all { it.startsWith("10.20.") })
    }

    @Test
    fun cachedUrlsAreTriedBeforeConfiguredFallback() = runTest {
        val calls = Collections.synchronizedList(mutableListOf<String>())
        val probe = fakeProbe(
            known = { url ->
                calls += url
                when (url) {
                    "http://10.0.0.10:8080" -> outcome(CameraRole.FACE, url)
                    "http://10.0.0.22:8080" -> outcome(CameraRole.DTL, url)
                    else -> ProbeOutcome(false, diagnostic = "offline")
                }
            }
        )
        val discovery = RestCameraDiscovery({ error("Subnet should not be scanned") }, probe)

        val result = discovery.discover(
            cached = CameraUrls("http://10.0.0.10:8080", "http://10.0.0.11:8080"),
            configured = CameraUrls("http://10.0.0.21:8080", "http://10.0.0.22:8080")
        )

        assertEquals(setOf(CameraRole.FACE, CameraRole.DTL), result.cameras.keys)
        val lastCachedCall = maxOf(
            calls.indexOf("http://10.0.0.10:8080"),
            calls.indexOf("http://10.0.0.11:8080")
        )
        val firstConfiguredCall = minOf(
            calls.indexOf("http://10.0.0.21:8080"),
            calls.indexOf("http://10.0.0.22:8080")
        )
        assertTrue(lastCachedCall < firstConfiguredCall)
    }

    @Test
    fun readyConfiguredCameraReplacesNotReadyCachedCameraOfSameRole() = runTest {
        val cachedUrl = "http://10.0.0.10:8080"
        val configuredUrl = "http://10.0.0.20:8080"
        val probe = fakeProbe(known = { url ->
            when (url) {
                cachedUrl -> outcome(CameraRole.FACE, url).copy(
                    camera = DiscoveredRestCamera(
                        CameraRole.FACE, url, "golfcam1", healthy = true, ready = false,
                        error = "Camera is busy"
                    )
                )
                configuredUrl -> outcome(CameraRole.FACE, url)
                "http://10.0.0.21:8080" -> outcome(CameraRole.DTL, url)
                else -> ProbeOutcome(false)
            }
        })

        val result = RestCameraDiscovery({ error("Subnet should not be scanned") }, probe)
            .discover(
                CameraUrls(face = cachedUrl),
                CameraUrls(configuredUrl, "http://10.0.0.21:8080")
            )

        assertEquals(configuredUrl, result.cameras[CameraRole.FACE]?.baseUrl)
        assertTrue(result.cameras[CameraRole.FACE]?.ready == true)
    }

    @Test
    fun discoveryTracksSameDeviceIdAcrossBaseUrlChange() = runTest {
        val oldUrl = "http://10.0.0.10:8080"
        val newUrl = "http://10.0.0.77:8080"
        val probe = fakeProbe(known = { url ->
            when (url) {
                oldUrl -> ProbeOutcome(
                    true,
                    DiscoveredRestCamera(
                        CameraRole.FACE, oldUrl, "old-hint", true, false,
                        deviceId = "GC-X101"
                    )
                )
                newUrl -> ProbeOutcome(
                    true,
                    DiscoveredRestCamera(
                        CameraRole.FACE, newUrl, "new-hint", true, true,
                        deviceId = "GC-X101"
                    )
                )
                else -> ProbeOutcome(false)
            }
        })

        val result = RestCameraDiscovery({ null }, probe).discover(
            CameraUrls(face = oldUrl),
            CameraUrls(face = newUrl)
        )

        assertEquals(setOf("GC-X101"), result.devices.keys)
        assertEquals(newUrl, result.devices["GC-X101"]?.baseUrl)
    }

    @Test
    fun unassignedCameraIsDiscoverableByIdentityBeforeRoleAssignment() = runTest {
        val camera = DiscoveredRestCamera(
            role = null,
            baseUrl = "http://10.0.0.44:8080",
            hostname = "temporary-hint",
            healthy = true,
            ready = true,
            deviceId = "GC-X404"
        )
        val result = RestCameraDiscovery(
            subnetProvider = { ActiveIpv4Subnet("10.0.0.2", 24) },
            probe = fakeProbe(scan = { ip ->
                if (ip == "10.0.0.3") ProbeOutcome(true, camera) else ProbeOutcome(false)
            }),
            maxCandidates = 1
        ).discover(CameraUrls(), CameraUrls())

        assertTrue(result.cameras.isEmpty())
        assertEquals(camera, result.devices["GC-X404"])
    }

    @Test
    fun partialSubnetDiscoveryReturnsTheFoundRoleAndDiagnostics() = runTest {
        val discovery = RestCameraDiscovery(
            subnetProvider = { ActiveIpv4Subnet("192.168.5.10", 24) },
            probe = fakeProbe(scan = { ip ->
                if (ip == "192.168.5.11") outcome(CameraRole.FACE, "http://$ip:8080")
                else ProbeOutcome(false)
            }),
            maxCandidates = 6,
            concurrency = 2
        )

        val result = discovery.discover(CameraUrls(), CameraUrls())

        assertEquals(setOf(CameraRole.FACE), result.cameras.keys)
        assertEquals(6, result.candidateCount)
        assertEquals(6, result.scannedCount)
        assertEquals("192.168.5.10", result.phoneIpv4)
    }

    @Test
    fun fullSubnetDiscoveryStopsAfterBothRolesAreFound() = runTest {
        val discovery = RestCameraDiscovery(
            subnetProvider = { ActiveIpv4Subnet("192.168.9.10", 24) },
            probe = fakeProbe(scan = { ip ->
                when (ip) {
                    "192.168.9.11" -> outcome(CameraRole.FACE, "http://$ip:8080")
                    "192.168.9.9" -> outcome(CameraRole.DTL, "http://$ip:8080")
                    else -> ProbeOutcome(false)
                }
            }),
            maxCandidates = 30,
            concurrency = 2
        )

        val result = discovery.discover(CameraUrls(), CameraUrls())

        assertEquals(setOf(CameraRole.FACE, CameraRole.DTL), result.cameras.keys)
        assertTrue(result.scannedCount < result.candidateCount)
        assertEquals(2, result.portMatches)
    }

    @Test
    fun subnetScanUsesBoundedConcurrency() = runTest {
        val active = AtomicInteger()
        val maximum = AtomicInteger()
        val discovery = RestCameraDiscovery(
            subnetProvider = { ActiveIpv4Subnet("172.16.2.20", 24) },
            probe = fakeProbe(scan = {
                val now = active.incrementAndGet()
                maximum.updateAndGet { old -> maxOf(old, now) }
                delay(20)
                active.decrementAndGet()
                ProbeOutcome(false)
            }),
            maxCandidates = 20,
            concurrency = 3
        )

        discovery.discover(CameraUrls(), CameraUrls())

        assertTrue(maximum.get() <= 3)
        assertTrue(maximum.get() > 1)
    }

    @Test
    fun cancellingDiscoveryCancelsActiveProbeWorkers() = runTest {
        val entered = CompletableDeferred<Unit>()
        val cancelled = AtomicBoolean(false)
        val discovery = RestCameraDiscovery(
            subnetProvider = { ActiveIpv4Subnet("192.168.50.10", 24) },
            probe = fakeProbe(scan = {
                entered.complete(Unit)
                try {
                    awaitCancellation()
                } finally {
                    cancelled.set(true)
                }
            }),
            maxCandidates = 10,
            concurrency = 2
        )
        val job = launch { discovery.discover(CameraUrls(), CameraUrls()) }
        entered.await()

        job.cancelAndJoin()

        assertTrue(cancelled.get())
    }

    @Test
    fun runtimeDiscoveryDoesNotOverwriteManualSettings() {
        val manual = GolfCamSettings(
            face = CameraEndpoint("http://manual-face:8080"),
            dtl = CameraEndpoint("http://manual-dtl:8080")
        )

        val runtime = resolveRuntimeSettings(
            manual,
            CameraUrls("http://192.168.44.2:8080", "http://192.168.44.3:8080")
        )

        assertEquals("http://manual-face:8080", manual.face.baseUrl)
        assertEquals("http://manual-dtl:8080", manual.dtl.baseUrl)
        assertEquals("http://192.168.44.2:8080", runtime.face.baseUrl)
        assertEquals("http://192.168.44.3:8080", runtime.dtl.baseUrl)
    }

    @Test
    fun noActiveWifiReturnsUsefulFailureWithoutScanning() = runTest {
        val result = RestCameraDiscovery(
            subnetProvider = { null },
            probe = fakeProbe()
        ).discover(CameraUrls(), CameraUrls())

        assertTrue(result.cameras.isEmpty())
        assertTrue(result.diagnostics.single().contains("No active Wi-Fi"))
    }

    private fun fakeProbe(
        known: suspend (String) -> ProbeOutcome = { ProbeOutcome(false) },
        scan: suspend (String) -> ProbeOutcome = { ProbeOutcome(false) }
    ) = object : RestDiscoveryProbe {
        override suspend fun checkKnownUrl(baseUrl: String) = known(baseUrl)
        override suspend fun scanHost(ipv4: String) = scan(ipv4)
    }

    private fun outcome(role: CameraRole, url: String) = ProbeOutcome(
        portOpen = true,
        camera = DiscoveredRestCamera(
            role = role,
            baseUrl = url,
            hostname = if (role == CameraRole.FACE) "golfcam1" else "golfcam2",
            healthy = true,
            ready = true
        )
    )
}
