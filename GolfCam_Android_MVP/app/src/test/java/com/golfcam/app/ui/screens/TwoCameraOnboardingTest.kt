package com.golfcam.app.ui.screens

import com.golfcam.app.data.DiscoveredRestCamera
import com.golfcam.app.data.ProvisionWifiResponse
import com.golfcam.app.data.ProvisioningClient
import com.golfcam.app.data.ProvisioningNetwork
import com.golfcam.app.data.ProvisioningStatus
import com.golfcam.app.data.SetupNetworkCredential
import com.golfcam.app.data.SetupWifiConnector
import com.golfcam.app.data.settings.GolfCamSystemMember
import com.golfcam.app.data.settings.GolfCamSystemMembership
import com.golfcam.app.domain.CameraRole
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class TwoCameraOnboardingTest {
    @Test
    fun twoCameraHappyPathPersistsFirstCameraBeforeSecondAndAssignsRoles() = runTest {
        val client = MutableProvisioningClient("GC-X101")
        val persisted = mutableListOf<GolfCamSystemMembership>()
        val roleUpdates = mutableListOf<Pair<String, CameraRole>>()
        val controller = controller(
            client = client,
            persist = { persisted += it },
            roleUpdate = { member, role -> roleUpdates += member.deviceId to role; true },
            verify = { it }
        )

        provisionCurrentCamera(controller, client)
        assertEquals(AddGolfCamStep.CAMERA_COMPLETE, controller.state.value.step)
        assertEquals(listOf("GC-X101"), persisted.last().members.map { it.deviceId })

        controller.continueOnboarding()
        client.deviceId = "GC-X202"
        provisionCurrentCamera(controller, client)
        assertEquals(2, controller.state.value.membership.members.size)

        controller.continueOnboarding()
        controller.assignFaceOn("GC-X202")
        controller.saveRoles()
        advanceUntilIdle()

        assertEquals(AddGolfCamStep.SYSTEM_COMPLETE, controller.state.value.step)
        assertEquals("GolfCam system ready", controller.state.value.message)
        assertEquals(
            setOf("GC-X101" to CameraRole.DTL, "GC-X202" to CameraRole.FACE),
            roleUpdates.toSet()
        )
        assertTrue(persisted.last().hasValidRoles)
        assertFalse(persisted.joinToString().contains("customer-password"))
    }

    @Test
    fun duplicateDeviceIdIsRejectedBeforeHomeWifiIsResent() = runTest {
        val existing = GolfCamSystemMembership().add(camera("GC-X101"))
        val client = MutableProvisioningClient("GC-X101")
        val controller = controller(client, initial = existing)

        controller.selectCamera("GolfCam-Setup-X101")
        runCurrent()

        assertEquals(AddGolfCamStep.ERROR, controller.state.value.step)
        assertTrue(controller.state.value.message.orEmpty().contains("already part"))
        assertEquals(0, client.submitCount)
    }

    @Test
    fun cameraOneSetupSsidIsExcludedWhileAddingCameraTwo() = runTest {
        val existing = GolfCamSystemMembership().add(camera("GC-X101"))
        val client = MutableProvisioningClient("GC-X202")
        val connector = FakeConnector(
            listOf("GolfCam-Setup-X101", "GolfCam-Setup-X202")
        )
        val controller = controller(client, initial = existing, connector = connector)

        controller.findCameras()
        advanceUntilIdle()

        assertEquals(listOf("GolfCam-Setup-X202"), controller.state.value.setupSsids)
        assertTrue(connector.connectedSsids.isEmpty())
        controller.selectCamera("GolfCam-Setup-X202")
        advanceUntilIdle()
        assertEquals(listOf("GolfCam-Setup-X202"), connector.connectedSsids)
        assertEquals(AddGolfCamStep.CHOOSE_WIFI, controller.state.value.step)
    }

    @Test
    fun interruptedSetupResumesAfterPersistedCameraOne() = runTest {
        val existing = GolfCamSystemMembership().add(camera("GC-X101"))

        val controller = controller(MutableProvisioningClient("GC-X202"), initial = existing)

        assertEquals(AddGolfCamStep.CAMERA_COMPLETE, controller.state.value.step)
        assertEquals(2, controller.state.value.cameraNumber)
        assertEquals("GC-X101", controller.state.value.membership.camera1?.deviceId)
        assertEquals(
            "Camera 1 already configured\nGC-X101\n\nNow setting up Camera 2 of 2",
            controller.state.value.message
        )
    }

    @Test
    fun fullyConfiguredSystemOpensManagementSummaryInsteadOfOnboarding() = runTest {
        val configured = pair().assign("GC-X101")
        val controller = controller(MutableProvisioningClient("GC-X202"), initial = configured)

        controller.resume()
        runCurrent()

        assertEquals(AddGolfCamStep.SYSTEM_CONFIGURED, controller.state.value.step)
        assertEquals(2, controller.state.value.membership.members.size)
    }

    @Test
    fun emptyAndroidMembershipStartsAgainAtCameraOne() = runTest {
        val controller = controller(
            MutableProvisioningClient("GC-X101"),
            initial = GolfCamSystemMembership()
        )

        assertEquals(AddGolfCamStep.INTRO, controller.state.value.step)
        assertEquals(1, controller.state.value.cameraNumber)
        assertEquals(2, controller.state.value.cameraTotal)
    }

    @Test
    fun onePiRoleFailureDoesNotMarkSystemComplete() = runTest {
        val pair = pair()
        val controller = controller(
            MutableProvisioningClient("GC-X202"),
            initial = pair,
            roleUpdate = { member, _ -> member.deviceId != "GC-X202" }
        )
        controller.assignFaceOn("GC-X101")

        controller.saveRoles()
        advanceUntilIdle()

        assertEquals(AddGolfCamStep.ERROR, controller.state.value.step)
        assertEquals(AddGolfCamRetry.ROLES, controller.state.value.errorRetry)
        assertFalse(controller.state.value.membership.hasValidRoles)
    }

    @Test
    fun systemCompletesOnlyWhenBothAssignedMembersVerifyOnline() = runTest {
        val controller = controller(
            MutableProvisioningClient("GC-X202"),
            initial = pair(),
            verify = { null }
        )
        controller.assignFaceOn("GC-X101")

        controller.saveRoles()
        advanceUntilIdle()

        assertEquals(AddGolfCamStep.ERROR, controller.state.value.step)
        assertEquals(AddGolfCamRetry.VERIFY, controller.state.value.errorRetry)
        assertTrue(controller.state.value.message.orEmpty().contains("verified online"))
    }

    private suspend fun TestScope.provisionCurrentCamera(
        controller: AddGolfCamController,
        client: MutableProvisioningClient
    ) {
        controller.selectCamera("GolfCam-Setup-${client.deviceId.removePrefix("GC-")}")
        runCurrent()
        controller.selectWifi(ProvisioningNetwork("Home", 90, "WPA2"))
        controller.setWifiPassword("customer-password")
        controller.submit()
        advanceUntilIdle()
    }

    private fun TestScope.controller(
        client: MutableProvisioningClient,
        initial: GolfCamSystemMembership = GolfCamSystemMembership(),
        connector: SetupWifiConnector = FakeConnector(),
        persist: suspend (GolfCamSystemMembership) -> Unit = {},
        roleUpdate: suspend (GolfCamSystemMember, CameraRole) -> Boolean = { _, _ -> true },
        verify: suspend (GolfCamSystemMembership) -> GolfCamSystemMembership? = { it }
    ) = AddGolfCamController(
        scope = this,
        connector = connector,
        client = client,
        setupCredential = requireNotNull(
            SetupNetworkCredential.forDevelopmentBuild(true, "test-setup-credential")
        ),
        initialMembership = initial,
        persistMembership = persist,
        updateRole = roleUpdate,
        verifySystem = verify,
        rediscover = { expected -> camera(expected) }
    )

    private fun pair() = GolfCamSystemMembership()
        .add(camera("GC-X101"))
        .add(camera("GC-X202"))

    private fun camera(deviceId: String) = DiscoveredRestCamera(
        role = null,
        baseUrl = "http://10.0.0.${if (deviceId.endsWith("1")) 11 else 12}:8080",
        hostname = "network-hint",
        healthy = true,
        ready = true,
        deviceId = deviceId,
        hardwareRevision = "test",
        setupSsid = "GolfCam-Setup-${deviceId.removePrefix("GC-")}"
    )

    private class FakeConnector(
        private val visibleSsids: List<String> = emptyList()
    ) : SetupWifiConnector {
        val connectedSsids = mutableListOf<String>()
        override suspend fun setupSsids() = visibleSsids
        override suspend fun connect(ssid: String, credential: SetupNetworkCredential) {
            connectedSsids += ssid
        }
        override suspend fun awaitNormalNetwork(timeoutMillis: Long) = true
        override fun release() = Unit
    }

    private class MutableProvisioningClient(var deviceId: String) : ProvisioningClient {
        var submitCount = 0

        override suspend fun status() = ProvisioningStatus(
            deviceId = deviceId,
            hardwareRevision = "test",
            setupSsid = "GolfCam-Setup-${deviceId.removePrefix("GC-")}",
            state = "setup",
            setupActive = true
        )

        override suspend fun networks() = listOf(ProvisioningNetwork("Home", 90, "WPA2"))

        override suspend fun submit(ssid: String, password: String): ProvisionWifiResponse {
            submitCount += 1
            return ProvisionWifiResponse(true, deviceId = deviceId, state = "connecting")
        }
    }
}
