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
    fun addGolfCamManagementShortcutsOpenEachExactDeviceDirectly() {
        val camera1 = openManagedCamera(
            membership, "GC-A001", CameraManagementReturnDestination.ADD_GOLFCAM
        )
        val camera2 = openManagedCamera(
            membership, "GC-A002", CameraManagementReturnDestination.ADD_GOLFCAM
        )

        assertEquals(ManagedCameraNavigation("GC-A001", CameraManagementReturnDestination.ADD_GOLFCAM), camera1)
        assertEquals(ManagedCameraNavigation("GC-A002", CameraManagementReturnDestination.ADD_GOLFCAM), camera2)
        assertFalse(camera1 == camera2)
    }

    @Test
    fun settingsManagementShortcutsOpenFaceAndDtlDevicesDirectly() {
        val face = openManagedCamera(
            membership, "GC-A001", CameraManagementReturnDestination.SETTINGS
        )
        val dtl = openManagedCamera(
            membership, "GC-A002", CameraManagementReturnDestination.SETTINGS
        )

        assertEquals("GC-A001", face.deviceId)
        assertEquals("GC-A002", dtl.deviceId)
        assertEquals(CameraManagementReturnDestination.SETTINGS, face.returnDestination)
        assertEquals(CameraManagementReturnDestination.SETTINGS, dtl.returnDestination)
    }

    @Test
    fun managementBackDestinationMatchesWhereItWasOpened() {
        assertEquals(
            CameraManagementReturnDestination.ADD_GOLFCAM,
            openManagedCamera(
                membership, "GC-A001", CameraManagementReturnDestination.ADD_GOLFCAM
            ).returnDestination
        )
        assertEquals(
            CameraManagementReturnDestination.SETTINGS,
            openManagedCamera(
                membership, "GC-A001", CameraManagementReturnDestination.SETTINGS
            ).returnDestination
        )
    }

    @Test
    fun changeWifiTargetsSelectedRoleWithoutChangingMembership() {
        val before = membership.copy()

        assertEquals(CameraRole.FACE, managedCameraRole(checkNotNull(managedSavedCamera(membership, "GC-A001"))))
        assertEquals(CameraRole.DTL, managedCameraRole(checkNotNull(managedSavedCamera(membership, "GC-A002"))))
        assertEquals(before, membership)
        assertEquals(CameraRole.FACE, membership.camera1?.role)
        assertEquals(CameraRole.DTL, membership.camera2?.role)
    }

    @Test
    fun transientQrArchitectureDoesNotExposeARePairAction() {
        val labels = ManagedCameraAction.entries.map { it.label }

        assertTrue(labels.contains("Change Wi-Fi"))
        assertTrue(labels.contains("Remove from app"))
        assertTrue(labels.contains("Factory reset"))
        assertFalse(labels.any { it.contains("pair", ignoreCase = true) })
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
