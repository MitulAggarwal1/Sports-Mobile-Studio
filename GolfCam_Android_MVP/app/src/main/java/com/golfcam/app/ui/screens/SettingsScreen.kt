package com.golfcam.app.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.golfcam.app.PendingHostKey
import com.golfcam.app.ManualSshDiagnostics
import com.golfcam.app.data.settings.CameraEndpoint
import com.golfcam.app.data.settings.GolfCamSettings
import com.golfcam.app.data.settings.OperatingMode
import com.golfcam.app.domain.CameraRole
import com.golfcam.app.data.ssh.DiscoveryDiagnostics

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    saved: GolfCamSettings,
    keyConfigured: Boolean,
    testResults: Map<CameraRole, String>,
    pendingHostKey: PendingHostKey?,
    diagnostics: DiscoveryDiagnostics,
    manualDiagnostics: Map<CameraRole, ManualSshDiagnostics>,
    onBack: () -> Unit,
    onSave: (GolfCamSettings) -> Unit,
    onImportKey: (android.net.Uri) -> Unit,
    onRemoveKey: () -> Unit,
    onTestCamera: (CameraRole) -> Unit,
    onApproveHostKey: () -> Unit,
    onResetFingerprints: () -> Unit,
    onRestoreDefaults: () -> Unit
) {
    var draft by remember(saved) { mutableStateOf(saved) }
    val keyPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {
        it?.let(onImportKey)
    }
    pendingHostKey?.let { pending ->
        AlertDialog(
            onDismissRequest = {},
            title = { Text("Confirm camera identity") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("First connection to ${pending.host}. Confirm this fingerprint against the Pi before trusting it:")
                    Text(pending.fingerprint, style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = { Button(onClick = onApproveHostKey) { Text("Trust this key") } },
            dismissButton = { TextButton(onClick = onResetFingerprints) { Text("Cancel") } }
        )
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Settings & camera setup") },
                navigationIcon = {
                    IconButton(onClick = {
                        onSave(draft)
                        onBack()
                    }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Save and back") }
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
                        label = { Text(if (mode == OperatingMode.DEMO) "Demo" else "Real cameras over SSH") }
                    )
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                EndpointEditor(
                    "Face-On camera", draft.face, testResults[CameraRole.FACE],
                    manualDiagnostics[CameraRole.FACE],
                    { draft = draft.copy(face = it) },
                    {
                        onSave(draft)
                        onTestCamera(CameraRole.FACE)
                    },
                    Modifier.weight(1f)
                )
                EndpointEditor(
                    "Down-the-Line camera", draft.dtl, testResults[CameraRole.DTL],
                    manualDiagnostics[CameraRole.DTL],
                    { draft = draft.copy(dtl = it) },
                    {
                        onSave(draft)
                        onTestCamera(CameraRole.DTL)
                    },
                    Modifier.weight(1f)
                )
            }
            Button(onClick = {
                onSave(draft)
                onTestCamera(CameraRole.FACE)
                onTestCamera(CameraRole.DTL)
            }) { Text("Test both cameras") }
            DiscoveryDiagnosticsPanel(diagnostics)
            HorizontalDivider()
            Text("SSH identity", style = MaterialTheme.typography.titleLarge)
            Text(if (keyConfigured) "Key configured" else "Key not configured")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { keyPicker.launch(arrayOf("*/*")) }) { Text("Import private key") }
                OutlinedButton(onClick = onRemoveKey, enabled = keyConfigured) { Text("Remove SSH key") }
                OutlinedButton(onClick = onResetFingerprints) { Text("Reset host fingerprints") }
            }
            Text(
                "The key is encrypted with Android Keystore and stored only in this app's private storage.",
                style = MaterialTheme.typography.bodySmall
            )
            HorizontalDivider()
            Text("Recording", style = MaterialTheme.typography.titleLarge)
            OutlinedTextField(
                value = draft.recordingDurationSeconds.toString(),
                onValueChange = { text ->
                    text.toIntOrNull()?.let { draft = draft.copy(recordingDurationSeconds = it.coerceIn(3, 60)) }
                },
                label = { Text("Duration (seconds)") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    onSave(draft)
                    onBack()
                }) { Text("Save settings") }
                TextButton(onClick = {
                    onRestoreDefaults()
                    draft = GolfCamSettings()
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
    manualDiagnostics: ManualSshDiagnostics?,
    onChange: (CameraEndpoint) -> Unit,
    onTest: () -> Unit,
    modifier: Modifier
) {
    ElevatedCard(modifier) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(
                "Discovered address: ${endpoint.host.ifBlank { "Not discovered yet" }}",
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            OutlinedTextField(
                value = endpoint.manualHost,
                onValueChange = { onChange(endpoint.copy(manualHost = it.trim())) },
                label = { Text("Manual IP override (optional)") },
                placeholder = { Text("Automatically discovered") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                singleLine = true
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    endpoint.port.toString(),
                    { value -> value.toIntOrNull()?.let { onChange(endpoint.copy(port = it)) } },
                    label = { Text("Port") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f),
                    singleLine = true
                )
                OutlinedTextField(
                    endpoint.username,
                    { onChange(endpoint.copy(username = it)) },
                    label = { Text("Username") },
                    modifier = Modifier.weight(2f),
                    singleLine = true
                )
            }
            Button(onClick = onTest) { Text("Test connection") }
            result?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            manualDiagnostics?.let { ManualSshResult(it) }
        }
    }
}

@Composable
private fun ManualSshResult(result: ManualSshDiagnostics) {
    HorizontalDivider()
    Text("Manual SSH result", style = MaterialTheme.typography.titleSmall)
    Text("Target: ${result.targetIp}")
    Text("SSH connected: ${result.sshConnected.asStatus()}")
    Text("Authentication successful: ${result.authenticationSuccessful.asStatus()}")
    Text("Command exit code: ${result.commandExitCode?.toString() ?: "Not run"}")
    Text("Android API: ${result.androidApiLevel?.toString() ?: "Unknown"}")
    Text("Selected provider: ${result.selectedProvider ?: "Not selected"}")
    Text("Selected KEX: ${result.configuredKex ?: "Not configured"}")
    Text("Negotiated KEX: ${result.negotiatedKex ?: "Not negotiated"}")
    Text("stdout:", style = MaterialTheme.typography.labelMedium)
    Text(result.stdout.ifBlank { "(empty)" }, style = MaterialTheme.typography.bodySmall)
    Text("stderr:", style = MaterialTheme.typography.labelMedium)
    Text(result.stderr.ifBlank { "(empty)" }, style = MaterialTheme.typography.bodySmall)
    result.error?.let {
        Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
    }
}

private fun Boolean?.asStatus() = when (this) {
    true -> "Yes"
    false -> "No"
    null -> "Not attempted"
}

@Composable
private fun DiscoveryDiagnosticsPanel(diagnostics: DiscoveryDiagnostics) {
    ElevatedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Developer discovery diagnostics", style = MaterialTheme.typography.titleMedium)
            Text("Status: ${diagnostics.statusText}")
            Text("Phone IPv4: ${diagnostics.phoneIp ?: "Not determined"}")
            Text("Prefix: ${diagnostics.prefixLength?.let { "/$it" } ?: "Not determined"}")
            Text("Subnet: ${diagnostics.subnetLabel ?: "Not determined"}")
            Text("Candidates: ${diagnostics.candidateCount}")
            Text("Scanned: ${diagnostics.scannedCount}/${diagnostics.candidateCount}")
            Text("TCP port 22 matches: ${diagnostics.tcpPort22Matches}")
            Text("SSH authentication failures: ${diagnostics.sshAuthenticationFailures}")
            Text(
                "Hostnames: " + diagnostics.discoveredHostnames.entries
                    .joinToString { "${it.key} → ${it.value}" }
                    .ifBlank { "None" }
            )
            diagnostics.faceIp?.let { Text("Face-On: $it") }
            diagnostics.dtlIp?.let { Text("DTL: $it") }
            diagnostics.lastError?.let {
                Text("Last error: $it", color = MaterialTheme.colorScheme.error)
            }
        }
    }
}
