package com.golfcam.app.ui.screens

import android.graphics.Bitmap
import android.graphics.Matrix
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.util.Log
import com.golfcam.app.BuildConfig
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.runtime.produceState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.key
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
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
import com.golfcam.app.data.swing.DualViewBallValidatorEvaluationReport
import com.golfcam.app.data.swing.SwingLabBallValidation
import com.golfcam.app.data.swing.unavailableBallValidation
import com.golfcam.app.data.swing.fuseBallStateResults
import com.golfcam.app.data.swing.BallValidatorConfiguration
import com.golfcam.app.data.swing.mapNormalizedRoiToFittedContent
import com.golfcam.app.data.swing.synchronizedCandidateForDtl
import com.golfcam.app.data.swing.NormalizedRoi
import com.golfcam.app.data.swing.BallCameraView
import com.golfcam.app.data.swing.GolfBallDetectorBackend
import com.golfcam.app.data.swing.GolfBallDetection
import com.golfcam.app.data.swing.filterGolfBallDetectionsByCenter
import com.golfcam.app.data.swing.OnnxFrameDebugReport
import com.golfcam.app.data.swing.YoloRawPrediction
import com.golfcam.app.data.swing.SwingLabDeveloperLabel
import com.golfcam.app.data.swing.SwingLabNotSwingSubtype
import com.golfcam.app.data.swing.SwingLabReviewPreviewMode
import com.golfcam.app.data.swing.SwingLabReviewCameraRole
import com.golfcam.app.data.swing.SwingLabPreview
import com.golfcam.app.data.swing.SwingLabSavedCapture
import com.golfcam.app.data.swing.swingLabReviewPreview
import com.golfcam.app.data.swing.swingLabDtlReviewPreview
import com.golfcam.app.data.swing.swingLabReviewPlayerIdentity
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
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.window.Dialog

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
    onLabelReviewItem: (SwingLabDeveloperLabel, SwingLabNotSwingSubtype?) -> Unit,
    onExportVerifierDataset: () -> Unit,
    onVerifierAction: (String) -> Unit = {},
    onValidateReviewItemBallState: () -> Unit,
    onDebugOnnxFrame: (BallCameraView, Boolean) -> Unit,
    onEvaluateBallValidator: () -> Unit,
    onBallConfigurationChange: (BallCameraView, BallValidatorConfiguration) -> Unit,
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
            if (BuildConfig.DEBUG) {
                val assets = LocalContext.current.assets
                val hasModel = remember(assets) { "swing_verifier_v2.onnx" in assets.list("").orEmpty() }
                val hasFixtures = remember(assets) { "references.json" in assets.list("verifier_v2_fixtures").orEmpty() }
                Text("Swing Verifier v2 · advisory only")
                Text("Inference needs separately supplied weights. Fixture parity also requires private reference inputs.")
                Text("Device fixture parity: ${state.verifierParity}")
                OutlinedButton(onClick = { onVerifierAction("fixtures") }, enabled = hasModel && hasFixtures && state.verifierParity != "RUNNING") {
                    Text("Validate Swing Verifier v2 Fixtures")
                }
                OutlinedButton(onClick = { onVerifierAction("verify") }, enabled = hasModel && state.verifierRunningId == null) {
                    Text("Verify All Motion Candidates (Face-On)")
                }
                state.verifierRunningId?.let { Text("Verifying $it") }
                OutlinedButton(onClick = { onVerifierAction("evaluate") }) {
                    Text("Evaluate Swing Verifier v2 Against Labels")
                }
                state.verifierEvaluation.forEach { report ->
                    SelectionContainer {
                        Column {
                            Text("${report.cohort}: ${report.eligibleCandidates} eligible candidates / ${report.captureGroups} capture groups")
                            Text("TP ${report.tp} · TN ${report.tn} · FP ${report.fp} · FN ${report.fn}")
                            Text("Accuracy ${report.accuracy}; SWING precision ${report.swingPrecision}; SWING recall ${report.swingRecall}; NOT_SWING recall ${report.notSwingRecall}; F1 ${report.f1}")
                            report.errors.forEach { error -> Text("${error.error}: ${error.candidateId} · capture ${error.captureId} · ${error.humanLabel} · P(SWING)=${error.probability} · motion=${error.motionScore}") }
                        }
                    }
                }
            }
            Text(
                "Debug-only batch analysis and validation dataset review.",
                style = MaterialTheme.typography.bodySmall
            )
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
            Button(
                onClick = onExportVerifierDataset,
                enabled = counts.reviewed > 0 && !state.verifierExportRunning
            ) {
                Text(if (state.verifierExportRunning) "Exporting Training Set..."
                    else "Export Swing Verifier Training Set")
            }
            if (state.verifierExportRunning) LinearProgressIndicator(Modifier.fillMaxWidth())
            state.verifierExportResult?.let { result ->
                Text(
                    "Exported ${result.includedSamples} training samples and " +
                        "${result.framesWritten} frames to ${result.directoryPath}",
                    style = MaterialTheme.typography.bodySmall
                )
            }
            BallDetectorControls(
                "Face-On detector", state.ballValidatorConfiguration,
                onChange = { onBallConfigurationChange(BallCameraView.FACE_ON, it) }
            )
            BallRoiEditor(
                "Face-On ball search region",
                state.ballValidatorConfiguration.roi,
                onChange = { onBallConfigurationChange(
                    BallCameraView.FACE_ON, state.ballValidatorConfiguration.copy(roi = it)
                ) }
            )
            BallDetectorControls(
                "DTL detector", state.dtlBallValidatorConfiguration,
                onChange = { onBallConfigurationChange(BallCameraView.DTL, it) }
            )
            BallRoiEditor(
                "DTL ball search region",
                state.dtlBallValidatorConfiguration.roi,
                onChange = { onBallConfigurationChange(
                    BallCameraView.DTL, state.dtlBallValidatorConfiguration.copy(roi = it)
                ) }
            )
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
private fun BallRoiEditor(
    title: String,
    roi: NormalizedRoi,
    onChange: (NormalizedRoi) -> Unit,
    preview: @Composable (NormalizedRoi) -> Unit = { }
) {
    var draft by remember(roi) { mutableStateOf(roi) }
    Text(title, style = MaterialTheme.typography.titleSmall)
    preview(draft)
    Text(
        String.format(Locale.US, "x %.2f · y %.2f · width %.2f · height %.2f",
            draft.x, draft.y, draft.width, draft.height),
        style = MaterialTheme.typography.bodySmall
    )
    Text("X", style = MaterialTheme.typography.labelSmall)
    Slider(
        value = draft.x.toFloat(),
        onValueChange = {
            draft = draft.copy(x = it.toDouble().coerceAtMost(1.0 - draft.width))
        },
        onValueChangeFinished = { onChange(draft) },
        valueRange = 0f..(1.0 - draft.width).toFloat()
    )
    Text("Y", style = MaterialTheme.typography.labelSmall)
    Slider(
        value = draft.y.toFloat(),
        onValueChange = {
            draft = draft.copy(y = it.toDouble().coerceAtMost(1.0 - draft.height))
        },
        onValueChangeFinished = { onChange(draft) },
        valueRange = 0f..(1.0 - draft.height).toFloat()
    )
    Text("Width", style = MaterialTheme.typography.labelSmall)
    Slider(
        value = draft.width.toFloat(),
        onValueChange = {
            draft = draft.copy(width = it.toDouble().coerceAtMost(1.0 - draft.x))
        },
        onValueChangeFinished = { onChange(draft) },
        valueRange = 0.05f..(1.0 - draft.x).toFloat()
    )
    Text("Height", style = MaterialTheme.typography.labelSmall)
    Slider(
        value = draft.height.toFloat(),
        onValueChange = {
            draft = draft.copy(height = it.toDouble().coerceAtMost(1.0 - draft.y))
        },
        onValueChangeFinished = { onChange(draft) },
        valueRange = 0.05f..(1.0 - draft.y).toFloat()
    )
}

@Composable
private fun BallDetectorControls(
    title: String,
    configuration: BallValidatorConfiguration,
    onChange: (BallValidatorConfiguration) -> Unit
) {
    var confidence by remember(configuration.minimumDetectionConfidence) {
        mutableStateOf(configuration.minimumDetectionConfidence)
    }
    var nms by remember(configuration.nmsIouThreshold) { mutableStateOf(configuration.nmsIouThreshold) }
    Text(title, style = MaterialTheme.typography.titleSmall)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        GolfBallDetectorBackend.entries.forEach { backend ->
            val selected = configuration.backend == backend
            OutlinedButton(
                onClick = { onChange(configuration.copy(backend = backend)) },
                enabled = !selected
            ) { Text(if (backend == GolfBallDetectorBackend.ONNX_YOLO) "ONNX YOLO" else "Legacy blob") }
        }
    }
    Text("Minimum confidence: ${String.format(Locale.US, "%.2f", confidence)}")
    Slider(
        value = confidence,
        onValueChange = { confidence = it },
        onValueChangeFinished = { onChange(configuration.copy(minimumDetectionConfidence = confidence)) },
        valueRange = 0.01f..0.90f
    )
    Text("NMS IoU: ${String.format(Locale.US, "%.2f", nms)}")
    Slider(
        value = nms,
        onValueChange = { nms = it },
        onValueChangeFinished = { onChange(configuration.copy(nmsIouThreshold = nms)) },
        valueRange = 0.10f..0.90f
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
fun SwingLabReviewWorkspace(
    review: com.golfcam.app.data.swing.SwingLabReviewSession,
    labelSaving: Boolean,
    persistenceError: String?,
    faceConfiguration: BallValidatorConfiguration,
    dtlConfiguration: BallValidatorConfiguration,
    onPrevious: () -> Unit,
    onSkip: () -> Unit,
    onClose: () -> Unit,
    onReviewAllAgain: () -> Unit,
    onLabel: (SwingLabDeveloperLabel, SwingLabNotSwingSubtype?) -> Unit,
    onValidateBallState: () -> Unit,
    onDebugOnnxFrame: (BallCameraView, Boolean) -> Unit,
    onnxDebugRunning: Boolean,
    onnxDebugView: BallCameraView?,
    onnxDebugReport: OnnxFrameDebugReport?,
    onBallConfigurationChange: (BallCameraView, BallValidatorConfiguration) -> Unit,
    onMarkMissed: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    if (review.complete) {
        SwingLabReviewComplete(
            review = review,
            onReviewAllAgain = onReviewAllAgain,
            onClose = onClose,
            modifier = modifier
        )
        return
    }
    val item = review.current ?: return
    val facePreview = swingLabReviewPreview(item)
    val dtlPreview = swingLabDtlReviewPreview(item)
    var previewMode by rememberSaveable {
        mutableStateOf(SwingLabReviewPreviewMode.FACE_ON)
    }
    var showAdvanced by rememberSaveable(item.stableId) { mutableStateOf(false) }
    var subtype by rememberSaveable(item.stableId) { mutableStateOf(item.notSwingSubtype) }
    val reviewed = review.items.count { it.label != null }
    val remaining = review.items.size - reviewed
    val facePlayerIdentity = swingLabReviewPlayerIdentity(
        item, facePreview, previewMode, SwingLabReviewCameraRole.FACE_ON
    )
    val dtlPlayerIdentity = dtlPreview?.let {
        swingLabReviewPlayerIdentity(item, it, previewMode, SwingLabReviewCameraRole.DTL)
    }
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val facePlayerController = remember {
        SwingLabReviewPlayerController(
            context,
            SwingLabReviewCameraRole.FACE_ON,
            ::swingLabPlayerLog
        )
    }
    val dtlPlayerController = remember {
        SwingLabReviewPlayerController(
            context,
            SwingLabReviewCameraRole.DTL,
            ::swingLabPlayerLog
        )
    }
    LaunchedEffect(facePlayerIdentity, facePreview.available, previewMode) {
        if (previewMode != SwingLabReviewPreviewMode.DTL) {
            facePlayerController.loadCandidate(
                SwingLabPlayerRequest(
                    item.captureId,
                    facePreview,
                    facePlayerIdentity,
                    previewMode,
                    SwingLabReviewCameraRole.FACE_ON
                )
            )
        } else {
            facePlayerController.release("face_not_active_in_dtl_mode")
        }
    }
    LaunchedEffect(dtlPlayerIdentity, dtlPreview?.available, previewMode) {
        if (previewMode != SwingLabReviewPreviewMode.FACE_ON &&
            dtlPreview != null && dtlPlayerIdentity != null
        ) {
            dtlPlayerController.loadCandidate(
                SwingLabPlayerRequest(
                    item.captureId,
                    dtlPreview,
                    dtlPlayerIdentity,
                    previewMode,
                    SwingLabReviewCameraRole.DTL
                )
            )
        } else {
            dtlPlayerController.release("dtl_not_active_or_unavailable")
        }
    }
    DisposableEffect(lifecycleOwner, facePlayerController, dtlPlayerController) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    facePlayerController.resume()
                    dtlPlayerController.resume()
                }
                Lifecycle.Event.ON_PAUSE -> {
                    facePlayerController.pause()
                    dtlPlayerController.pause()
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            facePlayerController.release("review_screen_disposed")
            dtlPlayerController.release("review_screen_disposed")
        }
    }

    Column(
        modifier.fillMaxSize().padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(
                "Candidate ${review.currentIndex + 1} of ${review.items.size}",
                style = MaterialTheme.typography.titleLarge
            )
            Text("Reviewed $reviewed | Remaining $remaining", style = MaterialTheme.typography.labelMedium)
        }
        Text(
            "${formatLabCaptureDate(item.capturedAtMillis)} | ${item.captureId}",
            style = MaterialTheme.typography.bodySmall
        )
        Text(swingLabCandidatePresentation(item.candidate), style = MaterialTheme.typography.bodySmall)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            SwingLabReviewPreviewMode.entries.forEach { mode ->
                OutlinedButton(
                    onClick = { previewMode = mode },
                    enabled = mode != previewMode &&
                        (mode == SwingLabReviewPreviewMode.FACE_ON || dtlPreview != null)
                ) { Text(mode.displayName) }
            }
        }
        Box(Modifier.fillMaxWidth().weight(1f)) {
            when (previewMode) {
                SwingLabReviewPreviewMode.FACE_ON -> SwingLabReviewPlayerSurface(
                    facePlayerController,
                    Modifier.fillMaxSize()
                )
                SwingLabReviewPreviewMode.DTL -> if (dtlPreview != null) {
                    SwingLabReviewPlayerSurface(dtlPlayerController, Modifier.fillMaxSize())
                } else Text("Video unavailable: DTL source is missing")
                SwingLabReviewPreviewMode.BOTH -> Row(
                    Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    SwingLabReviewPlayerSurface(
                        facePlayerController,
                        Modifier.weight(1f).fillMaxSize()
                    )
                    if (dtlPreview != null) {
                        SwingLabReviewPlayerSurface(
                            dtlPlayerController,
                            Modifier.weight(1f).fillMaxSize()
                        )
                    } else {
                        Text("DTL video unavailable", modifier = Modifier.weight(1f))
                    }
                }
            }
        }
        if (item.verifierEnabled) {
            Text("Swing Verifier v2", style = MaterialTheme.typography.labelLarge)
            val prediction = item.verifierPrediction
            if (prediction == null) Text("Generating independent prediction…")
            else if (prediction.error != null) Text("VERIFIER_ERROR: ${prediction.error}", color = MaterialTheme.colorScheme.error)
            else {
                val confidence = if (prediction.predictedClass == "SWING") prediction.probability!! else 1 - prediction.probability!!
                Text("${prediction.predictedClass.replace('_', ' ')} · ${(confidence * 100).roundToInt()}% · ${prediction.cohort}")
            }
        }
        Text("Ball state: ${ballAssessmentPresentation(item)}", style = MaterialTheme.typography.labelLarge)
        if (item.label == null) Text("Human label: Unlabeled")
        item.label?.let { label ->
            Text(
                "Human label: ${label.displayName}" +
                    (item.notSwingSubtype?.let { " (${it.displayName})" } ?: ""),
                style = MaterialTheme.typography.bodySmall
            )
        }
        persistenceError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedButton(
                onClick = onPrevious,
                enabled = review.currentIndex > 0 && !labelSaving,
                modifier = Modifier.weight(1f)
            ) { Text("Previous") }
            OutlinedButton(
                onClick = onSkip,
                enabled = !labelSaving,
                modifier = Modifier.weight(1f)
            ) { Text("Next / Skip") }
            OutlinedButton(
                onClick = { showAdvanced = true }, modifier = Modifier.weight(1f)
            ) { Text("Advanced") }
            OutlinedButton(onClick = onClose) { Text("Close") }
        }
        swingLabCandidateLabels().chunked(3).forEach { labels ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                labels.forEach { label ->
                    Button(
                        onClick = {
                            onLabel(
                                label,
                                subtype.takeIf { label == SwingLabDeveloperLabel.NOT_A_SWING }
                            )
                        },
                        modifier = Modifier.weight(1f),
                        enabled = !labelSaving && (!item.verifierEnabled || item.verifierPrediction != null)
                    ) {
                        Text(label.name.replace('_', ' '), style = MaterialTheme.typography.labelSmall)
                    }
                }
                repeat(3 - labels.size) { Box(Modifier.weight(1f)) }
            }
        }
        if (labelSaving) Text("Saving label…", style = MaterialTheme.typography.bodySmall)
    }

    if (showAdvanced) Dialog(onDismissRequest = { showAdvanced = false }) {
        ElevatedCard(Modifier.fillMaxSize().padding(12.dp)) {
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("Advanced / Debug", style = MaterialTheme.typography.headlineSmall)
                item.verifierPrediction?.let { prediction ->
                    SelectionContainer { Text("Swing Verifier v2 (advisory)\nP(SWING)=${prediction.probability}\n" +
                        "Threshold=0.50; parity=${prediction.parityStatus}\n${prediction.cohort}\n" +
                        "Predicted ${prediction.inferenceTimestamp}\nModel ${prediction.modelSha256}\n" +
                        "${prediction.preprocessingVersion}\n${prediction.samplingVersion}\n" +
                        "Frame extraction ${prediction.timing.extractionMs} ms; preprocessing ${prediction.timing.preprocessingMs} ms; " +
                        "ONNX ${prediction.timing.inferenceMs} ms; postprocessing ${prediction.timing.postprocessingMs} ms; total ${prediction.timing.totalMs} ms") }
                }
                Text("Optional NOT_A_SWING subtype", style = MaterialTheme.typography.titleSmall)
                SwingLabNotSwingSubtype.entries.chunked(3).forEach { subtypes ->
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        subtypes.forEach { value ->
                            OutlinedButton(onClick = { subtype = value }, enabled = subtype != value) {
                                Text(value.displayName)
                            }
                        }
                    }
                }
                OutlinedButton(onClick = { subtype = null }, enabled = subtype != null) { Text("Clear subtype") }
                item.ballValidation?.let { BallValidationEvidence(it) }
                    ?: OutlinedButton(onClick = onValidateBallState) { Text("Validate Ball State") }
                DualViewRoiPreview(
                    item, faceConfiguration, dtlConfiguration, onBallConfigurationChange,
                    onnxDebugView, onnxDebugReport
                )
                Text("ONNX ball inference requires separately supplied golfball_v1.onnx")
                Text("Raw ONNX parity", style = MaterialTheme.typography.titleSmall)
                BallCameraView.entries.forEach { view ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = { onDebugOnnxFrame(view, false) }, enabled = !onnxDebugRunning
                        ) { Text("Debug ${if (view == BallCameraView.FACE_ON) "Face-On" else "DTL"}") }
                        OutlinedButton(
                            onClick = { onDebugOnnxFrame(view, true) }, enabled = !onnxDebugRunning
                        ) { Text("Ignore ROI") }
                    }
                }
                if (onnxDebugRunning) LinearProgressIndicator(Modifier.fillMaxWidth())
                onnxDebugReport?.let { report -> OnnxDebugReport(report) }
                Text("Candidate JSON", style = MaterialTheme.typography.titleSmall)
                SelectionContainer {
                    Text(
                        """{"captureId":"${item.captureId}","candidateIndex":${item.candidateIndex},"startSeconds":${item.candidate.startSeconds},"endSeconds":${item.candidate.endSeconds},"peakMotionSeconds":${item.candidate.peakMotionSeconds},"motionScore":${item.candidate.score}}""",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                OutlinedButton(onClick = { onMarkMissed(item.captureId) }) {
                    Text("Detector missed a real swing in this video")
                }
                Button(onClick = { showAdvanced = false }) { Text("Close Advanced") }
            }
        }
    }
}

@Composable
private fun SwingLabReviewComplete(
    review: com.golfcam.app.data.swing.SwingLabReviewSession,
    onReviewAllAgain: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier
) {
    val reviewed = review.items.count { it.label != null }
    val remaining = review.items.size - reviewed
    Column(
        modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.Center
    ) {
        Text("Review complete", style = MaterialTheme.typography.headlineMedium)
        Text("Reviewed: $reviewed")
        Text("Remaining: $remaining")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = onReviewAllAgain) { Text("Review All Again") }
            OutlinedButton(onClick = onClose) { Text("Close") }
        }
    }
}

fun ballAssessmentPresentation(item: com.golfcam.app.data.swing.SwingLabReviewItem): String {
    val validation = item.ballValidation ?: return "NOT EVALUATED"
    if (!validation.result.ballBefore.visible && validation.dtlResult?.ballBefore?.visible != true) {
        return "NO BALL DETECTED"
    }
    return (validation.combinedResult?.classification ?: validation.result.classification).name
}

@Composable
private fun SwingLabReviewPanel(
    review: com.golfcam.app.data.swing.SwingLabReviewSession,
    persistenceError: String?,
    faceConfiguration: BallValidatorConfiguration,
    dtlConfiguration: BallValidatorConfiguration,
    onPrevious: () -> Unit,
    onSkip: () -> Unit,
    onClose: () -> Unit,
    onLabel: (SwingLabDeveloperLabel) -> Unit,
    onValidateBallState: () -> Unit,
    onDebugOnnxFrame: (BallCameraView, Boolean) -> Unit,
    onnxDebugRunning: Boolean,
    onnxDebugView: BallCameraView?,
    onnxDebugReport: OnnxFrameDebugReport?,
    onBallConfigurationChange: (BallCameraView, BallValidatorConfiguration) -> Unit,
    onMarkMissed: (String) -> Unit
) {
    val item = review.current ?: return
    val preview = swingLabReviewPreview(item)
    Text("Swing Review", style = MaterialTheme.typography.headlineSmall)
    Text("${review.currentIndex + 1} of ${review.items.size}")
    key(item.stableId) {
        CandidateVideoPlayer(preview, Modifier.fillMaxWidth().height(360.dp))
    }
    DualViewRoiPreview(
        item, faceConfiguration, dtlConfiguration, onBallConfigurationChange,
        onnxDebugView, onnxDebugReport
    )
    Text("Capture: ${formatLabCaptureDate(item.capturedAtMillis)} · ${item.captureId}")
    Text(swingLabCandidatePresentation(item.candidate))
    item.label?.let { Text("Current label: ${it.displayName}") }
    item.ballValidation?.let { BallValidationEvidence(it) }
        ?: OutlinedButton(onClick = onValidateBallState) { Text("Validate Ball State") }
    Text("ONNX ball inference requires separately supplied golfball_v1.onnx")
                Text("Raw ONNX parity", style = MaterialTheme.typography.titleSmall)
    BallCameraView.entries.forEach { view ->
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = { onDebugOnnxFrame(view, false) },
                enabled = !onnxDebugRunning
            ) { Text("Debug ${if (view == BallCameraView.FACE_ON) "Face-On" else "DTL"} Frame") }
            OutlinedButton(
                onClick = { onDebugOnnxFrame(view, true) },
                enabled = !onnxDebugRunning
            ) { Text("Ignore ROI") }
        }
    }
    if (onnxDebugRunning) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
        Text("Debugging ${onnxDebugView ?: "ONNX"} representative PRE frame…")
    }
    onnxDebugReport?.let { report -> OnnxDebugReport(report) }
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
private fun OnnxDebugReport(report: OnnxFrameDebugReport) {
    val transform = report.transform
    ElevatedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text("Raw ONNX frame report", style = MaterialTheme.typography.titleSmall)
            Text("Model input: FULL FRAME")
            Text("Filter mode: ${if (report.ignoreRoi) "ROI ignored" else "center inside ROI"}")
            Text("Timestamp: ${String.format(Locale.US, "%.3f s", report.timestampSeconds)}")
            Text("Source: ${report.sourceWidth} × ${report.sourceHeight}")
            Text(
                "ROI px: ${report.searchRoiPixels.left},${report.searchRoiPixels.top} to " +
                    "${report.searchRoiPixels.right},${report.searchRoiPixels.bottom} " +
                    "(${report.searchRoiPixels.right - report.searchRoiPixels.left} x " +
                    "${report.searchRoiPixels.bottom - report.searchRoiPixels.top})"
            )
            Text(
                String.format(
                    Locale.US, "Letterbox: scale %.6f · padding L/T/R/B %d/%d/%d/%d",
                    transform.scale, transform.paddingLeft, transform.paddingTop,
                    transform.paddingRight, transform.paddingBottom
                )
            )
            Text("Tensor: ${report.tensorShape.contentToString()}")
            Text(
                String.format(
                    Locale.US, "Tensor min/max/mean: %.6f / %.6f / %.6f",
                    report.tensorMinimum, report.tensorMaximum, report.tensorMean
                )
            )
            Text("Output: ${report.outputShape.contentToString()}")
            Text("Model: ${report.model.assetBytes} bytes · SHA-256 ${report.model.sha256}")
            Text(
                "Input ${report.model.inputName} ${report.model.inputType} " +
                    report.model.inputShape.contentToString()
            )
            Text(
                "Output ${report.model.outputName} ${report.model.outputType} " +
                    report.model.outputShape.contentToString()
            )
            Text(
                String.format(Locale.US, "Maximum raw confidence: %.8f", report.maximumRawConfidence)
            )
            Text("Boxes before/after NMS: ${report.boxesBeforeNms}/${report.boxesAfterNms}")
            Text("Full-frame detections: ${report.fullFrameDetections.size}")
            Text("Inside ROI: ${report.insideRoiDetections.size}")
            Text("Retained by this mode: ${report.retainedDetections.size}")
            Text(
                report.selectedDetection?.let {
                    "Selected ball: confidence ${String.format(Locale.US, "%.6f", it.confidence)}"
                } ?: "Selected ball: none"
            )
            Text("Top 10 raw predictions", style = MaterialTheme.typography.labelLarge)
            report.topRawPredictions.forEach { Text(rawPredictionPresentation(it)) }
            Text("Top predictions after threshold", style = MaterialTheme.typography.labelLarge)
            if (report.topThresholdPredictions.isEmpty()) Text("None")
            report.topThresholdPredictions.forEach { Text(rawPredictionPresentation(it)) }
            Text(
                String.format(
                    Locale.US, "Timing P/I/Post/ROI/Total: %.1f / %.1f / %.1f / %.3f / %.1f ms",
                    report.timing.preprocessMilliseconds, report.timing.inferenceMilliseconds,
                    report.timing.postprocessMilliseconds, report.timing.roiFilteringMilliseconds,
                    report.timing.totalMilliseconds
                )
            )
            Text("Saved: ${report.savedFrameDirectory}")
        }
    }
}

private fun rawPredictionPresentation(value: YoloRawPrediction) = String.format(
    Locale.US, "#%d cx=%.3f cy=%.3f w=%.3f h=%.3f conf=%.8f",
    value.index, value.centerX, value.centerY, value.width, value.height, value.confidence
)

@Composable
private fun DualViewRoiPreview(
    item: com.golfcam.app.data.swing.SwingLabReviewItem,
    faceConfiguration: BallValidatorConfiguration,
    dtlConfiguration: BallValidatorConfiguration,
    onBallConfigurationChange: (BallCameraView, BallValidatorConfiguration) -> Unit,
    onnxDebugView: BallCameraView?,
    onnxDebugReport: OnnxFrameDebugReport?
) {
    val faceTimestamp = (item.candidate.startSeconds - 0.5)
        .coerceIn(0.0, item.sourceDurationSeconds)
    Text("FACE-ON representative PRE frame", style = MaterialTheme.typography.labelLarge)
    BallDetectorControls("Face-On detector", faceConfiguration) {
        onBallConfigurationChange(BallCameraView.FACE_ON, it)
    }
    BallRoiEditor(
        "Face-On ball search region",
        faceConfiguration.roi,
        { onBallConfigurationChange(BallCameraView.FACE_ON, faceConfiguration.copy(roi = it)) }
    ) { draft ->
        val report = onnxDebugReport.takeIf { onnxDebugView == BallCameraView.FACE_ON }
        val validation = item.ballValidation?.result
        VideoRoiFrame(
            item.facePath, faceTimestamp, draft, item.ballValidation?.result?.ballBefore,
            report?.fullFrameDetections ?: validation?.representativeFullFrameDetections.orEmpty(),
            report?.selectedDetection ?: validation?.representativeSelectedDetection
        )
    }
    Text("DTL representative synchronized PRE frame", style = MaterialTheme.typography.labelLarge)
    BallDetectorControls("DTL detector", dtlConfiguration) {
        onBallConfigurationChange(BallCameraView.DTL, it)
    }
    val dtlCandidate = synchronizedCandidateForDtl(
        item.candidate,
        item.faceRecordingStartedAtSeconds,
        item.dtlRecordingStartedAtSeconds
    )
    BallRoiEditor(
        "DTL ball search region",
        dtlConfiguration.roi,
        { onBallConfigurationChange(BallCameraView.DTL, dtlConfiguration.copy(roi = it)) }
    ) { draft ->
        when {
            item.dtlPath == null -> Text("DTL video unavailable")
            dtlCandidate == null -> Text("DTL timing metadata unavailable")
            item.dtlDurationSeconds == null -> Text("DTL duration unavailable")
            else -> VideoRoiFrame(
                item.dtlPath,
                (dtlCandidate.startSeconds - 0.5).coerceIn(0.0, item.dtlDurationSeconds),
                draft,
                item.ballValidation?.dtlResult?.ballBefore,
                onnxDebugReport.takeIf { onnxDebugView == BallCameraView.DTL }
                    ?.fullFrameDetections
                    ?: item.ballValidation?.dtlResult?.representativeFullFrameDetections.orEmpty(),
                onnxDebugReport.takeIf { onnxDebugView == BallCameraView.DTL }
                    ?.selectedDetection
                    ?: item.ballValidation?.dtlResult?.representativeSelectedDetection
            )
        }
    }
}

@Composable
private fun VideoRoiFrame(
    path: String,
    timestampSeconds: Double,
    roi: NormalizedRoi,
    observation: BallObservation? = null,
    allDetections: List<GolfBallDetection> = emptyList(),
    selectedDetection: GolfBallDetection? = null
) {
    val bitmap by produceState<Bitmap?>(null, path, timestampSeconds) {
        value = withContext(Dispatchers.IO) { loadRepresentativeFrame(path, timestampSeconds) }
    }
    val frame = bitmap
    DisposableEffect(frame) { onDispose { frame?.recycle() } }
    if (frame == null) {
        Text("Representative frame unavailable", color = MaterialTheme.colorScheme.error)
        return
    }
    Box(Modifier.fillMaxWidth().height(180.dp)) {
        Image(
            bitmap = frame.asImageBitmap(),
            contentDescription = "Ball search ROI preview",
            modifier = Modifier.fillMaxSize(),
            contentScale = ContentScale.Fit
        )
        Canvas(Modifier.fillMaxSize()) {
            val mapped = mapNormalizedRoiToFittedContent(
                roi,
                frame.width,
                frame.height,
                size.width,
                size.height
            )
            drawRect(
                color = Color.Red,
                topLeft = androidx.compose.ui.geometry.Offset(mapped.left, mapped.top),
                size = androidx.compose.ui.geometry.Size(mapped.width, mapped.height),
                style = Stroke(width = 3.dp.toPx())
            )
            allDetections.forEach { value ->
                val box = value.boundingBox
                val detection = mapNormalizedRoiToFittedContent(
                    NormalizedRoi(
                        box.left.toDouble(), box.top.toDouble(),
                        (box.right - box.left).toDouble(), (box.bottom - box.top).toDouble()
                    ), frame.width, frame.height, size.width, size.height
                )
                val selected = value == selectedDetection
                drawRect(
                    color = if (selected) Color.Green else Color.Yellow,
                    topLeft = androidx.compose.ui.geometry.Offset(detection.left, detection.top),
                    size = androidx.compose.ui.geometry.Size(detection.width, detection.height),
                    style = Stroke(width = (if (selected) 4 else 2).dp.toPx())
                )
            }
            observation?.boundingBox?.let { box ->
                val detection = mapNormalizedRoiToFittedContent(
                    NormalizedRoi(
                        box.left.toDouble(), box.top.toDouble(),
                        (box.right - box.left).toDouble(), (box.bottom - box.top).toDouble()
                    ), frame.width, frame.height, size.width, size.height
                )
                drawRect(
                    color = Color.Green,
                    topLeft = androidx.compose.ui.geometry.Offset(detection.left, detection.top),
                    size = androidx.compose.ui.geometry.Size(detection.width, detection.height),
                    style = Stroke(width = 3.dp.toPx())
                )
                drawCircle(
                    color = Color.Green,
                    radius = 5.dp.toPx(),
                    center = androidx.compose.ui.geometry.Offset(
                        detection.left + detection.width / 2f,
                        detection.top + detection.height / 2f
                    )
                )
            }
        }
    }
    Text(
        String.format(Locale.US, "X %.0f%% · Y %.0f%% · Width %.0f%% · Height %.0f%%",
            roi.x * 100, roi.y * 100, roi.width * 100, roi.height * 100),
        style = MaterialTheme.typography.bodySmall
    )
    observation?.let {
        Text(
            if (it.visible) "Golfball ${String.format(Locale.US, "%.2f", it.confidence)} · ${it.backend}"
            else "No confident Golfball · ${it.backend}",
            style = MaterialTheme.typography.bodySmall
        )
    }
    if (allDetections.isNotEmpty() || selectedDetection != null) {
        val inside = filterGolfBallDetectionsByCenter(allDetections, roi)
        Text(
            "Full-frame detections: ${allDetections.size} · Inside ROI: ${inside.size} · " +
                "Selected ball: ${selectedDetection?.let {
                    String.format(Locale.US, "%.3f", it.confidence)
                } ?: "none"}",
            style = MaterialTheme.typography.bodySmall
        )
    }
}

private fun loadRepresentativeFrame(path: String, timestampSeconds: Double): Bitmap? {
    val source = File(path)
    if (!source.isFile || !source.canRead()) return null
    val retriever = MediaMetadataRetriever()
    return try {
        retriever.setDataSource(path)
        val width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
            ?.toIntOrNull()?.takeIf { it > 0 } ?: 640
        val height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
            ?.toIntOrNull()?.takeIf { it > 0 } ?: 360
        val targetWidth = width
        val targetHeight = (height * targetWidth.toDouble() / width).roundToInt().coerceAtLeast(1)
        val timestampUs = (timestampSeconds * 1_000_000.0).roundToLong()
        val raw = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            retriever.getScaledFrameAtTime(
                timestampUs,
                MediaMetadataRetriever.OPTION_CLOSEST,
                targetWidth,
                targetHeight
            )
        } else retriever.getFrameAtTime(timestampUs, MediaMetadataRetriever.OPTION_CLOSEST)
        val rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
            ?.toFloatOrNull() ?: 0f
        if (raw == null || rotation == 0f) raw else Bitmap.createBitmap(
            raw,
            0,
            0,
            raw.width,
            raw.height,
            Matrix().apply { postRotate(rotation) },
            true
        ).also { if (it !== raw) raw.recycle() }
    } catch (_: Exception) {
        null
    } finally {
        retriever.release()
    }
}

@Composable
private fun BallValidationEvidence(validation: SwingLabBallValidation) {
    val dtl = validation.dtlResult ?: unavailableBallValidation("DTL result unavailable")
    val combined = validation.combinedResult ?: fuseBallStateResults(validation.result, dtl)
    HorizontalDivider()
    Text("Face-On", style = MaterialTheme.typography.titleSmall)
    CameraBallValidationEvidence(validation.result)
    Text("DTL", style = MaterialTheme.typography.titleSmall)
    CameraBallValidationEvidence(dtl)
    Text("Combined: ${combined.classification}", style = MaterialTheme.typography.titleSmall)
    Text("Confidence: ${String.format(Locale.US, "%.2f", combined.confidence)}")
    Text("Reason: ${combined.reason}")
    Text(
        "Combined validation: ${formatLabSeconds(combined.processingDurationSeconds)}",
        style = MaterialTheme.typography.bodySmall
    )
}

@Composable
private fun CameraBallValidationEvidence(result: BallStateValidationResult) {
    Text("Backend: ${result.backend}")
    Text("${result.classification} · confidence ${String.format(Locale.US, "%.2f", result.confidence)}")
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
    if (result.frameTimings.isNotEmpty()) {
        Text(
            String.format(
                Locale.US, "Total preprocess / inference / postprocess / ROI: %.1f / %.1f / %.1f / %.3f ms",
                result.frameTimings.sumOf { it.preprocessMilliseconds },
                result.frameTimings.sumOf { it.inferenceMilliseconds },
                result.frameTimings.sumOf { it.postprocessMilliseconds },
                result.frameTimings.sumOf { it.roiFilteringMilliseconds }
            ),
            style = MaterialTheme.typography.bodySmall
        )
        result.frameTimings.forEachIndexed { index, timing ->
            Text(
                String.format(
                    Locale.US, "Frame %d P/I/Post/ROI/Total: %.1f / %.1f / %.1f / %.3f / %.1f ms",
                    index + 1, timing.preprocessMilliseconds, timing.inferenceMilliseconds,
                    timing.postprocessMilliseconds, timing.roiFilteringMilliseconds,
                    timing.totalMilliseconds
                ),
                style = MaterialTheme.typography.labelSmall
            )
        }
    }
    Text(
        String.format(
            Locale.US, "Extraction / temporal aggregation: %.1f / %.1f ms",
            result.extractionMilliseconds, result.temporalAggregationMilliseconds
        ),
        style = MaterialTheme.typography.bodySmall
    )
}

@Composable
private fun BallEvaluationReport(report: DualViewBallValidatorEvaluationReport) {
    ElevatedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Ball validator evaluation", style = MaterialTheme.typography.titleSmall)
            BallViewEvaluationReport("Face-On", report.faceOn)
            HorizontalDivider()
            BallViewEvaluationReport("DTL", report.dtl)
            HorizontalDivider()
            BallViewEvaluationReport("Combined", report.combined)
        }
    }
}

@Composable
private fun BallViewEvaluationReport(title: String, report: BallValidatorEvaluationReport) {
            Text(title, style = MaterialTheme.typography.labelLarge)
            Text("Evaluated real swings: ${report.evaluatedRealSwings}")
            Text("Evaluated practice swings: ${report.evaluatedPracticeSwings}")
            Text("REAL_SHOT correct: ${report.realShotCorrect}")
            Text("PRACTICE_SWING correct: ${report.practiceSwingCorrect}")
            Text("UNKNOWN: ${report.unknownCount}")
            Text("Incorrect: ${report.incorrectCount}")
            Text("Conflicts: ${report.conflicts}")
            Text("PRE ball found / not found: ${report.preBallFound} / ${report.preBallNotFound}")
            Text("Real-shot accuracy: ${String.format(Locale.US, "%.1f%%", report.realShotAccuracy * 100.0)}")
            Text("Practice-swing accuracy: ${String.format(Locale.US, "%.1f%%", report.practiceSwingAccuracy * 100.0)}")
            Text("Overall accuracy: ${String.format(Locale.US, "%.1f%%", report.overallAccuracy * 100.0)}")
            Text("False real shots: ${report.falseRealShots}")
            Text("False practice swings: ${report.falsePracticeSwings}")
            Text("Coverage: ${String.format(Locale.US, "%.1f%%", report.coverage * 100.0)}")
            Text("Expected \\ Predicted | REAL | PRACTICE | UNKNOWN")
            Text("REAL | ${report.realAsReal} | ${report.realAsPractice} | ${report.realAsUnknown}")
            Text("PRACTICE | ${report.practiceAsReal} | ${report.practiceAsPractice} | ${report.practiceAsUnknown}")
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
                CandidateVideoPlayer(preview, Modifier.fillMaxWidth().height(360.dp))
                Button(onClick = onDismiss) { Text("Close Preview") }
            }
        }
    }
}

@Composable
private fun CandidateVideoPlayer(
    preview: SwingLabPreview,
    modifier: Modifier,
    playerIdentity: String = preview.stableId,
    captureId: String? = null,
    cameraRole: SwingLabReviewCameraRole = SwingLabReviewCameraRole.FACE_ON
) {
    if (!preview.available) {
        Text("Video unavailable", color = MaterialTheme.colorScheme.error)
        return
    }
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val player = remember(playerIdentity) {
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
            addListener(object : Player.Listener {
                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (playbackState == Player.STATE_READY) {
                        swingLabPlayerLog(
                            "media prepared identity=$playerIdentity role=${cameraRole.name} " +
                                "source=${File(preview.localPath).name}"
                        )
                    }
                }
            })
            prepare()
            seekTo(0L) // A clipped MediaItem's preview start is timeline position zero.
            playWhenReady = true
            swingLabPlayerLog(
                "player created capture=${captureId ?: "standalone"} " +
                    "candidate=${preview.candidateIndex} role=${cameraRole.name} " +
                    "source=${File(preview.localPath).name} " +
                    "preview=${preview.startSeconds}-${preview.endSeconds} identity=$playerIdentity"
            )
        }
    }
    val playerView = remember(playerIdentity) {
        PlayerView(context).apply {
            setBackgroundColor(android.graphics.Color.BLACK)
            this.player = player
        }
    }
    LaunchedEffect(playerIdentity) {
        swingLabPlayerLog(
            "review identity changed capture=${captureId ?: "standalone"} " +
                "candidate=${preview.candidateIndex} role=${cameraRole.name} " +
                "source=${File(preview.localPath).name} " +
                "preview=${preview.startSeconds}-${preview.endSeconds} identity=$playerIdentity"
        )
    }
    DisposableEffect(playerIdentity, player, playerView, lifecycleOwner) {
        playerView.player = player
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
            if (playerView.player === player) playerView.player = null
            player.stop()
            player.clearMediaItems()
            player.release()
            swingLabPlayerLog(
                "player released capture=${captureId ?: "standalone"} " +
                    "candidate=${preview.candidateIndex} role=${cameraRole.name} " +
                    "source=${File(preview.localPath).name} identity=$playerIdentity"
            )
        }
    }
    AndroidView(
        modifier = modifier,
        factory = { playerView },
        update = { view -> view.player = player }
    )
}

private fun swingLabPlayerLog(message: String) {
    if (BuildConfig.DEBUG) Log.d("GolfCamSwingLab", message)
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
