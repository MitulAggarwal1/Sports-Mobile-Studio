package com.golfcam.app.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.golfcam.app.domain.CameraUnit
import java.util.Locale

@Composable
fun RecordingScreen(
    cameras: List<CameraUnit>,
    elapsedSeconds: Int,
    onStop: () -> Unit,
    preparingReview: Boolean = false,
    title: String = "Preparing review",
    detail: String = "Transferring both videos…"
) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(20.dp)
        ) {
            Text(
                if (preparingReview) title else "Recording…",
                style = MaterialTheme.typography.displaySmall
            )
            if (preparingReview) {
                CircularProgressIndicator()
                Text(detail)
            } else {
                Text(formatElapsedRecordingTime(elapsedSeconds), style = MaterialTheme.typography.displayLarge)
                Text(cameras.joinToString("  •  ") { it.displayName })
                Button(onClick = onStop, modifier = Modifier.height(64.dp).width(220.dp)) {
                    Text("STOP", style = MaterialTheme.typography.titleLarge)
                }
            }
        }
    }
}

internal fun formatElapsedRecordingTime(elapsedSeconds: Int): String {
    val safe = elapsedSeconds.coerceAtLeast(0)
    return String.format(Locale.US, "%02d:%02d", safe / 60, safe % 60)
}
