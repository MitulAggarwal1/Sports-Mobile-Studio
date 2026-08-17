package com.golfcam.app.ui.screens

import com.golfcam.app.BuildConfig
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AddGolfCamCredentialTest {
    private val configuredPassphrase = BuildConfig.DEVELOPMENT_SETUP_PASSWORD.ifEmpty { java.util.UUID.randomUUID().toString() }

    @Test
    fun developmentCredentialReachesSetupWifiConnector() = runTest {
        assertTrue(BuildConfig.DEVELOPMENT_SETUP_CREDENTIAL_ENABLED)
        assertTrue(configuredPassphrase.length in 8..63)
        val credential = requireNotNull(
            SetupNetworkCredential.forDevelopmentBuild(
                BuildConfig.DEVELOPMENT_SETUP_CREDENTIAL_ENABLED,
                configuredPassphrase
            )
        )
        val connector = RecordingConnector()
        val controller = AddGolfCamController(this, connector, ReadyClient(), credential) { null }

        controller.selectCamera("GolfCam-Setup-A001")
        advanceUntilIdle()

        assertSame(credential, connector.receivedCredential)
        assertEquals(AddGolfCamStep.CHOOSE_WIFI, controller.state.value.step)
    }

    @Test
    fun credentialIsRedactedAndNeverAddedToUiStateOrErrorText() = runTest {
        val credentialValue = configuredPassphrase
        val credential = requireNotNull(SetupNetworkCredential.forDevelopmentBuild(true, credentialValue))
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
    fun productionConfigurationCannotUseDevelopmentCredential() {
        assertNull(
            SetupNetworkCredential.forDevelopmentBuild(
                enabled = false,
                configuredValue = configuredPassphrase
            )
        )
    }

    @Test
    fun debugDiscoveryConnectsToSingleVisibleSetupCameraWithoutQr() = runTest {
        val credential = requireNotNull(
            SetupNetworkCredential.forDevelopmentBuild(true, configuredPassphrase)
        )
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
    fun releaseSelectionRetainsSecureQrCredentialRequirement() = runTest {
        val connector = RecordingConnector()
        val controller = AddGolfCamController(this, connector, ReadyClient(), null) { null }

        controller.selectCamera("GolfCam-Setup-A001")
        advanceUntilIdle()

        assertEquals(AddGolfCamStep.PAIRING_REQUIRED, controller.state.value.step)
        assertNull(connector.receivedCredential)
        assertTrue(controller.state.value.message.orEmpty().contains("QR"))
    }

    @Test
    fun changeWifiRejectsProvisioningStatusFromAnotherDevice() = runTest {
        val credential = requireNotNull(
            SetupNetworkCredential.forDevelopmentBuild(true, configuredPassphrase)
        )
        val membership = GolfCamSystemMembership(
            camera1 = GolfCamSystemMember(
                "GC-A001", CameraRole.FACE, "http://192.0.2.11:8080"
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

    private class RecordingConnector(
        private val failConnection: Boolean = false
    ) : SetupWifiConnector {
        var receivedCredential: SetupNetworkCredential? = null
        var receivedSsid: String? = null

        override suspend fun setupSsids(): List<String> = listOf("GolfCam-Setup-A001")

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
