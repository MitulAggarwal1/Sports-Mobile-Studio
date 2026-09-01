package com.golfcam.app.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.golfcam.app.domain.SwingDetectionResult
import java.util.Locale

@Composable
fun PostStopSwingScreen(
    detection: SwingDetectionResult?,
    error: String?,
    onUseCandidate: (Int) -> Unit,
    onRetryDetection: () -> Unit,
    onReviewRaw: () -> Unit
) {
    Column(
        Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text("Detected swings", style = MaterialTheme.typography.headlineMedium)
        Text(
            "Detection ran on Face-On only. Choose the real swing to create a synchronized pair.",
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        when {
            detection == null -> Text("Swing detection failed. The raw recordings are safe.")
            detection.candidates.isEmpty() -> Text("No swing detected")
            else -> detection.candidates.forEachIndexed { index, candidate ->
                ElevatedCard(Modifier.fillMaxWidth()) {
                    Column(
                        Modifier.fillMaxWidth().padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text("Candidate ${index + 1}", style = MaterialTheme.typography.titleMedium)
                        Text(
                            String.format(
                                Locale.US,
                                "%.2f–%.2f s · peak %.2f s · score %.2f",
                                candidate.startSeconds,
                                candidate.endSeconds,
                                candidate.peakMotionSeconds,
                                candidate.score
                            )
                        )
                        Button(onClick = { onUseCandidate(index) }) {
                            Text("Use this swing")
                        }
                    }
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(onClick = onReviewRaw) { Text("Review raw recording") }
            OutlinedButton(onClick = onRetryDetection) { Text("Retry detection") }
        }
    }
}
