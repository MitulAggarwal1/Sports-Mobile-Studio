package com.golfcam.app.ui.screens

import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Button
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.golfcam.app.data.swing.SwingDetectionLabState
import com.golfcam.app.data.swing.SwingLabDeveloperLabel
import com.golfcam.app.data.swing.SwingLabPreview
import com.golfcam.app.data.swing.SwingLabSavedCapture
import com.golfcam.app.data.swing.swingLabResultJson
import com.golfcam.app.domain.SwingCandidate
import java.io.File
import java.util.Locale
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlin.math.max
import kotlin.math.roundToLong

@Composable
fun SwingDetectionLabSection(
    state: SwingDetectionLabState,
    onRunSavedCapture: (String) -> Unit,
    onSelectVideo: () -> Unit,
    onRunDetection: () -> Unit,
    onPreviewCandidate: (Int) -> Unit,
    onLabelCandidate: (Int, SwingLabDeveloperLabel) -> Unit,
    onMarkUndetectedSwing: () -> Unit,
    onClosePreview: () -> Unit
) {
    var showJson by remember(state.result) { mutableStateOf(false) }
    ElevatedCard(Modifier.fillMaxWidth()) {
        Column(
            Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text("Swing Detection Lab", style = MaterialTheme.typography.titleMedium)
            Text(
                "Debug-only detector testing with an arbitrary video on this phone.",
                style = MaterialTheme.typography.bodySmall
            )
            Text("Saved GolfCam Captures", style = MaterialTheme.typography.titleSmall)
            if (state.savedCaptures.isEmpty()) {
                Text("No downloaded GolfCam captures are available.")
            } else {
                state.savedCaptures.forEach { capture ->
                    SavedCaptureLabCard(
                        capture = capture,
                        selected = state.selectedVideo?.savedCapture?.captureId == capture.captureId,
                        busy = state.running || state.importing,
                        onRun = onRunSavedCapture
                    )
                }
            }
            HorizontalDivider()
            Text("External video", style = MaterialTheme.typography.titleSmall)
            OutlinedButton(
                onClick = onSelectVideo,
                enabled = !state.running && !state.importing && !state.pickerOpen
            ) { Text("Import external video") }
            if (state.pickerOpen) Text("Choose a video in the system picker…")
            if (state.importing) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Text("Importing video…")
            }
            state.selectedVideo?.let { video ->
                Text("Video: ${video.displayName}")
                Button(
                    onClick = onRunDetection,
                    enabled = !state.running && !state.importing
                ) { Text(if (state.running) "Analyzing…" else "Run Swing Detection") }
            }
            state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            state.result?.let { result ->
                HorizontalDivider()
                Text("Source duration: ${formatLabSeconds(result.sourceDurationSeconds)}")
                Text("Analysis duration: ${formatLabSeconds(result.analysisDurationSeconds)}")
                Text("Processing ratio: ${String.format(Locale.US, "%.2f×", result.processingRatio)}")
                Text("Frames analyzed: ${result.framesAnalyzed}")
                Text("Candidates", style = MaterialTheme.typography.titleSmall)
                if (result.candidates.isEmpty()) Text("No candidates detected")
                result.candidates.forEachIndexed { index, candidate ->
                    CandidateLabCard(
                        index,
                        candidate,
                        state.labels[index],
                        onPreviewCandidate,
                        onLabelCandidate
                    )
                }
                OutlinedButton(
                    onClick = onMarkUndetectedSwing,
                    enabled = !state.containsUndetectedSwing
                ) {
                    Text(
                        if (state.containsUndetectedSwing) "Undetected swing label saved"
                        else "No swing was detected but this video contains a swing"
                    )
                }
                OutlinedButton(onClick = { showJson = !showJson }) {
                    Text(if (showJson) "Hide result JSON" else "View result JSON")
                }
                if (showJson) {
                    val video = state.selectedVideo
                    if (video != null) {
                        SelectionContainer {
                            Text(
                                swingLabResultJson(
                                    video,
                                    result,
                                    state.labels,
                                    state.containsUndetectedSwing
                                ),
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                }
            }
        }
    }
    state.preview?.let { CandidatePreviewDialog(it, onClosePreview) }
}

@Composable
private fun SavedCaptureLabCard(
    capture: SwingLabSavedCapture,
    selected: Boolean,
    busy: Boolean,
    onRun: (String) -> Unit
) {
    ElevatedCard(Modifier.fillMaxWidth()) {
        Column(
            Modifier.fillMaxWidth().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Text(formatLabCaptureDate(capture.capturedAtMillis))
            Text(
                swingLabCaptureAvailability(capture),
                style = MaterialTheme.typography.bodySmall
            )
            capture.faceDurationSeconds?.let {
                Text("Face-On duration: ${formatLabSeconds(it)}", style = MaterialTheme.typography.bodySmall)
            }
            Text(
                if (capture.faceRecordingStartedAtSeconds != null &&
                    capture.dtlRecordingStartedAtSeconds != null
                ) "Paired timing metadata available" else "Paired timing metadata unavailable",
                style = MaterialTheme.typography.bodySmall
            )
            Button(
                onClick = { onRun(capture.captureId) },
                enabled = capture.faceAvailable && !busy
            ) { Text(if (selected) "Run Detection Again" else "Run Detection") }
            if (!capture.faceAvailable) {
                Text(
                    "Detection disabled: Face-On file is missing or unreadable.",
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }
    }
}

@Composable
private fun CandidateLabCard(
    index: Int,
    candidate: SwingCandidate,
    selectedLabel: SwingLabDeveloperLabel?,
    onPreviewCandidate: (Int) -> Unit,
    onLabelCandidate: (Int, SwingLabDeveloperLabel) -> Unit
) {
    ElevatedCard(Modifier.fillMaxWidth()) {
        Column(
            Modifier.fillMaxWidth().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text("Candidate ${index + 1}", style = MaterialTheme.typography.titleSmall)
            Text(swingLabCandidatePresentation(candidate))
            OutlinedButton(onClick = { onPreviewCandidate(index) }) {
                Text("Preview Candidate")
            }
            SwingLabDeveloperLabel.entries
                .filter { it != SwingLabDeveloperLabel.CONTAINS_UNDETECTED_SWING }
                .forEach { label ->
                    OutlinedButton(
                        onClick = { onLabelCandidate(index, label) },
                        enabled = selectedLabel != label
                    ) {
                        Text(if (selectedLabel == label) "${label.displayName} ✓" else label.displayName)
                    }
                }
        }
    }
}

@Composable
private fun CandidatePreviewDialog(preview: SwingLabPreview, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val player = remember(preview) {
        ExoPlayer.Builder(context).build().apply {
            val startMs = (preview.startSeconds * 1_000.0).roundToLong()
            val endMs = max(startMs + 1L, (preview.endSeconds * 1_000.0).roundToLong())
            val clipping = MediaItem.ClippingConfiguration.Builder()
                .setStartPositionMs(startMs)
                .setEndPositionMs(endMs)
                .build()
            setMediaItem(
                MediaItem.Builder()
                    .setUri(Uri.fromFile(File(preview.localPath)))
                    .setClippingConfiguration(clipping)
                    .build()
            )
            repeatMode = Player.REPEAT_MODE_ONE
            prepare()
            playWhenReady = true
        }
    }
    DisposableEffect(player) { onDispose { player.release() } }
    androidx.compose.ui.window.Dialog(onDismissRequest = onDismiss) {
        ElevatedCard(Modifier.fillMaxWidth()) {
            Column(
                Modifier.fillMaxWidth().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    "Candidate ${preview.candidateIndex + 1}: " +
                        "${formatLabSeconds(preview.startSeconds)}–${formatLabSeconds(preview.endSeconds)}"
                )
                AndroidView(
                    modifier = Modifier.fillMaxWidth().height(360.dp),
                    factory = { PlayerView(it).apply { this.player = player } }
                )
                Button(onClick = onDismiss) { Text("Close Preview") }
            }
        }
    }
}

fun swingLabCandidatePresentation(candidate: SwingCandidate): String = String.format(
    Locale.US,
    "%.2f–%.2f s · peak %.2f s · score %.2f",
    candidate.startSeconds,
    candidate.endSeconds,
    candidate.peakMotionSeconds,
    candidate.score
)

private fun formatLabSeconds(value: Double): String = String.format(Locale.US, "%.3f s", value)

private val labCaptureDateFormatter: DateTimeFormatter = DateTimeFormatter
    .ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
    .withZone(ZoneId.systemDefault())

fun formatLabCaptureDate(timestamp: Long): String =
    labCaptureDateFormatter.format(Instant.ofEpochMilli(timestamp))

fun swingLabCaptureAvailability(capture: SwingLabSavedCapture): String = when {
    capture.faceAvailable && capture.dtlAvailable -> "Face-On + DTL"
    capture.faceAvailable -> "Face-On only · DTL unavailable"
    else -> "Face-On unavailable"
}
