package com.golfcam.app.ui.screens

import com.golfcam.app.data.ProvisionWifiResponse
import com.golfcam.app.data.ProvisioningClient
import com.golfcam.app.data.ProvisioningNetwork
import com.golfcam.app.data.ProvisioningStatus
import com.golfcam.app.data.SetupNetworkCredential
import com.golfcam.app.data.SetupWifiConnector
import com.golfcam.app.data.DiscoveredRestCamera
import java.io.IOException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AddGolfCamHandoffTest {
    @Test
    fun acceptedResponseEntersTransitioningBeforeSetupNetworkRelease() = runTest {
        val connector = FakeConnector()
        val controller = controller(connector, FakeClient()) { true }

        submitHomeWifi(controller)
        runCurrent()

        assertEquals(AddGolfCamStep.TRANSITIONING, controller.state.value.step)
        assertEquals(PROVISIONING_TRANSITION_MESSAGE, controller.state.value.message)
        assertEquals(0, connector.releaseCount)
        assertEquals("", controller.state.value.wifiPassword)

        advanceTimeBy(SETUP_AP_TEARDOWN_DELAY_MS)
        runCurrent()
        assertEquals(1, connector.releaseCount)
    }

    @Test
    fun rediscoveryRunsOnlyAfterReleaseAndNormalNetworkWait() = runTest {
        val connector = FakeConnector()
        var attempts = 0
        val controller = controller(connector, FakeClient()) {
            assertFalse("Discovery ran while still bound to setup Wi-Fi", connector.boundToSetup)
            assertTrue("Discovery ran before waiting for normal Wi-Fi", connector.normalNetworkWaited)
            attempts += 1
            true
        }

        submitHomeWifi(controller)
        advanceUntilIdle()

        assertEquals(1, attempts)
        assertEquals(AddGolfCamStep.CAMERA_COMPLETE, controller.state.value.step)
        assertEquals("GC-A001 connected", controller.state.value.message)
    }

    @Test
    fun delayedCameraAppearanceRetriesAndStopsImmediatelyAfterSuccess() = runTest {
        val connector = FakeConnector()
        val outcomes = ArrayDeque(listOf(false, false, true, true))
        var attempts = 0
        val controller = controller(connector, FakeClient()) {
            attempts += 1
            outcomes.removeFirst()
        }

        submitHomeWifi(controller)
        advanceUntilIdle()

        assertEquals(3, attempts)
        assertEquals(AddGolfCamStep.CAMERA_COMPLETE, controller.state.value.step)
        assertEquals(SETUP_AP_TEARDOWN_DELAY_MS + 4_000L + 6_000L, testScheduler.currentTime)
    }

    @Test
    fun rediscoveryTimeoutIsBoundedAndDoesNotBlameWifiPassword() = runTest {
        val connector = FakeConnector()
        var attempts = 0
        val controller = controller(connector, FakeClient()) {
            attempts += 1
            false
        }

        submitHomeWifi(controller, password = "customer-secret-password")
        advanceUntilIdle()

        assertTrue(attempts > 3)
        assertTrue(testScheduler.currentTime in 45_000L..60_000L)
        assertEquals(AddGolfCamStep.REDISCOVERY_TIMEOUT, controller.state.value.step)
        assertEquals(REDISCOVERY_TIMEOUT_MESSAGE, controller.state.value.message)
        assertFalse(controller.state.value.toString().contains("customer-secret-password"))
        assertFalse(controller.state.value.message.orEmpty().contains("wrong password", ignoreCase = true))
    }

    @Test
    fun retryDiscoveryDoesNotResendCredentials() = runTest {
        val connector = FakeConnector()
        val client = FakeClient()
        var discoverable = false
        val controller = controller(connector, client) { discoverable }

        submitHomeWifi(controller)
        advanceUntilIdle()
        assertEquals(AddGolfCamStep.REDISCOVERY_TIMEOUT, controller.state.value.step)

        discoverable = true
        controller.retryDiscovery()
        advanceUntilIdle()

        assertEquals(1, client.submitCount)
        assertEquals(AddGolfCamStep.CAMERA_COMPLETE, controller.state.value.step)
    }

    @Test
    fun retrySetupRemainsAvailableAfterRediscoveryTimeout() = runTest {
        val connector = FakeConnector()
        val client = FakeClient()
        val controller = controller(connector, client) { false }

        submitHomeWifi(controller)
        advanceUntilIdle()
        controller.retrySetup()
        advanceUntilIdle()

        assertEquals(1, client.submitCount)
        assertTrue(connector.setupScanCount > 0)
        assertEquals(AddGolfCamStep.CHOOSE_CAMERA, controller.state.value.step)
    }

    @Test
    fun provisioningApiFailuresRemainDistinctFromRediscoveryTimeout() = runTest {
        listOf(400, 409).forEach { statusCode ->
            val connector = FakeConnector()
            val client = FakeClient(submitError = IOException("Provisioning HTTP $statusCode"))
            val controller = controller(connector, client) { error("Rediscovery must not run") }

            submitHomeWifi(controller)
            runCurrent()

            assertEquals(AddGolfCamStep.ERROR, controller.state.value.step)
            assertEquals("Provisioning HTTP $statusCode", controller.state.value.message)
            assertNotEquals(REDISCOVERY_TIMEOUT_MESSAGE, controller.state.value.message)
            assertEquals(0, connector.releaseCount)
        }
    }

    private fun TestScope.controller(
        connector: FakeConnector,
        client: FakeClient,
        rediscover: suspend () -> Boolean
    ) = AddGolfCamController(
        scope = this,
        connector = connector,
        client = client,
        setupCredential = requireNotNull(
            SetupNetworkCredential.forDevelopmentBuild(true, "test-setup-credential")
        ),
        rediscover = { if (rediscover()) discoveredCamera() else null }
    )

    private fun discoveredCamera() = DiscoveredRestCamera(
        role = null,
        baseUrl = "http://192.168.1.42:8080",
        hostname = "golfcam",
        healthy = true,
        ready = true,
        deviceId = "GC-A001",
        hardwareRevision = "test",
        setupSsid = "GolfCam-Setup-A001"
    )

    private fun submitHomeWifi(
        controller: AddGolfCamController,
        password: String = "customer-password"
    ) {
        controller.selectWifi(ProvisioningNetwork("Home Wi-Fi", 80, "WPA2"))
        controller.setWifiPassword(password)
        controller.submit()
    }

    private class FakeConnector : SetupWifiConnector {
        var boundToSetup = true
        var normalNetworkWaited = false
        var releaseCount = 0
        var setupScanCount = 0

        override suspend fun setupSsids(): List<String> {
            setupScanCount += 1
            return listOf("GolfCam-Setup-A001")
        }

        override suspend fun connect(ssid: String, credential: SetupNetworkCredential) {
            boundToSetup = true
        }

        override suspend fun awaitNormalNetwork(timeoutMillis: Long): Boolean {
            assertFalse("Normal network wait began before setup Wi-Fi release", boundToSetup)
            normalNetworkWaited = true
            return true
        }

        override fun release() {
            boundToSetup = false
            releaseCount += 1
        }
    }

    private class FakeClient(
        private val submitError: Throwable? = null
    ) : ProvisioningClient {
        var submitCount = 0

        override suspend fun status() = ProvisioningStatus(
            deviceId = "GC-A001",
            hardwareRevision = "prototype-pizero-w",
            setupSsid = "GolfCam-Setup-A001",
            state = "setup",
            setupActive = true
        )

        override suspend fun networks(): List<ProvisioningNetwork> = emptyList()

        override suspend fun submit(ssid: String, password: String): ProvisionWifiResponse {
            submitCount += 1
            submitError?.let { throw it }
            return ProvisionWifiResponse(accepted = true, deviceId = "GC-A001", state = "connecting")
        }
    }
}
