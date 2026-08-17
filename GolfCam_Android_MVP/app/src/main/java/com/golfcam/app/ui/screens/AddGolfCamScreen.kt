package com.golfcam.app.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.golfcam.app.data.GolfCamLogger
import com.golfcam.app.data.CameraLogger
import com.golfcam.app.data.GolfCamPairing
import com.golfcam.app.data.GolfCamPairingQr
import com.golfcam.app.data.ProvisioningClient
import com.golfcam.app.data.ProvisioningNetwork
import com.golfcam.app.data.ProvisioningStatus
import com.golfcam.app.data.SetupWifiConnector
import com.golfcam.app.data.SetupNetworkCredential
import com.golfcam.app.data.DiscoveredRestCamera
import com.golfcam.app.data.deviceIdForSetupSsid
import com.golfcam.app.data.settings.GolfCamSystemMember
import com.golfcam.app.data.settings.GolfCamSystemMembership
import com.golfcam.app.domain.CameraRole
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

enum class AddGolfCamStep {
    INTRO, FINDING_CAMERA, CHOOSE_CAMERA, PAIRING_REQUIRED, CONNECTING_CAMERA,
    CHOOSE_WIFI, ENTER_SSID, ENTER_PASSWORD, SENDING, TRANSITIONING, REDISCOVERING,
    REDISCOVERY_TIMEOUT, CAMERA_COMPLETE, ASSIGN_ROLES, VERIFY_SYSTEM,
    SYSTEM_COMPLETE, SYSTEM_CONFIGURED, ERROR
}

enum class AddGolfCamRetry { SETUP, ROLES, VERIFY }

internal const val PROVISIONING_TRANSITION_MESSAGE = "Connecting GolfCam to your Wi-Fi…"
internal const val REDISCOVERY_TIMEOUT_MESSAGE =
    "GolfCam was given your Wi-Fi details, but the app could not find it on the network yet."
internal const val SETUP_AP_TEARDOWN_DELAY_MS = 4_000L
internal const val NORMAL_NETWORK_WAIT_MS = 10_000L
internal const val REDISCOVERY_WINDOW_MS = 52_000L
internal val REDISCOVERY_BACKOFF_MS = longArrayOf(4_000L, 6_000L, 8_000L, 10_000L)

data class AddGolfCamState(
    val step: AddGolfCamStep = AddGolfCamStep.INTRO,
    val cameraNumber: Int = 1,
    val cameraTotal: Int = 2,
    val membership: GolfCamSystemMembership = GolfCamSystemMembership(),
    val pendingMembership: GolfCamSystemMembership = membership,
    val setupSsids: List<String> = emptyList(),
    val selectedSetupSsid: String? = null,
    val provisionedDeviceId: String? = null,
    val device: ProvisioningStatus? = null,
    val networks: List<ProvisioningNetwork> = emptyList(),
    val selectedWifi: ProvisioningNetwork? = null,
    val manualSsid: String = "",
    val manualNetworkOpen: Boolean = false,
    val wifiPassword: String = "",
    val isReprovision: Boolean = false,
    val message: String? = null,
    val errorRetry: AddGolfCamRetry = AddGolfCamRetry.SETUP
)

class AddGolfCamController(
    private val scope: CoroutineScope,
    private val connector: SetupWifiConnector,
    private val client: ProvisioningClient,
    private val setupCredential: SetupNetworkCredential?,
    initialMembership: GolfCamSystemMembership = GolfCamSystemMembership(),
    private val persistMembership: suspend (GolfCamSystemMembership) -> Unit = {},
    private val updateRole: suspend (GolfCamSystemMember, CameraRole) -> Boolean = { _, _ -> true },
    private val verifySystem: suspend (GolfCamSystemMembership) -> GolfCamSystemMembership? = { it },
    private val reprovisionDeviceId: String? = null,
    private val logger: CameraLogger = GolfCamLogger,
    private val rediscover: suspend (String) -> DiscoveredRestCamera?
) {
    private val _state = MutableStateFlow(
        if (reprovisionDeviceId == null) initialState(initialMembership)
        else AddGolfCamState(
            step = AddGolfCamStep.INTRO,
            cameraNumber = 1,
            cameraTotal = 1,
            membership = initialMembership,
            pendingMembership = initialMembership,
            isReprovision = true,
            message = "Looking for the selected GolfCam setup network."
        )
    )
    val state = _state.asStateFlow()
    private var pendingPairing: GolfCamPairing? = null

    fun setWifiPassword(value: String) = _state.update { it.copy(wifiPassword = value) }
    fun openManualSsid() = _state.update { it.copy(step = AddGolfCamStep.ENTER_SSID, manualSsid = "", message = null) }
    fun setManualSsid(value: String) = _state.update { it.copy(manualSsid = value) }
    fun setManualNetworkOpen(value: Boolean) = _state.update { it.copy(manualNetworkOpen = value) }
    fun continueManualSsid() {
        val state = _state.value
        selectWifi(manualProvisioningNetwork(state.manualSsid, state.manualNetworkOpen))
    }

    fun findCameras() = launchAction(AddGolfCamStep.FINDING_CAMERA) {
        val savedDeviceIds = _state.value.membership.members.map { it.deviceId }.toSet()
        val ssids = connector.setupSsids().filter { ssid ->
            val deviceId = deviceIdForSetupSsid(ssid)
            deviceId != null && (deviceId !in savedDeviceIds || deviceId == reprovisionDeviceId)
        }
        _state.update {
            it.copy(
                step = if (ssids.isEmpty()) AddGolfCamStep.ERROR else AddGolfCamStep.CHOOSE_CAMERA,
                setupSsids = ssids,
                message = if (ssids.isEmpty()) "No GolfCam setup network was found. Keep the camera powered on and try again." else null
            )
        }
    }

    fun acceptPairingCode(raw: String) {
        try {
            val pairing = GolfCamPairingQr.parse(raw)
            val selectedSsid = _state.value.selectedSetupSsid
            if (selectedSsid != null) {
                check(pairing.setupSsid == selectedSsid) {
                    "The scanned QR does not belong to the selected GolfCam."
                }
            }
            logger.debug(
                "Pairing code accepted: deviceId=${pairing.deviceId} setupSsid=${pairing.setupSsid}"
            )
            pendingPairing = pairing
            logger.debug("Selecting setup camera from pairing: ${pairing.setupSsid}")
            selectCamera(pairing.setupSsid)
        } catch (error: IllegalArgumentException) {
            pendingPairing = null
            _state.update {
                it.copy(step = AddGolfCamStep.ERROR, message = error.message, wifiPassword = "")
            }
        }
    }

    fun pairingScanFailed(message: String) {
        pendingPairing = null
        _state.update {
            it.copy(step = AddGolfCamStep.ERROR, message = message, wifiPassword = "")
        }
    }

    fun selectCamera(ssid: String) = launchAction(AddGolfCamStep.CONNECTING_CAMERA) {
        val pairing = pendingPairing
        val credential = pairing?.credential ?: setupCredential
        if (credential == null) {
            _state.update {
                it.copy(
                    step = AddGolfCamStep.PAIRING_REQUIRED,
                    selectedSetupSsid = ssid,
                    message = "Scan this GolfCam's QR to connect securely."
                )
            }
            return@launchAction
        }
        if (pairing != null) {
            check(ssid == pairing.setupSsid) { "The selected setup network does not match the scanned GolfCam." }
        }
        logger.debug(
            "GolfCam setup credential source: ${if (pairing != null) "pairing" else "development"}; ssid=$ssid"
        )
        connector.connect(ssid, credential)
        // WifiNetworkSpecifier now owns the credential; do not retain it in onboarding state.
        pendingPairing = null
        val status = client.status()
        logger.debug(
            "Provisioning status parsed: deviceId=${status.deviceId} state=${status.state} " +
                "setupActive=${status.setupActive} setupSsid=${status.setupSsid} role=${status.role}"
        )
        require(
            status.deviceId !in _state.value.membership.members.map { it.deviceId } ||
                status.deviceId == reprovisionDeviceId
        ) {
            "${status.deviceId} is already part of this GolfCam system."
        }
        if (pairing != null) {
            check(status.deviceId == pairing.deviceId) {
                "The connected camera does not match the scanned GolfCam."
            }
            check(status.setupSsid == pairing.setupSsid && ssid == status.setupSsid) {
                "The connected setup network does not match the scanned GolfCam."
            }
        }
        if (reprovisionDeviceId != null) {
            check(status.deviceId == reprovisionDeviceId) {
                "The scanned QR does not belong to the selected system camera."
            }
            check(status.setupSsid == ssid) {
                "The connected setup network does not belong to the selected system camera."
            }
        }
        check(status.setupActive) { "The selected camera is not in setup mode." }
        val networks = client.networks()
        _state.update {
            it.copy(
                step = AddGolfCamStep.CHOOSE_WIFI,
                selectedSetupSsid = ssid,
                device = status,
                networks = networks,
                message = status.error
            )
        }
    }

    fun selectWifi(network: ProvisioningNetwork) {
        _state.update { it.copy(step = AddGolfCamStep.ENTER_PASSWORD, selectedWifi = network, wifiPassword = "", message = null) }
    }

    fun submit() = launchAction(AddGolfCamStep.SENDING) {
        val state = _state.value
        val network = checkNotNull(state.selectedWifi)
        if (network.security != "Open") require(state.wifiPassword.length in 8..63) {
            "Enter the Wi-Fi password (8 to 63 characters)."
        }
        val result = client.submit(network.ssid, state.wifiPassword)
        check(result.accepted) { result.error ?: "The camera rejected the Wi-Fi details." }
        val expectedDeviceId = result.deviceId ?: state.device?.deviceId
        check(!expectedDeviceId.isNullOrBlank()) { "The camera did not return its device identity." }
        _state.update {
            it.copy(
                step = AddGolfCamStep.TRANSITIONING,
                wifiPassword = "",
                provisionedDeviceId = expectedDeviceId,
                message = PROVISIONING_TRANSITION_MESSAGE
            )
        }
        // The accepted response is sent before the Pi tears down its AP. Give that response a
        // brief head start, then unbind before any discovery so REST traffic uses home Wi-Fi.
        delay(SETUP_AP_TEARDOWN_DELAY_MS)
        connector.release()
        rediscoverUntilFound(expectedDeviceId)
    }

    fun retryDiscovery() = launchAction(AddGolfCamStep.REDISCOVERING) {
        // Idempotently guarantee that retries also run on Android's normal/default network.
        connector.release()
        rediscoverUntilFound(checkNotNull(_state.value.provisionedDeviceId))
    }

    fun retrySetup() {
        connector.release()
        pendingPairing = null
        _state.update {
            if (it.isReprovision) AddGolfCamState(
                step = AddGolfCamStep.INTRO,
                cameraNumber = 1,
                cameraTotal = 1,
                membership = it.membership,
                pendingMembership = it.membership,
                isReprovision = true,
                message = "Scan the QR on the selected GolfCam to try again."
            ) else initialState(it.membership)
        }
        findCameras()
    }

    fun continueOnboarding() {
        val membership = _state.value.membership
        _state.value = if (membership.members.size == 1) {
            initialState(membership).copy(step = AddGolfCamStep.INTRO, cameraNumber = 2)
        } else {
            _state.value.copy(
                step = AddGolfCamStep.ASSIGN_ROLES,
                pendingMembership = membership,
                message = null
            )
        }
        if (_state.value.step == AddGolfCamStep.INTRO) findCameras()
    }

    fun assignFaceOn(deviceId: String) {
        _state.update { state ->
            state.copy(pendingMembership = state.membership.assign(deviceId), message = null)
        }
    }

    fun saveRoles() = launchAction(AddGolfCamStep.VERIFY_SYSTEM) {
        val assigned = _state.value.pendingMembership
        require(assigned.hasValidRoles) { "Assign one Face-On and one Down-the-Line camera." }
        _state.update { it.copy(errorRetry = AddGolfCamRetry.ROLES) }
        assigned.members.forEach { member ->
            check(updateRole(member, checkNotNull(member.role))) {
                "${member.deviceId} did not accept its role assignment."
            }
        }
        persistMembership(assigned)
        _state.update { it.copy(membership = assigned, errorRetry = AddGolfCamRetry.VERIFY) }
        verifyAssignedSystem(assigned)
    }

    fun retryVerification() = launchAction(AddGolfCamStep.VERIFY_SYSTEM) {
        _state.update { it.copy(errorRetry = AddGolfCamRetry.VERIFY) }
        verifyAssignedSystem(_state.value.membership)
    }

    fun resume() {
        val membership = _state.value.membership
        if (membership.hasValidRoles && _state.value.step != AddGolfCamStep.SYSTEM_CONFIGURED) {
            retryVerification()
        }
    }

    fun close() {
        pendingPairing = null
        connector.release()
    }

    private suspend fun rediscoverUntilFound(expectedDeviceId: String) {
        _state.update {
            it.copy(
                step = AddGolfCamStep.REDISCOVERING,
                wifiPassword = "",
                message = "Finding ${it.device?.deviceId ?: "GolfCam"} on your Wi-Fi…"
            )
        }
        val found = withTimeoutOrNull(REDISCOVERY_WINDOW_MS) {
            connector.awaitNormalNetwork(NORMAL_NETWORK_WAIT_MS)
            var failedAttempts = 0
            while (true) {
                val discovered = try {
                    rediscover(expectedDeviceId)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Throwable) {
                    null
                }
                if (discovered != null) return@withTimeoutOrNull discovered
                val delayMs = REDISCOVERY_BACKOFF_MS[
                    failedAttempts.coerceAtMost(REDISCOVERY_BACKOFF_MS.lastIndex)
                ]
                failedAttempts += 1
                delay(delayMs)
            }
            @Suppress("UNREACHABLE_CODE")
            null
        }

        if (found == null) {
            _state.update {
                it.copy(
                    step = AddGolfCamStep.REDISCOVERY_TIMEOUT,
                    message = REDISCOVERY_TIMEOUT_MESSAGE
                )
            }
            return
        }
        val membership = if (reprovisionDeviceId == null) {
            _state.value.membership.add(found)
        } else {
            _state.value.membership.refreshAddresses(mapOf(found.deviceId to found))
        }
        persistMembership(membership)
        _state.update {
            it.copy(
                step = AddGolfCamStep.CAMERA_COMPLETE,
                cameraNumber = if (reprovisionDeviceId == null) membership.members.size else 1,
                membership = membership,
                pendingMembership = membership,
                message = if (reprovisionDeviceId == null) {
                    "${found.deviceId} connected"
                } else {
                    "${found.deviceId} Wi-Fi updated. Its camera role was preserved."
                }
            )
        }
    }

    private suspend fun verifyAssignedSystem(membership: GolfCamSystemMembership) {
        val verified = verifySystem(membership)
        check(verified != null && verified.hasValidRoles) {
            "Both assigned GolfCam cameras could not be verified online yet."
        }
        persistMembership(verified)
        _state.update { state ->
            state.copy(
                step = AddGolfCamStep.SYSTEM_COMPLETE,
                membership = verified,
                pendingMembership = verified,
                message = "GolfCam system ready"
            )
        }
    }

    private fun launchAction(step: AddGolfCamStep, action: suspend () -> Unit) {
        scope.launch {
            _state.update { it.copy(step = step, message = null) }
            try {
                action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                _state.update { it.copy(step = AddGolfCamStep.ERROR, wifiPassword = "", message = error.message ?: "GolfCam setup failed.") }
            }
        }
    }

    private companion object {
        fun initialState(membership: GolfCamSystemMembership): AddGolfCamState {
            val count = membership.members.size
            val step = when {
                membership.hasValidRoles -> AddGolfCamStep.SYSTEM_CONFIGURED
                count == 2 -> AddGolfCamStep.ASSIGN_ROLES
                count == 1 -> AddGolfCamStep.CAMERA_COMPLETE
                else -> AddGolfCamStep.INTRO
            }
            return AddGolfCamState(
                step = step,
                cameraNumber = (count + 1).coerceAtMost(2),
                membership = membership,
                pendingMembership = membership,
                message = cameraOneResumeMessage(membership)
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddGolfCamScreen(
    state: AddGolfCamState,
    onBack: () -> Unit,
    onFind: () -> Unit,
    onScan: () -> Unit,
    onSelectCamera: (String) -> Unit,
    onSelectWifi: (ProvisioningNetwork) -> Unit,
    onOpenManualSsid: () -> Unit,
    onManualSsidChange: (String) -> Unit,
    onManualNetworkOpenChange: (Boolean) -> Unit,
    onContinueManualSsid: () -> Unit,
    onWifiPasswordChange: (String) -> Unit,
    onSubmit: () -> Unit,
    onRetryDiscovery: () -> Unit,
    onRetrySetup: () -> Unit,
    onContinueOnboarding: () -> Unit,
    onAssignFaceOn: (String) -> Unit,
    onSaveRoles: () -> Unit,
    onRetryRoles: () -> Unit,
    onRetryVerification: () -> Unit,
    onOpenAlignment: () -> Unit,
    onManageCamera: (String) -> Unit,
    onReplaceCamera: () -> Unit,
    onResetOnboarding: () -> Unit,
    debugToolsEnabled: Boolean,
    onDone: () -> Unit
) {
    var confirmDebugReset by remember { mutableStateOf(false) }
    if (confirmDebugReset) {
        AlertDialog(
            onDismissRequest = { confirmDebugReset = false },
            title = { Text("Reset GolfCam onboarding data?") },
            text = {
                Text("This only resets the Android app's saved GolfCam setup. The physical cameras are not reset.")
            },
            confirmButton = {
                Button(onClick = { confirmDebugReset = false; onResetOnboarding() }) {
                    Text("Reset Android data")
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDebugReset = false }) { Text("Cancel") }
            }
        )
    }
    BackHandler(onBack = onBack)
    Scaffold(topBar = {
        TopAppBar(
            title = { Text("Add GolfCam System") },
            navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } }
        )
    }) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            if (state.step != AddGolfCamStep.SYSTEM_CONFIGURED) {
                Text("Camera ${state.cameraNumber} of ${state.cameraTotal}", style = MaterialTheme.typography.labelLarge)
            }
            when (state.step) {
                AddGolfCamStep.INTRO -> {
                    Text(
                        if (state.isReprovision) "Change GolfCam Wi-Fi" else "Set up Camera ${state.cameraNumber}",
                        style = MaterialTheme.typography.headlineMedium
                    )
                    Text("Power on the GolfCam you want to add next.")
                    Text("If it cannot join a saved Wi-Fi network, it creates a temporary GolfCam-Setup network automatically.")
                    Button(onClick = onFind) {
                        Icon(Icons.Default.Wifi, null); Spacer(Modifier.width(8.dp)); Text("Search for GolfCam cameras")
                    }
                    Text(
                        "The app first looks for nearby GolfCam-Setup networks.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    OutlinedButton(onClick = onScan) {
                        Icon(Icons.Default.QrCodeScanner, null); Spacer(Modifier.width(8.dp)); Text("Scan QR instead")
                    }
                }
                AddGolfCamStep.CHOOSE_CAMERA -> {
                    Text("Visible GolfCam cameras", style = MaterialTheme.typography.headlineMedium)
                    state.setupSsids.forEach { ssid -> ElevatedCard(Modifier.fillMaxWidth().clickable { onSelectCamera(ssid) }) { Text(ssid, Modifier.padding(20.dp)) } }
                    OutlinedButton(onClick = onFind) { Text("Scan again") }
                    TextButton(onClick = onScan) { Text("Scan QR instead") }
                }
                AddGolfCamStep.PAIRING_REQUIRED -> {
                    Text("Secure pairing required", style = MaterialTheme.typography.headlineMedium)
                    Text(state.message.orEmpty())
                    Button(onClick = onScan) {
                        Icon(Icons.Default.QrCodeScanner, null)
                        Spacer(Modifier.width(8.dp))
                        Text("Scan QR")
                    }
                    TextButton(onClick = onFind) { Text("Scan setup networks again") }
                }
                AddGolfCamStep.CHOOSE_WIFI -> {
                    Text("Choose Wi-Fi", style = MaterialTheme.typography.headlineMedium)
                    Text("${state.device?.deviceId.orEmpty()} is ready. Select the network it should use.")
                    Text(
                        "This list was captured before the GolfCam setup network started and may be incomplete.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    OutlinedButton(onClick = onOpenManualSsid) { Text("Enter Wi-Fi name manually") }
                    LazyColumn(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(state.networks, key = { it.ssid }) { network ->
                            ElevatedCard(Modifier.fillMaxWidth().clickable { onSelectWifi(network) }) {
                                Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Column { Text(network.ssid); Text(network.security, style = MaterialTheme.typography.bodySmall) }
                                    Text("${network.signal}%")
                                }
                            }
                        }
                    }
                }
                AddGolfCamStep.ENTER_SSID -> {
                    Text("Enter Wi-Fi network", style = MaterialTheme.typography.headlineMedium)
                    Text("Enter the network name exactly, including capitalization.")
                    OutlinedTextField(
                        value = state.manualSsid,
                        onValueChange = onManualSsidChange,
                        label = { Text("Wi-Fi name (SSID)") },
                        singleLine = true
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Switch(checked = state.manualNetworkOpen, onCheckedChange = onManualNetworkOpenChange)
                        Text("Open network (no password)")
                    }
                    Button(
                        onClick = onContinueManualSsid,
                        enabled = state.manualSsid.isNotBlank() && state.manualSsid.toByteArray().size <= 32
                    ) { Text("Continue") }
                }
                AddGolfCamStep.ENTER_PASSWORD -> {
                    Text("Connect to ${state.selectedWifi?.ssid}", style = MaterialTheme.typography.headlineMedium)
                    if (state.selectedWifi?.security != "Open") {
                        OutlinedTextField(
                            value = state.wifiPassword,
                            onValueChange = onWifiPasswordChange,
                            label = { Text("Wi-Fi password") },
                            visualTransformation = PasswordVisualTransformation(),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                            singleLine = true
                        )
                    }
                    Button(onClick = onSubmit) { Text("Connect GolfCam") }
                }
                AddGolfCamStep.CAMERA_COMPLETE -> {
                    if (!state.isReprovision && state.membership.members.size == 1) {
                        Text("Camera 1 already configured", style = MaterialTheme.typography.headlineMedium)
                        Text(state.membership.camera1?.deviceId.orEmpty())
                        Text("Now setting up Camera 2 of 2", style = MaterialTheme.typography.titleMedium)
                    } else {
                        Text(
                            if (state.isReprovision) "GolfCam Wi-Fi updated" else "Camera ${state.membership.members.size} complete",
                            style = MaterialTheme.typography.headlineMedium
                        )
                        Text(state.message.orEmpty())
                    }
                    Button(onClick = if (state.isReprovision) onDone else onContinueOnboarding) {
                        Text(if (state.isReprovision) "Done" else if (state.membership.members.size == 1) "Set up Camera 2" else "Assign roles")
                    }
                }
                AddGolfCamStep.ASSIGN_ROLES -> {
                    Text("Assign camera roles", style = MaterialTheme.typography.headlineMedium)
                    Text("Choose the Face-On camera. The other camera becomes Down-the-Line.")
                    state.membership.members.forEach { member ->
                        val selected = state.pendingMembership.members
                            .firstOrNull { it.deviceId == member.deviceId }?.role == CameraRole.FACE
                        ElevatedCard(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(16.dp)) {
                                Text(member.deviceId)
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    FilterChip(
                                        selected = selected,
                                        onClick = { onAssignFaceOn(member.deviceId) },
                                        label = { Text("Face-On") }
                                    )
                                    FilterChip(
                                        selected = !selected && state.pendingMembership.hasValidRoles,
                                        onClick = {
                                            val other = state.membership.members
                                                .first { it.deviceId != member.deviceId }
                                            onAssignFaceOn(other.deviceId)
                                        },
                                        label = { Text("Down-the-Line") }
                                    )
                                }
                            }
                        }
                    }
                    Button(onClick = onSaveRoles, enabled = state.pendingMembership.hasValidRoles) {
                        Text("Save roles")
                    }
                }
                AddGolfCamStep.SYSTEM_COMPLETE -> {
                    Text("GolfCam system ready", style = MaterialTheme.typography.headlineMedium)
                    CameraRole.entries.forEach { role ->
                        val member = state.membership.members.first { it.role == role }
                        Text("${role.title}\n${member.deviceId}\nConnected")
                    }
                    Button(onClick = onOpenAlignment) { Text("Open Camera Alignment") }
                    OutlinedButton(onClick = onDone) { Text("Finish / Go to Camera screen") }
                }
                AddGolfCamStep.SYSTEM_CONFIGURED -> {
                    Text("GolfCam system already configured", style = MaterialTheme.typography.headlineMedium)
                    val cameras = savedCameraPresentations(state.membership, emptyMap())
                    state.membership.members.forEachIndexed { index, member ->
                        ElevatedCard(Modifier.fillMaxWidth()) {
                            Column(
                                Modifier.fillMaxWidth().padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(cameras[index].roleLabel)
                                Text(member.deviceId)
                                Button(onClick = { onManageCamera(member.deviceId) }) {
                                    Text("Manage Camera ${index + 1}")
                                }
                            }
                        }
                    }
                    OutlinedButton(onClick = onReplaceCamera) { Text("Replace a camera") }
                    if (developerToolsVisible(debugToolsEnabled)) {
                        TextButton(onClick = { confirmDebugReset = true }) {
                            Text("Reset onboarding state (DEBUG ONLY)")
                        }
                    }
                }
                AddGolfCamStep.ERROR -> {
                    Text("Setup needs attention", style = MaterialTheme.typography.headlineMedium)
                    Text(state.message.orEmpty(), color = MaterialTheme.colorScheme.error)
                    when (state.errorRetry) {
                        AddGolfCamRetry.SETUP -> {
                            Button(onClick = onRetrySetup) { Text("Retry setup search") }
                            TextButton(onClick = onScan) { Text("Scan QR instead") }
                        }
                        AddGolfCamRetry.ROLES -> Button(onClick = onRetryRoles) { Text("Retry role assignment") }
                        AddGolfCamRetry.VERIFY -> Button(onClick = onRetryVerification) { Text("Retry verification") }
                    }
                }
                AddGolfCamStep.REDISCOVERY_TIMEOUT -> {
                    Text("GolfCam is still connecting", style = MaterialTheme.typography.headlineMedium)
                    Text(state.message.orEmpty())
                    Button(onClick = onRetryDiscovery) { Text("Retry discovery") }
                    OutlinedButton(onClick = onRetrySetup) { Text("Retry setup") }
                }
                else -> {
                    CircularProgressIndicator()
                    Text(state.message ?: when (state.step) {
                        AddGolfCamStep.FINDING_CAMERA -> "Looking for GolfCam setup networks…"
                        AddGolfCamStep.CONNECTING_CAMERA -> "Connecting to the GolfCam…"
                        AddGolfCamStep.SENDING -> "Sending Wi-Fi details securely to the camera…"
                        AddGolfCamStep.TRANSITIONING -> PROVISIONING_TRANSITION_MESSAGE
                        AddGolfCamStep.REDISCOVERING -> "Returning to your Wi-Fi and finding the camera…"
                        AddGolfCamStep.VERIFY_SYSTEM -> "Verifying both GolfCam cameras…"
                        else -> "Working…"
                    })
                }
            }
        }
    }
}

internal fun manualProvisioningNetwork(ssid: String, open: Boolean): ProvisioningNetwork {
    val normalized = ssid.trim()
    require(normalized.isNotEmpty() && normalized.toByteArray().size <= 32 && '\u0000' !in normalized) {
        "Wi-Fi name must contain 1 to 32 bytes."
    }
    return ProvisioningNetwork(
        ssid = normalized,
        signal = 0,
        security = if (open) "Open" else "WPA2",
    )
}
