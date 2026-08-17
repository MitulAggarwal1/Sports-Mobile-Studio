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
import com.golfcam.app.data.settings.OperatingMode
import com.golfcam.app.domain.CameraRole

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    saved: GolfCamSettings,
    testResults: Map<CameraRole, String>,
    onBack: () -> Unit,
    onSave: (GolfCamSettings) -> Unit,
    onTestCamera: (CameraRole) -> Unit,
    onRestoreDefaults: () -> Unit,
    onOpenCameraSetup: (GolfCamSettings) -> Unit,
    onChangeWifi: (CameraRole) -> Unit,
    onFactoryReset: (CameraRole) -> Unit
) {
    var draft by remember(saved) { mutableStateOf(saved) }
    var pendingFactoryReset by remember { mutableStateOf<CameraRole?>(null) }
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
                    CameraRole.entries.forEach { role ->
                        val changeWifiWaiting = testResults[role]
                            ?.startsWith("GolfCam isn't reachable yet.") == true
                        Text(role.title, style = MaterialTheme.typography.labelLarge)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = { onChangeWifi(role) },
                                enabled = draft.operatingMode == OperatingMode.REST
                            ) { Text(if (changeWifiWaiting) "Retry Change Wi-Fi" else "Change Wi-Fi") }
                            OutlinedButton(
                                onClick = { pendingFactoryReset = role },
                                enabled = draft.operatingMode == OperatingMode.REST
                            ) { Text("Factory reset") }
                        }
                        if (changeWifiWaiting) {
                            Text(testResults.getValue(role), style = MaterialTheme.typography.bodySmall)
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
