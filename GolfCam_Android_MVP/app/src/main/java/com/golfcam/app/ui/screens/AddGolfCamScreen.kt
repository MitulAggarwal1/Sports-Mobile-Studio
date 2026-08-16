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
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.golfcam.app.data.ProvisioningClient
import com.golfcam.app.data.ProvisioningNetwork
import com.golfcam.app.data.ProvisioningStatus
import com.golfcam.app.data.SetupWifiConnector
import com.golfcam.app.data.SetupNetworkCredential
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

enum class AddGolfCamStep {
    INTRO, FINDING_CAMERA, CHOOSE_CAMERA, CONNECTING_CAMERA,
    CHOOSE_WIFI, ENTER_SSID, ENTER_PASSWORD, SENDING, TRANSITIONING, REDISCOVERING,
    REDISCOVERY_TIMEOUT, SUCCESS, ERROR
}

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
    val cameraTotal: Int = 1,
    val setupSsids: List<String> = emptyList(),
    val selectedSetupSsid: String? = null,
    val device: ProvisioningStatus? = null,
    val networks: List<ProvisioningNetwork> = emptyList(),
    val selectedWifi: ProvisioningNetwork? = null,
    val manualSsid: String = "",
    val manualNetworkOpen: Boolean = false,
    val wifiPassword: String = "",
    val message: String? = null
)

class AddGolfCamController(
    private val scope: CoroutineScope,
    private val connector: SetupWifiConnector,
    private val client: ProvisioningClient,
    private val setupCredential: SetupNetworkCredential,
    private val rediscover: suspend () -> Boolean
) {
    private val _state = MutableStateFlow(AddGolfCamState())
    val state = _state.asStateFlow()

    fun setWifiPassword(value: String) = _state.update { it.copy(wifiPassword = value) }
    fun openManualSsid() = _state.update { it.copy(step = AddGolfCamStep.ENTER_SSID, manualSsid = "", message = null) }
    fun setManualSsid(value: String) = _state.update { it.copy(manualSsid = value) }
    fun setManualNetworkOpen(value: Boolean) = _state.update { it.copy(manualNetworkOpen = value) }
    fun continueManualSsid() {
        val state = _state.value
        selectWifi(manualProvisioningNetwork(state.manualSsid, state.manualNetworkOpen))
    }

    fun findCameras() = launchAction(AddGolfCamStep.FINDING_CAMERA) {
        val ssids = connector.setupSsids()
        _state.update {
            it.copy(
                step = if (ssids.isEmpty()) AddGolfCamStep.ERROR else AddGolfCamStep.CHOOSE_CAMERA,
                setupSsids = ssids,
                message = if (ssids.isEmpty()) "No GolfCam setup network was found. Keep the camera powered on and try again." else null
            )
        }
        if (ssids.size == 1) selectCamera(ssids.single())
    }

    fun selectCamera(ssid: String) = launchAction(AddGolfCamStep.CONNECTING_CAMERA) {
        connector.connect(ssid, setupCredential)
        val status = client.status()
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
        _state.update {
            it.copy(
                step = AddGolfCamStep.TRANSITIONING,
                wifiPassword = "",
                message = PROVISIONING_TRANSITION_MESSAGE
            )
        }
        // The accepted response is sent before the Pi tears down its AP. Give that response a
        // brief head start, then unbind before any discovery so REST traffic uses home Wi-Fi.
        delay(SETUP_AP_TEARDOWN_DELAY_MS)
        connector.release()
        rediscoverUntilFound()
    }

    fun retryDiscovery() = launchAction(AddGolfCamStep.REDISCOVERING) {
        // Idempotently guarantee that retries also run on Android's normal/default network.
        connector.release()
        rediscoverUntilFound()
    }

    fun retrySetup() {
        connector.release()
        _state.update { AddGolfCamState() }
        findCameras()
    }

    fun close() = connector.release()

    private suspend fun rediscoverUntilFound() {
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
                    rediscover()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Throwable) {
                    false
                }
                if (discovered) return@withTimeoutOrNull true
                val delayMs = REDISCOVERY_BACKOFF_MS[
                    failedAttempts.coerceAtMost(REDISCOVERY_BACKOFF_MS.lastIndex)
                ]
                failedAttempts += 1
                delay(delayMs)
            }
            @Suppress("UNREACHABLE_CODE")
            false
        } ?: false

        _state.update {
            if (found) {
                it.copy(step = AddGolfCamStep.SUCCESS, message = "GolfCam connected")
            } else {
                it.copy(
                    step = AddGolfCamStep.REDISCOVERY_TIMEOUT,
                    message = REDISCOVERY_TIMEOUT_MESSAGE
                )
            }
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
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddGolfCamScreen(
    state: AddGolfCamState,
    onBack: () -> Unit,
    onFind: () -> Unit,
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
    onDone: () -> Unit
) {
    BackHandler(onBack = onBack)
    Scaffold(topBar = {
        TopAppBar(
            title = { Text("Add GolfCam") },
            navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } }
        )
    }) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Text("Camera ${state.cameraNumber} of ${state.cameraTotal}", style = MaterialTheme.typography.labelLarge)
            when (state.step) {
                AddGolfCamStep.INTRO -> {
                    Text("Power on your GolfCam", style = MaterialTheme.typography.headlineMedium)
                    Text("If it cannot join a saved Wi-Fi network, it creates a temporary GolfCam-Setup network automatically.")
                    Button(onClick = onFind) {
                        Icon(Icons.Default.Wifi, null); Spacer(Modifier.width(8.dp)); Text("Find GolfCam")
                    }
                }
                AddGolfCamStep.CHOOSE_CAMERA -> {
                    Text("Choose a GolfCam", style = MaterialTheme.typography.headlineMedium)
                    state.setupSsids.forEach { ssid -> ElevatedCard(Modifier.fillMaxWidth().clickable { onSelectCamera(ssid) }) { Text(ssid, Modifier.padding(20.dp)) } }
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
                AddGolfCamStep.SUCCESS -> {
                    Text("GolfCam added", style = MaterialTheme.typography.headlineMedium)
                    Text(state.message.orEmpty())
                    Button(onClick = onDone) { Text("Done") }
                }
                AddGolfCamStep.ERROR -> {
                    Text("Setup needs attention", style = MaterialTheme.typography.headlineMedium)
                    Text(state.message.orEmpty(), color = MaterialTheme.colorScheme.error)
                    Button(onClick = onRetrySetup) { Text("Retry setup") }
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
