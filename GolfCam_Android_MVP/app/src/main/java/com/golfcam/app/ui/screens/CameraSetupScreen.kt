package com.golfcam.app.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.golfcam.app.domain.CameraRole

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CameraSetupScreen(
    state: CameraSetupState,
    onBack: () -> Unit,
    onRefresh: (CameraRole) -> Unit,
    onBitrateChange: (CameraRole, String) -> Unit,
    onExposureChange: (CameraRole, ExposureMode) -> Unit,
    onManualShutterChange: (CameraRole, String) -> Unit,
    onRestoreRecommended: (CameraRole) -> Unit,
    onSave: (CameraRole) -> Unit
) {
    var confirmLeave by remember { mutableStateOf(false) }
    var confirmRefreshRole by remember { mutableStateOf<CameraRole?>(null) }

    fun requestBack() {
        if (state.hasUnsavedChanges) confirmLeave = true else onBack()
    }

    BackHandler(onBack = ::requestBack)

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Camera Setup") },
                navigationIcon = {
                    IconButton(onClick = ::requestBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back")
                    }
                }
            )
        }
    ) { padding ->
        BoxWithConstraints(
            Modifier.fillMaxSize().padding(padding)
        ) {
            val compact = maxWidth < 760.dp
            val contentModifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 20.dp, vertical = 12.dp)
                .verticalScroll(rememberScrollState())

            if (compact) {
                Column(contentModifier, verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    CameraConfigCard(
                        role = CameraRole.FACE,
                        state = state.camera(CameraRole.FACE),
                        onRefresh = onRefresh,
                        onRefreshWithChanges = { confirmRefreshRole = it },
                        onBitrateChange = onBitrateChange,
                        onExposureChange = onExposureChange,
                        onManualShutterChange = onManualShutterChange,
                        onRestoreRecommended = onRestoreRecommended,
                        onSave = onSave
                    )
                    CameraConfigCard(
                        role = CameraRole.DTL,
                        state = state.camera(CameraRole.DTL),
                        onRefresh = onRefresh,
                        onRefreshWithChanges = { confirmRefreshRole = it },
                        onBitrateChange = onBitrateChange,
                        onExposureChange = onExposureChange,
                        onManualShutterChange = onManualShutterChange,
                        onRestoreRecommended = onRestoreRecommended,
                        onSave = onSave
                    )
                }
            } else {
                Row(contentModifier, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    CameraConfigCard(
                        role = CameraRole.FACE,
                        state = state.camera(CameraRole.FACE),
                        onRefresh = onRefresh,
                        onRefreshWithChanges = { confirmRefreshRole = it },
                        onBitrateChange = onBitrateChange,
                        onExposureChange = onExposureChange,
                        onManualShutterChange = onManualShutterChange,
                        onRestoreRecommended = onRestoreRecommended,
                        onSave = onSave,
                        modifier = Modifier.weight(1f)
                    )
                    CameraConfigCard(
                        role = CameraRole.DTL,
                        state = state.camera(CameraRole.DTL),
                        onRefresh = onRefresh,
                        onRefreshWithChanges = { confirmRefreshRole = it },
                        onBitrateChange = onBitrateChange,
                        onExposureChange = onExposureChange,
                        onManualShutterChange = onManualShutterChange,
                        onRestoreRecommended = onRestoreRecommended,
                        onSave = onSave,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }

    if (confirmLeave) {
        AlertDialog(
            onDismissRequest = { confirmLeave = false },
            title = { Text("Discard unsaved camera settings?") },
            text = { Text("Changes that have not been saved to a camera will be lost.") },
            confirmButton = {
                TextButton(onClick = onBack) { Text("Discard") }
            },
            dismissButton = {
                TextButton(onClick = { confirmLeave = false }) { Text("Keep editing") }
            }
        )
    }

    confirmRefreshRole?.let { role ->
        AlertDialog(
            onDismissRequest = { confirmRefreshRole = null },
            title = { Text("Reload ${roleLabel(role)} settings?") },
            text = { Text("This will discard this camera's unsaved changes.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmRefreshRole = null
                        onRefresh(role)
                    }
                ) { Text("Reload") }
            },
            dismissButton = {
                TextButton(onClick = { confirmRefreshRole = null }) {
                    Text("Cancel")
                }
            }
        )
    }
}

@Composable
private fun CameraConfigCard(
    role: CameraRole,
    state: CameraConfigCardState,
    onRefresh: (CameraRole) -> Unit,
    onRefreshWithChanges: (CameraRole) -> Unit,
    onBitrateChange: (CameraRole, String) -> Unit,
    onExposureChange: (CameraRole, ExposureMode) -> Unit,
    onManualShutterChange: (CameraRole, String) -> Unit,
    onRestoreRecommended: (CameraRole) -> Unit,
    onSave: (CameraRole) -> Unit,
    modifier: Modifier = Modifier.fillMaxWidth()
) {
    ElevatedCard(modifier.widthIn(min = 280.dp)) {
        Column(
            Modifier.fillMaxWidth().padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column {
                    Text(roleLabel(role).uppercase(), style = MaterialTheme.typography.titleLarge)
                    Text(
                        connectionLabel(state),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (state.connected == false) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                }
                IconButton(
                    enabled = !state.loading && !state.saving,
                    onClick = {
                        if (state.dirty) onRefreshWithChanges(role) else onRefresh(role)
                    }
                ) {
                    Icon(Icons.Default.Refresh, "Reload ${roleLabel(role)} settings")
                }
            }

            if (state.loading && state.draft == null) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    CircularProgressIndicator()
                    Text("Loading camera settings…")
                }
            }

            state.draft?.let { draft ->
                val recording = draft.template.recording
                ReadOnlySetting("Resolution", "${recording.width} × ${recording.height}")
                ReadOnlySetting("Frame rate", "${recording.fps} fps")

                OutlinedTextField(
                    value = draft.bitrateMbps,
                    onValueChange = { onBitrateChange(role, it) },
                    label = { Text("Bitrate") },
                    suffix = { Text("Mbps") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    enabled = !state.loading && !state.saving,
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                Text("Exposure", style = MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ExposureMode.entries.forEach { mode ->
                        FilterChip(
                            selected = draft.exposureMode == mode,
                            onClick = { onExposureChange(role, mode) },
                            enabled = !state.loading && !state.saving,
                            label = { Text(if (mode == ExposureMode.AUTO) "Auto" else "Manual") }
                        )
                    }
                }

                if (draft.exposureMode == ExposureMode.MANUAL) {
                    OutlinedTextField(
                        value = draft.manualShutterUs,
                        onValueChange = { value ->
                            onManualShutterChange(role, value.filter(Char::isDigit))
                        },
                        label = { Text("Manual shutter") },
                        suffix = { Text("µs") },
                        supportingText = {
                            draft.manualShutterUs.toLongOrNull()?.takeIf { it > 0 }?.let {
                                Text(formatShutter(it))
                            }
                        },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        enabled = !state.loading && !state.saving,
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                } else {
                    Text(
                        "Automatic exposure is recommended for changing light conditions.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                ReadOnlySetting("Autofocus", recording.autofocusMode)
                ReadOnlySetting("Sensor mode", formatSensorMode(recording.sensorMode))

                OutlinedButton(
                    onClick = { onRestoreRecommended(role) },
                    enabled = !state.loading && !state.saving
                ) {
                    Text("Restore recommended settings")
                }

                if (state.busy) {
                    Text(
                        "Camera is recording or processing. Settings cannot be saved yet.",
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                state.error?.let {
                    Text(it, color = MaterialTheme.colorScheme.error)
                }
                state.confirmation?.let {
                    Text(it, color = MaterialTheme.colorScheme.primary)
                }

                Button(
                    onClick = { onSave(role) },
                    enabled = state.canSave,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    if (state.saving) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp).padding(end = 4.dp),
                            strokeWidth = 2.dp
                        )
                    }
                    Text(if (state.dirty) "Save Changes" else "No Changes")
                }
            }

            if (!state.loading && state.draft == null) {
                state.error?.let {
                    Text(it, color = MaterialTheme.colorScheme.error)
                }
                OutlinedButton(onClick = { onRefresh(role) }) { Text("Try again") }
            }
        }
    }
}

@Composable
private fun ReadOnlySetting(label: String, value: String) {
    Column {
        Text(label, style = MaterialTheme.typography.labelMedium)
        Text(value, style = MaterialTheme.typography.bodyLarge)
    }
}

private fun roleLabel(role: CameraRole): String =
    if (role == CameraRole.FACE) "Face-On" else "Down-the-Line"

private fun connectionLabel(state: CameraConfigCardState): String = when {
    state.loading -> "Connecting…"
    state.connected == true -> "Connected"
    state.connected == false -> "Unavailable"
    else -> "Not checked"
}
