package com.golfcam.app.ui.screens

import com.golfcam.app.data.settings.GolfCamSystemMember
import com.golfcam.app.data.settings.GolfCamSystemMembership
import com.golfcam.app.domain.CameraRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GolfCamSystemUxTest {
    private val membership = GolfCamSystemMembership(
        camera1 = GolfCamSystemMember("GC-A001", CameraRole.FACE, "http://10.0.0.11:8080"),
        camera2 = GolfCamSystemMember("GC-A002", CameraRole.DTL, "http://10.0.0.12:8080")
    )

    @Test
    fun savedCameraLabelsContainCorrectRolesIdsAndAvailableStatus() {
        val rows = savedCameraPresentations(
            membership,
            mapOf(CameraRole.FACE to "Healthy • Ready", CameraRole.DTL to "Camera offline")
        )

        assertEquals(SavedCameraPresentation(1, "GC-A001", "Face-On", "Connected"), rows[0])
        assertEquals(
            SavedCameraPresentation(2, "GC-A002", "Down-the-Line", "Camera offline"),
            rows[1]
        )
    }

    @Test
    fun manageCameraSelectsExactSavedMember() {
        assertEquals("GC-A002", managedSavedCamera(membership, "GC-A002")?.deviceId)
        assertEquals(CameraRole.DTL, managedSavedCamera(membership, "GC-A002")?.role)
        assertNull(managedSavedCamera(membership, "GC-OTHER"))
    }

    @Test
    fun oneCameraResumeCopyExplainsWhyCameraTwoIsNext() {
        val one = membership.copy(camera2 = null)

        val message = cameraOneResumeMessage(one).orEmpty()

        assertTrue(message.contains("Camera 1 already configured"))
        assertTrue(message.contains("GC-A001"))
        assertTrue(message.contains("Now setting up Camera 2 of 2"))
    }

    @Test
    fun releaseBuildDoesNotExposeDeveloperTools() {
        assertTrue(developerToolsVisible(true))
        assertFalse(developerToolsVisible(false))
    }
}
