package com.golfcam.app.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.unit.dp
import com.golfcam.app.data.settings.GolfCamSystemMember
import com.golfcam.app.domain.CameraRole

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ManagedGolfCamScreen(
    member: GolfCamSystemMember,
    status: String?,
    onBack: () -> Unit,
    onChangeWifi: (CameraRole) -> Unit,
    onRemoveFromApp: (String) -> Unit,
    onFactoryReset: (CameraRole) -> Unit
) {
    var confirmRemoval by remember { mutableStateOf(false) }
    var confirmFactoryReset by remember { mutableStateOf(false) }
    val role = managedCameraRole(member)
    val roleLabel = when (role) {
        CameraRole.FACE -> "Face-On"
        CameraRole.DTL -> "Down-the-Line"
    }

    if (confirmRemoval) {
        AlertDialog(
            onDismissRequest = { confirmRemoval = false },
            title = { Text("Remove ${member.deviceId} from the app?") },
            text = { Text("This removes only the Android app's saved membership. The physical GolfCam is not reset.") },
            confirmButton = {
                Button(onClick = { confirmRemoval = false; onRemoveFromApp(member.deviceId) }) {
                    Text(ManagedCameraAction.REMOVE_FROM_APP.label)
                }
            },
            dismissButton = { TextButton(onClick = { confirmRemoval = false }) { Text("Cancel") } }
        )
    }
    if (confirmFactoryReset) {
        AlertDialog(
            onDismissRequest = { confirmFactoryReset = false },
            title = { Text("Factory reset ${member.deviceId}?") },
            text = {
                Text("This resets the physical GolfCam, including its GolfCam-owned Wi-Fi profiles and assigned role. Its device ID and printed pairing QR remain valid.")
            },
            confirmButton = {
                Button(onClick = { confirmFactoryReset = false; onFactoryReset(role) }) {
                    Text("Scan QR and reset physical GolfCam")
                }
            },
            dismissButton = { TextButton(onClick = { confirmFactoryReset = false }) { Text("Cancel") } }
        )
    }

    BackHandler(onBack = onBack)
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("GolfCam $roleLabel") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back")
                    }
                }
            )
        }
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            Text("Device", style = MaterialTheme.typography.labelLarge)
            Text(member.deviceId, style = MaterialTheme.typography.titleLarge)
            Text("Role", style = MaterialTheme.typography.labelLarge)
            Text(roleLabel)
            Text("Status", style = MaterialTheme.typography.labelLarge)
            Text(status ?: "Status unavailable")
            Text("Actions", style = MaterialTheme.typography.titleMedium)
            Button(onClick = { onChangeWifi(role) }, modifier = Modifier.fillMaxWidth()) {
                Text(ManagedCameraAction.CHANGE_WIFI.label)
            }
            OutlinedButton(
                onClick = { confirmRemoval = true },
                modifier = Modifier.fillMaxWidth()
            ) { Text(ManagedCameraAction.REMOVE_FROM_APP.label) }
            OutlinedButton(
                onClick = { confirmFactoryReset = true },
                modifier = Modifier.fillMaxWidth()
            ) { Text(ManagedCameraAction.FACTORY_RESET.label) }
        }
    }
}
