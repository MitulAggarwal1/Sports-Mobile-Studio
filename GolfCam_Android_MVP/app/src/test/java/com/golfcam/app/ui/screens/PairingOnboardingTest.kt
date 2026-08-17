package com.golfcam.app.ui.screens

import com.golfcam.app.data.ProvisionWifiResponse
import com.golfcam.app.data.ProvisioningClient
import com.golfcam.app.data.ProvisioningNetwork
import com.golfcam.app.data.ProvisioningStatus
import com.golfcam.app.data.SetupNetworkCredential
import com.golfcam.app.data.SetupWifiConnector
import com.golfcam.app.data.CameraLogger
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PairingOnboardingTest {
    private val secret = "abcdefghijklmnopqrstuvwxyzABCDEF"
    private fun qr(id: String) = "golfcam://pair?v=1&product=GolfCam&id=$id&ssid=GolfCam-Setup-${id.removePrefix("GC-")}&secret=$secret"

    @Test
    fun qrCredentialReachesConnectorAndIsAbsentFromUiState() = runTest {
        val connector = RecordingConnector()
        val logger = RecordingLogger()
        val controller = controller(connector, status("GC-A001"), logger)
        controller.acceptPairingCode(qr("GC-A001"))
        advanceUntilIdle()
        assertNotNull(connector.credential)
        assertEquals("GolfCam-Setup-A001", connector.ssid)
        assertEquals(
            "C1CS5TZSk1NB8usq6j9SNgjxoqMKg7H0qJ4DLVOS_7M",
            connector.credential?.passphrase()
        )
        assertFalse(connector.credential?.passphrase() == secret)
        assertEquals(AddGolfCamStep.CHOOSE_WIFI, controller.state.value.step)
        assertFalse(controller.state.value.toString().contains(secret))
        assertFalse(
            controller.state.value.toString()
                .contains("C1CS5TZSk1NB8usq6j9SNgjxoqMKg7H0qJ4DLVOS_7M")
        )
        assertEquals(
            "GolfCam setup credential source: pairing; ssid=GolfCam-Setup-A001",
            logger.messages.first { it.startsWith("GolfCam setup credential source:") }
        )
        assertTrue(logger.messages.contains(
            "Pairing code accepted: deviceId=GC-A001 setupSsid=GolfCam-Setup-A001"
        ))
        assertTrue(logger.messages.contains(
            "Selecting setup camera from pairing: GolfCam-Setup-A001"
        ))
        assertFalse(logger.messages.joinToString().contains(secret))
        assertFalse(
            logger.messages.joinToString()
                .contains("C1CS5TZSk1NB8usq6j9SNgjxoqMKg7H0qJ4DLVOS_7M")
        )
    }

    @Test
    fun cameraOneQrCannotPairCameraTwo() = runTest {
        val controller = controller(RecordingConnector(), status("GC-A002"))
        controller.acceptPairingCode(qr("GC-A001"))
        advanceUntilIdle()
        assertEquals(AddGolfCamStep.ERROR, controller.state.value.step)
        assertFalse(controller.state.value.message.orEmpty().contains(secret))
    }

    @Test
    fun qrSetupSsidMustExactlyMatchProvisioningStatus() = runTest {
        val returned = status("GC-A001").copy(setupSsid = "GolfCam-Setup-A002")
        val controller = controller(RecordingConnector(), returned)

        controller.acceptPairingCode(qr("GC-A001"))
        advanceUntilIdle()

        assertEquals(AddGolfCamStep.ERROR, controller.state.value.step)
        assertFalse(controller.state.value.message.orEmpty().contains(secret))
    }

    @Test
    fun qrResumeRequiresProvisioningApiToReportSetupActive() = runTest {
        val controller = controller(RecordingConnector(), status("GC-A001").copy(setupActive = false))

        controller.acceptPairingCode(qr("GC-A001"))
        advanceUntilIdle()

        assertEquals(AddGolfCamStep.ERROR, controller.state.value.step)
        assertFalse(controller.state.value.message.orEmpty().contains(secret))
    }

    private fun kotlinx.coroutines.test.TestScope.controller(
        connector: RecordingConnector,
        returnedStatus: ProvisioningStatus,
        logger: CameraLogger = RecordingLogger()
    ) = AddGolfCamController(
        scope = this,
        connector = connector,
        client = object : ProvisioningClient {
            override suspend fun status() = returnedStatus
            override suspend fun networks() = emptyList<ProvisioningNetwork>()
            override suspend fun submit(ssid: String, password: String) = ProvisionWifiResponse(true)
        },
        setupCredential = null,
        logger = logger,
        rediscover = { null }
    )

    private fun status(id: String) = ProvisioningStatus(
        deviceId = id,
        hardwareRevision = "test",
        setupSsid = "GolfCam-Setup-${id.removePrefix("GC-")}",
        state = "setup",
        setupActive = true
    )

    private class RecordingConnector : SetupWifiConnector {
        var ssid: String? = null
        var credential: SetupNetworkCredential? = null
        override suspend fun setupSsids() = emptyList<String>()
        override suspend fun connect(ssid: String, credential: SetupNetworkCredential) {
            this.ssid = ssid
            this.credential = credential
        }
        override suspend fun awaitNormalNetwork(timeoutMillis: Long) = true
        override fun release() = Unit
    }

    private class RecordingLogger : CameraLogger {
        val messages = mutableListOf<String>()
        override fun debug(message: String) { messages += message }
        override fun error(message: String, error: Throwable) { messages += message }
    }
}
