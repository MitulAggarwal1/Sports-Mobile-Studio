package com.golfcam.app.ui.screens

import com.golfcam.app.BuildConfig
import com.golfcam.app.data.ProvisionWifiResponse
import com.golfcam.app.data.ProvisioningClient
import com.golfcam.app.data.ProvisioningNetwork
import com.golfcam.app.data.ProvisioningStatus
import com.golfcam.app.data.SETUP_NETWORK_CONNECTION_ERROR
import com.golfcam.app.data.SetupNetworkCredential
import com.golfcam.app.data.SetupWifiConnector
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
    @Test
    fun developmentCredentialReachesSetupWifiConnector() = runTest {
        assertTrue(BuildConfig.DEVELOPMENT_SETUP_CREDENTIAL_ENABLED)
        val credential = requireNotNull(
            SetupNetworkCredential.forDevelopmentBuild(
                BuildConfig.DEVELOPMENT_SETUP_CREDENTIAL_ENABLED,
                BuildConfig.DEVELOPMENT_SETUP_PASSWORD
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
        val credentialValue = BuildConfig.DEVELOPMENT_SETUP_PASSWORD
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
                configuredValue = BuildConfig.DEVELOPMENT_SETUP_PASSWORD
            )
        )
    }

    private class RecordingConnector(
        private val failConnection: Boolean = false
    ) : SetupWifiConnector {
        var receivedCredential: SetupNetworkCredential? = null

        override suspend fun setupSsids(): List<String> = listOf("GolfCam-Setup-A001")

        override suspend fun connect(ssid: String, credential: SetupNetworkCredential) {
            receivedCredential = credential
            if (failConnection) throw IllegalStateException(SETUP_NETWORK_CONNECTION_ERROR)
        }

        override suspend fun awaitNormalNetwork(timeoutMillis: Long): Boolean = true

        override fun release() = Unit
    }

    private class ReadyClient : ProvisioningClient {
        override suspend fun status() = ProvisioningStatus(
            deviceId = "GC-A001",
            hardwareRevision = "prototype-pizero-w",
            setupSsid = "GolfCam-Setup-A001",
            state = "setup",
            setupActive = true
        )

        override suspend fun networks(): List<ProvisioningNetwork> = emptyList()

        override suspend fun submit(ssid: String, password: String) =
            ProvisionWifiResponse(accepted = true)
    }
}
