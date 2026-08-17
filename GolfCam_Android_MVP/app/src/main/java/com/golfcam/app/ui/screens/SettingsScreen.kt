package com.golfcam.app.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.golfcam.app.data.settings.CameraEndpoint
import com.golfcam.app.data.settings.GolfCamSettings
import com.golfcam.app.data.settings.GolfCamSystemMember
import com.golfcam.app.data.settings.GolfCamSystemMembership
import com.golfcam.app.data.settings.OperatingMode
import com.golfcam.app.domain.CameraRole

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    saved: GolfCamSettings,
    membership: GolfCamSystemMembership,
    testResults: Map<CameraRole, String>,
    initiallyManagedDeviceId: String?,
    debugToolsEnabled: Boolean,
    onBack: () -> Unit,
    onSave: (GolfCamSettings) -> Unit,
    onTestCamera: (CameraRole) -> Unit,
    onRestoreDefaults: () -> Unit,
    onOpenCameraSetup: (GolfCamSettings) -> Unit,
    onChangeWifi: (CameraRole) -> Unit,
    onFactoryReset: (CameraRole) -> Unit,
    onRemoveCamera: (String) -> Unit,
    onResetOnboarding: (Boolean) -> Unit,
    onRefreshSavedStatus: () -> Unit
) {
    var draft by remember(saved) { mutableStateOf(saved) }
    var pendingFactoryReset by remember { mutableStateOf<CameraRole?>(null) }
    var managedDeviceId by remember(initiallyManagedDeviceId) {
        mutableStateOf(initiallyManagedDeviceId)
    }
    var pendingRemoval by remember { mutableStateOf<GolfCamSystemMember?>(null) }
    var pendingDebugResetOpenAdd by remember { mutableStateOf<Boolean?>(null) }
    pendingFactoryReset?.let { role ->
        AlertDialog(
            onDismissRequest = { pendingFactoryReset = null },
            title = { Text("Factory reset ${role.title} GolfCam?") },
            text = { Text("This clears GolfCam-owned Wi-Fi and its role. The device ID and printed pairing QR remain valid.") },
            confirmButton = {
                Button(onClick = { pendingFactoryReset = null; onFactoryReset(role) }) {
                    Text("Scan QR and reset")
                }
            },
            dismissButton = { TextButton(onClick = { pendingFactoryReset = null }) { Text("Cancel") } }
        )
    }
    pendingRemoval?.let { member ->
        AlertDialog(
            onDismissRequest = { pendingRemoval = null },
            title = { Text("Remove ${member.deviceId} from this system?") },
            text = { Text("This removes only the Android app's saved membership. The physical camera is not reset.") },
            confirmButton = {
                Button(onClick = {
                    pendingRemoval = null
                    managedDeviceId = null
                    onRemoveCamera(member.deviceId)
                }) { Text("Remove from system") }
            },
            dismissButton = { TextButton(onClick = { pendingRemoval = null }) { Text("Cancel") } }
        )
    }
    pendingDebugResetOpenAdd?.let { openAddAfterReset ->
        AlertDialog(
            onDismissRequest = { pendingDebugResetOpenAdd = null },
            title = { Text("Reset GolfCam onboarding data?") },
            text = {
                Text("This only resets the Android app's saved GolfCam setup. The physical cameras are not reset.")
            },
            confirmButton = {
                Button(onClick = {
                    pendingDebugResetOpenAdd = null
                    managedDeviceId = null
                    onResetOnboarding(openAddAfterReset)
                }) { Text("Reset Android data") }
            },
            dismissButton = {
                TextButton(onClick = { pendingDebugResetOpenAdd = null }) { Text("Cancel") }
            }
        )
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Settings & camera setup") },
                navigationIcon = {
                    IconButton(onClick = { onSave(draft); onBack() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "Save and back")
                    }
                }
            )
        }
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).padding(20.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            Text("Operating mode", style = MaterialTheme.typography.titleLarge)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OperatingMode.entries.forEach { mode ->
                    FilterChip(
                        selected = draft.operatingMode == mode,
                        onClick = { draft = draft.copy(operatingMode = mode) },
                        label = { Text(if (mode == OperatingMode.DEMO) "Demo" else "Real cameras over REST") }
                    )
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                EndpointEditor(
                    title = "Face-On camera",
                    endpoint = draft.face,
                    result = testResults[CameraRole.FACE],
                    onChange = { draft = draft.copy(face = it) },
                    onTest = { onSave(draft); onTestCamera(CameraRole.FACE) },
                    modifier = Modifier.weight(1f)
                )
                EndpointEditor(
                    title = "Down-the-Line camera",
                    endpoint = draft.dtl,
                    result = testResults[CameraRole.DTL],
                    onChange = { draft = draft.copy(dtl = it) },
                    onTest = { onSave(draft); onTestCamera(CameraRole.DTL) },
                    modifier = Modifier.weight(1f)
                )
            }
            Button(onClick = {
                onSave(draft)
                onTestCamera(CameraRole.FACE)
                onTestCamera(CameraRole.DTL)
            }) { Text("Test both cameras") }
            Text(
                "The REST service must respond to /health and /status. No SSH key is required.",
                style = MaterialTheme.typography.bodySmall
            )
            ElevatedCard(Modifier.fillMaxWidth()) {
                Column(
                    Modifier.fillMaxWidth().padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text("Camera Setup", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "View and update recording settings independently on each REST camera.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Button(
                        onClick = {
                            onOpenCameraSetup(draft)
                        },
                        enabled = draft.operatingMode == OperatingMode.REST
                    ) {
                        Text("Open Camera Setup")
                    }
                    if (draft.operatingMode == OperatingMode.DEMO) {
                        Text(
                            "Select Real cameras over REST to configure physical cameras.",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
            }
            ElevatedCard(Modifier.fillMaxWidth()) {
                Column(
                    Modifier.fillMaxWidth().padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text("GolfCam System", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Changing Wi-Fi or resetting requires scanning the physical camera QR. Pairing secrets are never saved by the app.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    val presentations = savedCameraPresentations(membership, testResults)
                    if (presentations.isEmpty()) {
                        Text("No cameras are saved in this GolfCam system.")
                    } else {
                        Text(
                            "To replace a camera, manage it, remove it from the Android system, then open Add GolfCam again.",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    presentations.forEach { presentation ->
                        val member = checkNotNull(
                            membership.members.firstOrNull { it.deviceId == presentation.deviceId }
                        )
                        ElevatedCard(Modifier.fillMaxWidth()) {
                            Column(
                                Modifier.fillMaxWidth().padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(presentation.roleLabel, style = MaterialTheme.typography.labelLarge)
                                Text(presentation.deviceId)
                                presentation.connectionStatus?.let { Text(it) }
                                Button(onClick = { managedDeviceId = member.deviceId }) {
                                    Text("Manage Camera")
                                }
                                if (managedSavedCamera(membership, managedDeviceId)?.deviceId == member.deviceId) {
                                    val role = member.role
                                    val changeWifiWaiting = role?.let(testResults::get)
                                        ?.startsWith("GolfCam isn't reachable yet.") == true
                                    Button(
                                        onClick = { role?.let(onChangeWifi) },
                                        enabled = role != null && draft.operatingMode == OperatingMode.REST
                                    ) {
                                        Text(if (changeWifiWaiting) "Retry Change Wi-Fi" else "Change Wi-Fi")
                                    }
                                    OutlinedButton(
                                        onClick = { role?.let(onChangeWifi) },
                                        enabled = role != null && draft.operatingMode == OperatingMode.REST
                                    ) { Text("Re-scan / Re-pair QR") }
                                    Text(
                                        "The QR is used transiently and is not saved by the app.",
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                    OutlinedButton(
                                        onClick = { role?.let { pendingFactoryReset = it } },
                                        enabled = role != null && draft.operatingMode == OperatingMode.REST
                                    ) { Text("Factory reset") }
                                    TextButton(onClick = { pendingRemoval = member }) {
                                        Text("Remove from system")
                                    }
                                    if (changeWifiWaiting) {
                                        role?.let {
                                            Text(testResults.getValue(it), style = MaterialTheme.typography.bodySmall)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            if (developerToolsVisible(debugToolsEnabled)) {
                ElevatedCard(Modifier.fillMaxWidth()) {
                    Column(
                        Modifier.fillMaxWidth().padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text("GolfCam Developer Tools", style = MaterialTheme.typography.titleMedium)
                        Button(onClick = { pendingDebugResetOpenAdd = false }) {
                            Text("Reset GolfCam onboarding data")
                        }
                        OutlinedButton(onClick = { pendingDebugResetOpenAdd = true }) {
                            Text("Open Add GolfCam from Camera 1")
                        }
                        OutlinedButton(onClick = onRefreshSavedStatus) {
                            Text("Refresh saved camera status")
                        }
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { onSave(draft); onBack() }) { Text("Save settings") }
                TextButton(onClick = {
                    draft = GolfCamSettings()
                    onRestoreDefaults()
                }) { Text("Restore defaults") }
            }
        }
    }
}

@Composable
private fun EndpointEditor(
    title: String,
    endpoint: CameraEndpoint,
    result: String?,
    onChange: (CameraEndpoint) -> Unit,
    onTest: () -> Unit,
    modifier: Modifier
) {
    ElevatedCard(modifier) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            OutlinedTextField(
                value = endpoint.baseUrl,
                onValueChange = { onChange(endpoint.copy(baseUrl = it)) },
                label = { Text("Base URL") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Text("Preview rotation", style = MaterialTheme.typography.labelLarge)
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                CameraEndpoint.PREVIEW_ROTATIONS.sorted().forEach { rotation ->
                    FilterChip(
                        selected = endpoint.previewRotationDegrees == rotation,
                        onClick = {
                            onChange(endpoint.copy(previewRotationDegrees = rotation))
                        },
                        label = { Text("$rotation°") }
                    )
                }
            }
            Button(onClick = onTest) { Text("Test REST camera") }
            result?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        }
    }
}
