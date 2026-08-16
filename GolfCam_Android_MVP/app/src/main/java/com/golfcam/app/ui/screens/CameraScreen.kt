package com.golfcam.app.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BatteryFull
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.CenterFocusStrong
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.golfcam.app.domain.CameraRole
import com.golfcam.app.domain.CameraUnit

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CameraScreen(
    cameras: List<CameraUnit>,
    discovering: Boolean,
    onDiscover: () -> Unit,
    onRecord: () -> Unit,
    onVideoBank: () -> Unit,
    onSettings: () -> Unit,
    onAddGolfCam: () -> Unit,
    onAlignCameras: () -> Unit,
    alignmentEnabled: Boolean,
    discoveryStatus: String
) {
    val ready = CameraRole.entries.all { role ->
        cameras.any { it.role == role && it.ready }
    }
    Scaffold(topBar = {
        TopAppBar(
            title = {
                Column {
                    Text("GOLFCAM", style = MaterialTheme.typography.titleLarge)
                    Text("Dual-angle swing capture", style = MaterialTheme.typography.labelMedium)
                }
            },
            actions = {
                TextButton(onClick = onVideoBank) {
                    Icon(Icons.Default.VideoLibrary, null)
                    Spacer(Modifier.width(6.dp))
                    Text("Bank")
                }
                TextButton(onClick = onDiscover, enabled = !discovering) {
                    Icon(Icons.Default.Refresh, null)
                    Spacer(Modifier.width(6.dp))
                    Text("Scan")
                }
                IconButton(onClick = onSettings) {
                    Icon(Icons.Default.Settings, "Settings")
                }
            }
        )
    }) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).padding(horizontal = 24.dp, vertical = 18.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Column {
                    Text("Camera setup", style = MaterialTheme.typography.headlineMedium)
                    Text(
                        if (ready) "Both camera angles are ready."
                        else "Power on both cameras and connect this phone to the same hotspot.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                AssistChip(onClick = {}, label = { Text(if (ready) "READY" else "2 CAMERAS REQUIRED") })
            }
            if (discovering) {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator()
                        Spacer(Modifier.height(12.dp))
                        Text(discoveryStatus)
                    }
                }
            } else {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        discoveryStatus,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        CameraRole.entries.forEach { role ->
                            CameraCard(
                                camera = cameras.firstOrNull { it.role == role },
                                role = role,
                                modifier = Modifier.weight(1f).fillMaxHeight()
                            )
                        }
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(
                    onClick = onAddGolfCam,
                    enabled = !discovering,
                    modifier = Modifier.height(64.dp).weight(.28f)
                ) {
                    Icon(Icons.Default.Add, null)
                    Spacer(Modifier.width(6.dp))
                    Text("ADD GOLFCAM")
                }
                FilledTonalButton(
                    onClick = onAlignCameras,
                    enabled = alignmentEnabled && !discovering,
                    modifier = Modifier.height(64.dp).weight(.30f)
                ) {
                    Icon(Icons.Default.CenterFocusStrong, null)
                    Spacer(Modifier.width(8.dp))
                    Text("ALIGN CAMERAS", style = MaterialTheme.typography.titleMedium)
                }
                Button(
                    onClick = onRecord,
                    enabled = ready,
                    modifier = Modifier.height(64.dp).weight(.42f)
                ) {
                    Icon(Icons.Default.CameraAlt, null)
                    Spacer(Modifier.width(10.dp))
                    Text("RECORD SWING", style = MaterialTheme.typography.titleLarge)
                }
            }
        }
    }
}

@Composable
private fun CameraCard(camera: CameraUnit?, role: CameraRole, modifier: Modifier = Modifier) {
    ElevatedCard(modifier) {
        Column(Modifier.fillMaxSize().padding(22.dp), verticalArrangement = Arrangement.SpaceBetween) {
            Column {
                Text(role.title, style = MaterialTheme.typography.headlineSmall)
                Text(camera?.displayName ?: "Not found", color = MaterialTheme.colorScheme.onSurfaceVariant)
                camera?.let { Text(it.host, style = MaterialTheme.typography.labelMedium) }
            }
            if (camera != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.BatteryFull, null)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        if (camera.batteryPercent >= 0) "${camera.batteryPercent}%"
                        else "Battery unavailable",
                        style = MaterialTheme.typography.titleMedium
                    )
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(if (camera?.connected == true) "● Connected" else "○ Not connected")
                Text(if (camera?.cameraDetected == true) "● Camera detected" else "○ Camera unavailable")
                Text(if (camera?.ready == true) "● Ready" else "○ Setup required")
                camera?.errorMessage?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
}
