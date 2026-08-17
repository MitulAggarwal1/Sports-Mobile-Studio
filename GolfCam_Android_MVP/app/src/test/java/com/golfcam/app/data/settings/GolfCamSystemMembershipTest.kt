package com.golfcam.app.data.settings

import com.golfcam.app.data.DiscoveredRestCamera
import com.golfcam.app.data.resolveRuntimeSettings
import com.golfcam.app.domain.CameraRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class GolfCamSystemMembershipTest {
    @Test
    fun distinctDeviceIdsAreAcceptedAndDuplicateIsRejected() {
        val one = GolfCamSystemMembership().add(camera("GC-X101", "http://10.0.0.10:8080"))
        val pair = one.add(camera("GC-X202", "http://10.0.0.11:8080"))

        assertTrue(pair.hasValidPair)
        assertThrows(IllegalArgumentException::class.java) {
            one.add(camera("GC-X101", "http://10.0.0.99:8080"))
        }
    }

    @Test
    fun cameraOrderDoesNotDetermineRoleAndExactlyOneOfEachIsRequired() {
        val pair = GolfCamSystemMembership()
            .add(camera("GC-X101", "http://10.0.0.10:8080"))
            .add(camera("GC-X202", "http://10.0.0.11:8080"))

        assertFalse(pair.hasValidRoles)
        val assigned = pair.assign(faceDeviceId = "GC-X202")

        assertEquals(CameraRole.DTL, assigned.camera1?.role)
        assertEquals(CameraRole.FACE, assigned.camera2?.role)
        assertTrue(assigned.hasValidRoles)
    }

    @Test
    fun addressChangesRefreshLocationWithoutChangingIdentityOrRole() {
        val assigned = GolfCamSystemMembership()
            .add(camera("GC-X101", "http://10.0.0.10:8080"))
            .add(camera("GC-X202", "http://10.0.0.11:8080"))
            .assign("GC-X101")

        val refreshed = assigned.refreshAddresses(
            mapOf("GC-X101" to camera("GC-X101", "http://10.0.0.77:8080"))
        )

        assertEquals("GC-X101", refreshed.camera1?.deviceId)
        assertEquals(CameraRole.FACE, refreshed.camera1?.role)
        assertEquals("http://10.0.0.77:8080", refreshed.camera1?.baseUrl)
        assertEquals("http://10.0.0.77:8080", refreshed.roleUrls().face)

        val runtime = resolveRuntimeSettings(GolfCamSettings(), refreshed.roleUrls())
        assertEquals("http://10.0.0.77:8080", runtime.face.baseUrl)
        assertEquals("http://10.0.0.11:8080", runtime.dtl.baseUrl)
    }

    private fun camera(deviceId: String, baseUrl: String) = DiscoveredRestCamera(
        role = null,
        baseUrl = baseUrl,
        hostname = "network-hint",
        healthy = true,
        ready = true,
        deviceId = deviceId,
        hardwareRevision = "test",
        setupSsid = "GolfCam-Setup-${deviceId.removePrefix("GC-")}"
    )
}
