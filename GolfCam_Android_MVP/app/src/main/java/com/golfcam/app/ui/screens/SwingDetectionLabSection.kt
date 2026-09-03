package com.golfcam.app.ui.screens

import android.net.Uri
import android.util.Log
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
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.golfcam.app.data.swing.SwingDetectionLabState
import com.golfcam.app.data.swing.BallObservation
import com.golfcam.app.data.swing.BallStateValidationResult
import com.golfcam.app.data.swing.BallValidatorEvaluationReport
import com.golfcam.app.data.swing.NormalizedRoi
import com.golfcam.app.data.swing.SwingLabDeveloperLabel
import com.golfcam.app.data.swing.SwingLabPreview
import com.golfcam.app.data.swing.SwingLabSavedCapture
import com.golfcam.app.data.swing.swingLabReviewPreview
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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner

@Composable
fun SwingDetectionLabSection(
    state: SwingDetectionLabState,
    onAnalyzeAll: () -> Unit,
    onCancelBatch: () -> Unit,
    onContinueReview: () -> Unit,
    onReviewAll: () -> Unit,
    onReviewUnlabeled: () -> Unit,
    onPreviousReview: () -> Unit,
    onSkipReview: () -> Unit,
    onCloseReview: () -> Unit,
    onLabelReviewItem: (SwingLabDeveloperLabel) -> Unit,
    onValidateReviewItemBallState: () -> Unit,
    onEvaluateBallValidator: () -> Unit,
    onBallRoiChange: (NormalizedRoi) -> Unit,
    onMarkCaptureMissedSwing: (String) -> Unit,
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
                "Debug-only batch analysis and validation dataset review.",
                style = MaterialTheme.typography.bodySmall
            )
            state.reviewSession?.let { review ->
                SwingLabReviewPanel(
                    review = review,
                    persistenceError = state.persistenceError,
                    onPrevious = onPreviousReview,
                    onSkip = onSkipReview,
                    onClose = onCloseReview,
                    onLabel = onLabelReviewItem,
                    onValidateBallState = onValidateReviewItemBallState,
                    onMarkMissed = onMarkCaptureMissedSwing
                )
                return@Column
            }
            val counts = state.progressCounts
            Text("Analyzed captures: ${counts.analyzedCaptures}")
            Text("Detected candidates: ${counts.detectedCandidates}")
            Text("Reviewed: ${counts.reviewed}")
            Text("Remaining: ${counts.remaining}")
            Button(
                onClick = onAnalyzeAll,
                enabled = state.savedCaptures.isNotEmpty() && !state.batchRunning
            ) { Text("Analyze All Saved Captures") }
            state.batchProgress?.let { progress ->
                Text("Analyzing ${progress.processed} / ${progress.total}")
                progress.currentCaptureId?.let { Text("Current capture: $it") }
                Text("Candidates found: ${progress.candidatesFound}")
                if (progress.cancelled) Text("Batch analysis cancelled")
            }
            if (state.batchRunning) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                OutlinedButton(onClick = onCancelBatch) { Text("Cancel Analysis") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onContinueReview, enabled = counts.remaining > 0) {
                    Text("Continue Review")
                }
                OutlinedButton(onClick = onReviewAll, enabled = counts.detectedCandidates > 0) {
                    Text("Review All")
                }
            }
            OutlinedButton(onClick = onReviewUnlabeled, enabled = counts.remaining > 0) {
                Text("Review Unlabeled")
            }
            BallRoiEditor(state.ballValidatorConfiguration.roi, onBallRoiChange)
            Button(
                onClick = onEvaluateBallValidator,
                enabled = counts.reviewed > 0 && !state.ballValidationRunning
            ) {
                Text(if (state.ballValidationRunning) "Evaluating Ball Validator…"
                    else "Evaluate Ball Validator Against Labels")
            }
            if (state.ballValidationRunning) LinearProgressIndicator(Modifier.fillMaxWidth())
            state.ballEvaluationReport?.let { BallEvaluationReport(it) }
            Text("Saved GolfCam Captures", style = MaterialTheme.typography.titleSmall)
            if (state.savedCaptures.isEmpty()) {
                Text("No downloaded GolfCam captures are available.")
            } else {
                state.savedCaptures.forEach { capture ->
                    SavedCaptureLabCard(
                        capture = capture,
                        selected = state.selectedVideo?.savedCapture?.captureId == capture.captureId,
                        busy = state.running || state.importing,
                        analyzed = capture.captureId in state.analyzedCaptureIds,
                        missedSwing = capture.captureId in state.missedSwingCaptureIds,
                        onMarkMissed = onMarkCaptureMissedSwing,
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
private fun BallRoiEditor(roi: NormalizedRoi, onChange: (NormalizedRoi) -> Unit) {
    Text("Ball search ROI", style = MaterialTheme.typography.titleSmall)
    Text(
        String.format(Locale.US, "x %.2f · y %.2f · width %.2f · height %.2f",
            roi.x, roi.y, roi.width, roi.height),
        style = MaterialTheme.typography.bodySmall
    )
    Text("X", style = MaterialTheme.typography.labelSmall)
    Slider(
        value = roi.x.toFloat(),
        onValueChange = {
            onChange(roi.copy(x = it.toDouble().coerceAtMost(1.0 - roi.width)))
        },
        valueRange = 0f..(1.0 - roi.width).toFloat()
    )
    Text("Y", style = MaterialTheme.typography.labelSmall)
    Slider(
        value = roi.y.toFloat(),
        onValueChange = {
            onChange(roi.copy(y = it.toDouble().coerceAtMost(1.0 - roi.height)))
        },
        valueRange = 0f..(1.0 - roi.height).toFloat()
    )
    Text("Width", style = MaterialTheme.typography.labelSmall)
    Slider(
        value = roi.width.toFloat(),
        onValueChange = {
            onChange(roi.copy(width = it.toDouble().coerceAtMost(1.0 - roi.x)))
        },
        valueRange = 0.05f..(1.0 - roi.x).toFloat()
    )
    Text("Height", style = MaterialTheme.typography.labelSmall)
    Slider(
        value = roi.height.toFloat(),
        onValueChange = {
            onChange(roi.copy(height = it.toDouble().coerceAtMost(1.0 - roi.y)))
        },
        valueRange = 0.05f..(1.0 - roi.y).toFloat()
    )
}

@Composable
private fun SavedCaptureLabCard(
    capture: SwingLabSavedCapture,
    selected: Boolean,
    busy: Boolean,
    analyzed: Boolean,
    missedSwing: Boolean,
    onMarkMissed: (String) -> Unit,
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
            if (analyzed) {
                OutlinedButton(
                    onClick = { onMarkMissed(capture.captureId) },
                    enabled = !missedSwing
                ) {
                    Text(
                        if (missedSwing) "Missed real swing recorded"
                        else "Detector missed a real swing in this video"
                    )
                }
            }
        }
    }
}

@Composable
private fun SwingLabReviewPanel(
    review: com.golfcam.app.data.swing.SwingLabReviewSession,
    persistenceError: String?,
    onPrevious: () -> Unit,
    onSkip: () -> Unit,
    onClose: () -> Unit,
    onLabel: (SwingLabDeveloperLabel) -> Unit,
    onValidateBallState: () -> Unit,
    onMarkMissed: (String) -> Unit
) {
    val item = review.current ?: return
    val preview = swingLabReviewPreview(item)
    Text("Swing Review", style = MaterialTheme.typography.headlineSmall)
    Text("${review.currentIndex + 1} of ${review.items.size}")
    key(item.stableId) { CandidateVideoPlayer(preview) }
    Text("Capture: ${formatLabCaptureDate(item.capturedAtMillis)} · ${item.captureId}")
    Text(swingLabCandidatePresentation(item.candidate))
    item.label?.let { Text("Current label: ${it.displayName}") }
    item.ballValidation?.let { BallValidationEvidence(it) }
        ?: OutlinedButton(onClick = onValidateBallState) { Text("Validate Ball State") }
    persistenceError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    swingLabCandidateLabels().forEach { label ->
            Button(onClick = { onLabel(label) }, modifier = Modifier.fillMaxWidth()) {
                Text(label.displayName)
            }
        }
    OutlinedButton(onClick = { onMarkMissed(item.captureId) }) {
        Text("Detector missed a real swing in this video")
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = onPrevious, enabled = review.currentIndex > 0) {
            Text("Previous")
        }
        OutlinedButton(onClick = onSkip) { Text("Next / Skip") }
        OutlinedButton(onClick = onClose) { Text("Close Review") }
    }
}

@Composable
private fun BallValidationEvidence(result: BallStateValidationResult) {
    HorizontalDivider()
    Text("Ball validator: ${result.classification}", style = MaterialTheme.typography.titleSmall)
    Text("Confidence: ${String.format(Locale.US, "%.2f", result.confidence)}")
    Text("Before: ${ballObservationPresentation(result.ballBefore)}")
    Text("After: ${ballObservationPresentation(result.ballAfter)}")
    result.displacementPixels?.let {
        Text("Displacement: ${String.format(Locale.US, "%.1f px", it)}")
    }
    Text("Reason: ${result.reason}")
    Text(
        "Frames: ${result.framesExamined} · validation: ${formatLabSeconds(result.processingDurationSeconds)}",
        style = MaterialTheme.typography.bodySmall
    )
}

@Composable
private fun BallEvaluationReport(report: BallValidatorEvaluationReport) {
    ElevatedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Ball validator evaluation", style = MaterialTheme.typography.titleSmall)
            Text("Evaluated real swings: ${report.evaluatedRealSwings}")
            Text("Evaluated practice swings: ${report.evaluatedPracticeSwings}")
            Text("REAL_SHOT correct: ${report.realShotCorrect}")
            Text("PRACTICE_SWING correct: ${report.practiceSwingCorrect}")
            Text("UNKNOWN: ${report.unknownCount}")
            Text("Incorrect: ${report.incorrectCount}")
            Text("Coverage: ${String.format(Locale.US, "%.1f%%", report.coverage * 100.0)}")
            Text("Expected \\ Predicted | REAL | PRACTICE | UNKNOWN")
            Text("REAL | ${report.realAsReal} | ${report.realAsPractice} | ${report.realAsUnknown}")
            Text("PRACTICE | ${report.practiceAsReal} | ${report.practiceAsPractice} | ${report.practiceAsUnknown}")
        }
    }
}

fun ballObservationPresentation(observation: BallObservation): String = if (!observation.visible) {
    "Ball not visible"
} else {
    String.format(
        Locale.US,
        "Ball visible at x=%.1f, y=%.1f (confidence %.2f)",
        observation.centerX,
        observation.centerY,
        observation.confidence
    )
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
            swingLabCandidateLabels().forEach { label ->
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
                CandidateVideoPlayer(preview)
                Button(onClick = onDismiss) { Text("Close Preview") }
            }
        }
    }
}

@Composable
private fun CandidateVideoPlayer(preview: SwingLabPreview) {
    if (!preview.available) {
        Text("Video unavailable", color = MaterialTheme.colorScheme.error)
        return
    }
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val player = remember(preview.stableId) {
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
    LaunchedEffect(preview.stableId) {
        Log.d(
            "GolfCamSwingLab",
            "Swing review item changed: capture/candidate=${preview.stableId.substringBefore('|')}" +
                "/${preview.candidateIndex}, source=${File(preview.localPath).name}, " +
                "preview=${preview.startSeconds}-${preview.endSeconds}"
        )
    }
    DisposableEffect(player, lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> player.play()
                Lifecycle.Event.ON_PAUSE -> player.pause()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            player.stop()
            player.release()
        }
    }
    AndroidView(
        modifier = Modifier.fillMaxWidth().height(360.dp),
        factory = { PlayerView(it).apply { this.player = player } },
        update = { view ->
            if (view.player !== player) view.player = player
        }
    )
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

fun swingLabCandidateLabels(): List<SwingLabDeveloperLabel> =
    SwingLabDeveloperLabel.entries.filter {
        it != SwingLabDeveloperLabel.CONTAINS_UNDETECTED_SWING
    }
