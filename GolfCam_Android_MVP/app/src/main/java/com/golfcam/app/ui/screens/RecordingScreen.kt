package com.golfcam.app.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.golfcam.app.domain.CameraUnit
import kotlinx.coroutines.delay

@Composable
fun RecordingScreen(
    cameras: List<CameraUnit>,
    secondsRemaining: Int,
    preparingReview: Boolean = false,
    title: String = "Preparing review",
    detail: String = "Transferring both videos…"
) {
    var displayedSeconds by rememberSaveable(secondsRemaining) {
        mutableIntStateOf(secondsRemaining)
    }
    val initialSeconds = secondsRemaining.coerceAtLeast(1)

    LaunchedEffect(secondsRemaining, preparingReview) {
        if (!preparingReview) {
            while (displayedSeconds > 0) {
                delay(1_000)
                displayedSeconds--
            }
        }
    }

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                if (preparingReview) title else "Recording",
                style = MaterialTheme.typography.displaySmall
            )
            Spacer(Modifier.height(16.dp))
            if (preparingReview) CircularProgressIndicator()
            else Text("$displayedSeconds", style = MaterialTheme.typography.displayLarge)
            Spacer(Modifier.height(20.dp))
            LinearProgressIndicator(
                progress = {
                    if (preparingReview) 1f
                    else (initialSeconds - displayedSeconds).toFloat() / initialSeconds
                },
                modifier = Modifier.width(420.dp)
            )
            Spacer(Modifier.height(24.dp))
            Text(
                if (preparingReview) detail
                else cameras.joinToString("  •  ") { it.displayName }
            )
        }
    }
}
