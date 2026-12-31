package com.golfcam.app.ui.screens

import com.golfcam.app.data.ProvisionWifiResponse
import com.golfcam.app.data.ProvisioningClient
import com.golfcam.app.data.ProvisioningNetwork
import com.golfcam.app.data.ProvisioningStatus
import com.golfcam.app.data.SETUP_NETWORK_CONNECTION_ERROR
import com.golfcam.app.data.SetupNetworkCredential
import com.golfcam.app.data.SetupWifiConnector
import com.golfcam.app.data.settings.GolfCamSystemMember
import com.golfcam.app.data.settings.GolfCamSystemMembership
import com.golfcam.app.domain.CameraRole
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AddGolfCamCredentialTest {
    @Test
    fun setupPassphraseMatchesCameraCharacterAndLengthLimits() {
        assertFalse(SetupNetworkCredential.isValid(""))
        assertFalse(SetupNetworkCredential.isValid("x".repeat(64)))
        assertFalse(SetupNetworkCredential.isValid("x".repeat(8) + "\n"))
        assertTrue(SetupNetworkCredential.isValid("x".repeat(8)))
        assertTrue(SetupNetworkCredential.isValid("x".repeat(63)))
    }

    @Test
    fun perCameraCredentialReachesSetupWifiConnector() = runTest {
        val credential = SetupNetworkCredential.fromConfiguredValue(
            java.util.UUID.randomUUID().toString()
        )
        val connector = RecordingConnector()
        val controller = AddGolfCamController(this, connector, ReadyClient()) { null }

        controller.selectCamera("GolfCam-Setup-A001", credential)
        advanceUntilIdle()

        assertSame(credential, connector.receivedCredential)
        assertEquals(AddGolfCamStep.CHOOSE_WIFI, controller.state.value.step)
    }

    @Test
    fun credentialIsRedactedAndNeverAddedToUiStateOrErrorText() = runTest {
        val credentialValue = java.util.UUID.randomUUID().toString()
        val credential = SetupNetworkCredential.fromConfiguredValue(credentialValue)
        val connector = RecordingConnector(failConnection = true)
        val controller = AddGolfCamController(this, connector, ReadyClient(), credential) { null }

        assertFalse(credential.toString().contains(credentialValue))
        assertFalse(controller.state.value.toString().contains(credentialValue))

        controller.selectCamera("GolfCam-Setup-A001")
        advanceUntilIdle()

        assertEquals(SETUP_NETWORK_CONNECTION_ERROR, controller.state.value.message)
        assertFalse(controller.state.value.toString().contains(credentialValue))
    }

    @Test
    fun debugDiscoveryConnectsToSingleVisibleSetupCameraWithoutQr() = runTest {
        val credential = SetupNetworkCredential.fromConfiguredValue(java.util.UUID.randomUUID().toString())
        val connector = RecordingConnector()
        val controller = AddGolfCamController(this, connector, ReadyClient(), credential) { null }

        controller.findCameras()
        advanceUntilIdle()

        assertEquals(listOf("GolfCam-Setup-A001"), controller.state.value.setupSsids)
        assertEquals(AddGolfCamStep.CHOOSE_CAMERA, controller.state.value.step)
        controller.selectCamera("GolfCam-Setup-A001")
        advanceUntilIdle()

        assertEquals("GolfCam-Setup-A001", connector.receivedSsid)
        assertSame(credential, connector.receivedCredential)
        assertEquals(AddGolfCamStep.CHOOSE_WIFI, controller.state.value.step)
    }

    @Test
    fun changeWifiRejectsProvisioningStatusFromAnotherDevice() = runTest {
        val credential = SetupNetworkCredential.fromConfiguredValue(java.util.UUID.randomUUID().toString())
        val membership = GolfCamSystemMembership(
            camera1 = GolfCamSystemMember(
                "GC-A001", CameraRole.FACE, "http://192.168.1.21:8080"
            )
        )
        val controller = AddGolfCamController(
            scope = this,
            connector = RecordingConnector(),
            client = ReadyClient("GC-A002"),
            setupCredential = credential,
            initialMembership = membership,
            reprovisionDeviceId = "GC-A001",
            rediscover = { null }
        )

        controller.selectCamera("GolfCam-Setup-A001")
        advanceUntilIdle()

        assertEquals(AddGolfCamStep.ERROR, controller.state.value.step)
        assertTrue(controller.state.value.message.orEmpty().contains("selected system camera"))
    }

    @Test
    fun changeWifiScanShowsOnlyTheSelectedSavedCamera() = runTest {
        val membership = GolfCamSystemMembership(
            camera1 = GolfCamSystemMember(
                "GC-A001", CameraRole.FACE, "http://192.168.1.21:8080"
            )
        )
        val controller = AddGolfCamController(
            scope = this,
            connector = RecordingConnector(
                visibleSsids = listOf("GolfCam-Setup-A001", "GolfCam-Setup-A002")
            ),
            client = ReadyClient(),
            setupCredential = SetupNetworkCredential.fromConfiguredValue(
                java.util.UUID.randomUUID().toString()
            ),
            initialMembership = membership,
            reprovisionDeviceId = "GC-A001",
            rediscover = { null }
        )

        controller.findCameras()
        advanceUntilIdle()

        assertEquals(listOf("GolfCam-Setup-A001"), controller.state.value.setupSsids)
        assertEquals(AddGolfCamStep.CHOOSE_CAMERA, controller.state.value.step)
    }

    private class RecordingConnector(
        private val failConnection: Boolean = false,
        private val visibleSsids: List<String> = listOf("GolfCam-Setup-A001")
    ) : SetupWifiConnector {
        var receivedCredential: SetupNetworkCredential? = null
        var receivedSsid: String? = null

        override suspend fun setupSsids(): List<String> = visibleSsids

        override suspend fun connect(ssid: String, credential: SetupNetworkCredential) {
            receivedSsid = ssid
            receivedCredential = credential
            if (failConnection) throw IllegalStateException(SETUP_NETWORK_CONNECTION_ERROR)
        }

        override suspend fun awaitNormalNetwork(timeoutMillis: Long): Boolean = true

        override fun release() = Unit
    }

    private class ReadyClient(private val deviceId: String = "GC-A001") : ProvisioningClient {
        override suspend fun status() = ProvisioningStatus(
            deviceId = deviceId,
            hardwareRevision = "prototype-pizero-w",
            setupSsid = "GolfCam-Setup-${deviceId.removePrefix("GC-")}",
            state = "setup",
            setupActive = true
        )

        override suspend fun networks(): List<ProvisioningNetwork> = emptyList()

        override suspend fun submit(ssid: String, password: String) =
            ProvisionWifiResponse(accepted = true)
    }
}
