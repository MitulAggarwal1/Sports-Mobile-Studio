package com.golfcam.app.data

import com.golfcam.app.data.settings.GolfCamSystemMember
import com.golfcam.app.domain.CameraRole
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class ChangeWifiCoordinatorTest {
    private val masterSecret = "abcdefghijklmnopqrstuvwxyzABCDEF"
    private val rawQr =
        "golfcam://pair?v=1&product=GolfCam&id=GC-A001&ssid=GolfCam-Setup-A001&secret=$masterSecret"
    private val member = GolfCamSystemMember("GC-A001", CameraRole.FACE, "http://192.0.2.11:8080")

    @Test
    fun reachableNormalAddressUsesAuthenticatedEnterSetup() = runTest {
        val actions = FakePairingActions()
        val connector = FakeSetupWifiConnector(listOf("GolfCam-Setup-A001"))

        val result = ChangeWifiCoordinator(actions, connector).prepare(member, rawQr)

        assertEquals(ChangeWifiPreparation.Ready(ChangeWifiRoute.AUTHENTICATED_TRANSITION), result)
        assertEquals(1, actions.challengeCalls)
        assertEquals(1, actions.submitCalls)
        assertEquals(0, connector.scanCalls)
    }

    @Test
    fun unreachableNormalAddressAndExactVisibleSsidResumesSetupWithoutActionPost() = runTest {
        val actions = FakePairingActions(endpointUnavailable = true)
        val connector = FakeSetupWifiConnector(listOf("GolfCam-Setup-A001"))

        val result = ChangeWifiCoordinator(actions, connector).prepare(member, rawQr)

        assertEquals(ChangeWifiPreparation.Ready(ChangeWifiRoute.ALREADY_IN_SETUP), result)
        assertEquals(1, actions.challengeCalls)
        assertEquals(0, actions.submitCalls)
        assertEquals(1, connector.scanCalls)
    }

    @Test
    fun wrongSetupCameraDoesNotResumeSelectedCamera() = runTest {
        val actions = FakePairingActions(endpointUnavailable = true)
        val connector = FakeSetupWifiConnector(listOf("GolfCam-Setup-A002"))

        val result = ChangeWifiCoordinator(actions, connector).prepare(member, rawQr)

        assertTrue(result is ChangeWifiPreparation.Waiting)
        assertEquals(0, actions.submitCalls)
    }

    @Test
    fun neitherEndpointNorSetupApProducesSecretFreeRetryableState() = runTest {
        val actions = FakePairingActions(endpointUnavailable = true)
        val result = ChangeWifiCoordinator(actions, FakeSetupWifiConnector(emptyList()))
            .prepare(member, rawQr)

        val message = (result as ChangeWifiPreparation.Waiting).message
        assertTrue(message.contains("GolfCam isn't reachable yet."))
        assertTrue(message.contains("GolfCam-Setup-A001"))
        assertTrue(message.contains("retry", ignoreCase = true))
        assertFalse(message.contains(masterSecret))
        assertEquals(0, actions.submitCalls)
    }

    @Test
    fun reachableWrongDeviceChallengeIsRejectedBeforeProofSubmission() = runTest {
        val actions = FakePairingActions(challengeDeviceId = "GC-A002")

        val failure = runCatching {
            ChangeWifiCoordinator(actions, FakeSetupWifiConnector(emptyList())).prepare(member, rawQr)
        }.exceptionOrNull()

        assertTrue(failure?.message.orEmpty().contains("does not match"))
        assertEquals(0, actions.submitCalls)
    }

    private class FakePairingActions(
        private val endpointUnavailable: Boolean = false,
        private val challengeDeviceId: String = "GC-A001"
    ) : PairingActionGateway {
        var challengeCalls = 0
        var submitCalls = 0

        override suspend fun challenge(baseUrl: String, purpose: String): PairingChallenge {
            challengeCalls++
            if (endpointUnavailable) {
                throw PairingEndpointUnavailableException(IOException("connection refused"))
            }
            return PairingChallenge(1, challengeDeviceId, purpose, "nonce-1", 9_999_999_999)
        }

        override suspend fun submit(
            baseUrl: String,
            purpose: String,
            deviceId: String,
            credential: SetupNetworkCredential,
            challenge: PairingChallenge
        ): PairingActionResponse {
            submitCalls++
            return PairingActionResponse(true, deviceId, purpose, "transitioning_to_setup")
        }
    }

    private class FakeSetupWifiConnector(private val visibleSsids: List<String>) : SetupWifiConnector {
        var scanCalls = 0
        override suspend fun setupSsids(): List<String> {
            scanCalls++
            return visibleSsids
        }
        override suspend fun connect(ssid: String, credential: SetupNetworkCredential) = Unit
        override suspend fun awaitNormalNetwork(timeoutMillis: Long) = true
        override fun release() = Unit
    }
}
