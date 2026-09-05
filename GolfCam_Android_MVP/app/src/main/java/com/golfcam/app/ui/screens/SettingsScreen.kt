package com.golfcam.app.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.golfcam.app.data.settings.CameraEndpoint
import com.golfcam.app.data.settings.GolfCamSettings
import com.golfcam.app.data.settings.GolfCamSystemMembership
import com.golfcam.app.data.settings.OperatingMode
import com.golfcam.app.data.swing.SwingDetectionLabState
import com.golfcam.app.data.swing.SwingLabDeveloperLabel
import com.golfcam.app.data.swing.SwingLabNotSwingSubtype
import com.golfcam.app.data.swing.NormalizedRoi
import com.golfcam.app.data.swing.BallCameraView
import com.golfcam.app.data.swing.BallValidatorConfiguration
import com.golfcam.app.domain.CameraRole

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    saved: GolfCamSettings,
    membership: GolfCamSystemMembership,
    testResults: Map<CameraRole, String>,
    debugToolsEnabled: Boolean,
    swingBenchmarkState: SwingDetectionBenchmarkState,
    swingDetectionLabState: SwingDetectionLabState,
    onBack: () -> Unit,
    onSave: (GolfCamSettings) -> Unit,
    onTestCamera: (CameraRole) -> Unit,
    onRestoreDefaults: () -> Unit,
    onSelectSwingLabVideo: () -> Unit,
    onAnalyzeAllSwingLabCaptures: () -> Unit,
    onCancelSwingLabBatch: () -> Unit,
    onContinueSwingLabReview: () -> Unit,
    onReviewAllSwingLabCandidates: () -> Unit,
    onReviewUnlabeledSwingLabCandidates: () -> Unit,
    onPreviousSwingLabReviewItem: () -> Unit,
    onSkipSwingLabReviewItem: () -> Unit,
    onCloseSwingLabReview: () -> Unit,
    onLabelCurrentSwingLabReviewItem: (SwingLabDeveloperLabel, SwingLabNotSwingSubtype?) -> Unit,
    onExportSwingVerifierTrainingSet: () -> Unit,
    onSwingVerifierAction: (String) -> Unit,
    onValidateCurrentSwingLabBallState: () -> Unit,
    onDebugCurrentSwingLabOnnxFrame: (BallCameraView, Boolean) -> Unit,
    onEvaluateSwingLabBallValidator: () -> Unit,
    onSwingLabBallConfigurationChange: (BallCameraView, BallValidatorConfiguration) -> Unit,
    onMarkSwingLabMissedSwing: (String) -> Unit,
    onRunSwingLabSavedCapture: (String) -> Unit,
    onRunSwingLabDetection: () -> Unit,
    onPreviewSwingLabCandidate: (Int) -> Unit,
    onCloseSwingLabPreview: () -> Unit,
    onLabelSwingLabCandidate: (Int, SwingLabDeveloperLabel) -> Unit,
    onMarkSwingLabUndetectedSwing: () -> Unit,
    onOpenCameraSetup: (GolfCamSettings) -> Unit,
    onManageCamera: (String) -> Unit,
    onResetOnboarding: (Boolean) -> Unit,
    onRefreshSavedStatus: () -> Unit,
    onSelectSwingBenchmarkVideo: (String) -> Unit,
    onBenchmarkSwingDetection: () -> Unit,
    onSelectSwingCandidate: (Int) -> Unit,
    onCreateTrimmedSwingPair: () -> Unit,
    onOpenTrimmedSwingPair: () -> Unit
) {
    val activeReview = swingDetectionLabState.reviewSession?.takeIf { it.active }
    if (debugToolsEnabled && activeReview != null) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text("Swing Detection Review") },
                    navigationIcon = {
                        IconButton(onClick = onCloseSwingLabReview) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, "Close review")
                        }
                    }
                )
            }
        ) { padding ->
            SwingLabReviewWorkspace(
                review = activeReview,
                labelSaving = swingDetectionLabState.reviewLabelSaving,
                persistenceError = swingDetectionLabState.persistenceError
                    ?: swingDetectionLabState.error,
                faceConfiguration = swingDetectionLabState.ballValidatorConfiguration,
                dtlConfiguration = swingDetectionLabState.dtlBallValidatorConfiguration,
                onPrevious = onPreviousSwingLabReviewItem,
                onSkip = onSkipSwingLabReviewItem,
                onClose = onCloseSwingLabReview,
                onReviewAllAgain = onReviewAllSwingLabCandidates,
                onLabel = onLabelCurrentSwingLabReviewItem,
                onValidateBallState = onValidateCurrentSwingLabBallState,
                onDebugOnnxFrame = onDebugCurrentSwingLabOnnxFrame,
                onnxDebugRunning = swingDetectionLabState.onnxFrameDebugRunning,
                onnxDebugView = swingDetectionLabState.onnxFrameDebugView,
                onnxDebugReport = swingDetectionLabState.onnxFrameDebugReport,
                onBallConfigurationChange = onSwingLabBallConfigurationChange,
                onMarkMissed = onMarkSwingLabMissedSwing,
                modifier = Modifier.fillMaxSize().padding(padding)
            )
        }
        return
    }
    var draft by remember(saved) { mutableStateOf(saved) }
    var pendingDebugResetOpenAdd by remember { mutableStateOf<Boolean?>(null) }
    pendingDebugResetOpenAdd?.let { openAddAfterReset ->
        AlertDialog(
            onDismissRequest = { pendingDebugResetOpenAdd = null },
            title = { Text("Reset GolfCam onboarding data?") },
            text = {
                Text("This only resets the Android app's saved GolfCam setup. The physical cameras are not reset.")
            },
            confirmButton = {
                Button(onClick = {
                    pendingDebugResetOpenAdd = null
                    onResetOnboarding(openAddAfterReset)
                }) { Text("Reset Android data") }
            },
            dismissButton = {
                TextButton(onClick = { pendingDebugResetOpenAdd = null }) { Text("Cancel") }
            }
        )
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Settings & camera setup") },
                navigationIcon = {
                    IconButton(onClick = { onSave(draft); onBack() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "Save and back")
                    }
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
                        label = { Text(if (mode == OperatingMode.DEMO) "Demo" else "Real cameras over REST") }
                    )
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                EndpointEditor(
                    title = "Face-On camera",
                    endpoint = draft.face,
                    result = testResults[CameraRole.FACE],
                    onChange = { draft = draft.copy(face = it) },
                    onTest = { onSave(draft); onTestCamera(CameraRole.FACE) },
                    modifier = Modifier.weight(1f)
                )
                EndpointEditor(
                    title = "Down-the-Line camera",
                    endpoint = draft.dtl,
                    result = testResults[CameraRole.DTL],
                    onChange = { draft = draft.copy(dtl = it) },
                    onTest = { onSave(draft); onTestCamera(CameraRole.DTL) },
                    modifier = Modifier.weight(1f)
                )
            }
            Button(onClick = {
                onSave(draft)
                onTestCamera(CameraRole.FACE)
                onTestCamera(CameraRole.DTL)
            }) { Text("Test both cameras") }
            Text(
                "The REST service must respond to /health and /status. No SSH key is required.",
                style = MaterialTheme.typography.bodySmall
            )
            ElevatedCard(Modifier.fillMaxWidth()) {
                Column(
                    Modifier.fillMaxWidth().padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text("Camera Setup", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "View and update recording settings independently on each REST camera.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Button(
                        onClick = {
                            onOpenCameraSetup(draft)
                        },
                        enabled = draft.operatingMode == OperatingMode.REST
                    ) {
                        Text("Open Camera Setup")
                    }
                    if (draft.operatingMode == OperatingMode.DEMO) {
                        Text(
                            "Select Real cameras over REST to configure physical cameras.",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
            }
            ElevatedCard(Modifier.fillMaxWidth()) {
                Column(
                    Modifier.fillMaxWidth().padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text("GolfCam System", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "To change Wi-Fi, put the selected camera into setup mode and choose its GolfCam-Setup network.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    val presentations = savedCameraPresentations(membership, testResults)
                    if (presentations.isEmpty()) {
                        Text("No cameras are saved in this GolfCam system.")
                    } else {
                        Text(
                            "To replace a camera, manage it, remove it from the Android system, then open Add GolfCam again.",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    presentations.forEach { presentation ->
                        ElevatedCard(Modifier.fillMaxWidth()) {
                            Column(
                                Modifier.fillMaxWidth().padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(presentation.roleLabel, style = MaterialTheme.typography.labelLarge)
                                Text(presentation.deviceId)
                                presentation.connectionStatus?.let { Text(it) }
                                Button(onClick = { onManageCamera(presentation.deviceId) }) {
                                    Text("Manage Camera")
                                }
                            }
                        }
                    }
                }
            }
            if (developerToolsVisible(debugToolsEnabled)) {
                ElevatedCard(Modifier.fillMaxWidth()) {
                    Column(
                        Modifier.fillMaxWidth().padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text("GolfCam Developer Tools", style = MaterialTheme.typography.titleMedium)
                        SwingDetectionLabSection(
                            state = swingDetectionLabState,
                            onAnalyzeAll = onAnalyzeAllSwingLabCaptures,
                            onCancelBatch = onCancelSwingLabBatch,
                            onContinueReview = onContinueSwingLabReview,
                            onReviewAll = onReviewAllSwingLabCandidates,
                            onReviewUnlabeled = onReviewUnlabeledSwingLabCandidates,
                            onPreviousReview = onPreviousSwingLabReviewItem,
                            onSkipReview = onSkipSwingLabReviewItem,
                            onCloseReview = onCloseSwingLabReview,
                            onLabelReviewItem = onLabelCurrentSwingLabReviewItem,
                            onExportVerifierDataset = onExportSwingVerifierTrainingSet,
                            onVerifierAction = onSwingVerifierAction,
                            onValidateReviewItemBallState = onValidateCurrentSwingLabBallState,
                            onDebugOnnxFrame = onDebugCurrentSwingLabOnnxFrame,
                            onEvaluateBallValidator = onEvaluateSwingLabBallValidator,
                            onBallConfigurationChange = onSwingLabBallConfigurationChange,
                            onMarkCaptureMissedSwing = onMarkSwingLabMissedSwing,
                            onRunSavedCapture = onRunSwingLabSavedCapture,
                            onSelectVideo = onSelectSwingLabVideo,
                            onRunDetection = onRunSwingLabDetection,
                            onPreviewCandidate = onPreviewSwingLabCandidate,
                            onLabelCandidate = onLabelSwingLabCandidate,
                            onMarkUndetectedSwing = onMarkSwingLabUndetectedSwing,
                            onClosePreview = onCloseSwingLabPreview
                        )
                        Button(onClick = { pendingDebugResetOpenAdd = false }) {
                            Text("Reset GolfCam onboarding data")
                        }
                        OutlinedButton(onClick = { pendingDebugResetOpenAdd = true }) {
                            Text("Open Add GolfCam from Camera 1")
                        }
                        OutlinedButton(onClick = onRefreshSavedStatus) {
                            Text("Refresh saved camera status")
                        }
                        HorizontalDivider()
                        Text("Benchmark Swing Detection", style = MaterialTheme.typography.titleSmall)
                        Text(
                            "Runs locally against the Face-On MP4 from an existing downloaded capture.",
                            style = MaterialTheme.typography.bodySmall
                        )
                        if (swingBenchmarkState.videos.isEmpty()) {
                            Text("No downloaded GolfCam recordings are available.")
                        } else {
                            swingBenchmarkState.videos.forEach { video ->
                                Row {
                                    RadioButton(
                                        selected = swingBenchmarkState.selectedVideoId == video.id,
                                        onClick = { onSelectSwingBenchmarkVideo(video.id) },
                                        enabled = !swingBenchmarkState.running &&
                                            !swingBenchmarkState.planningTrim &&
                                            !swingBenchmarkState.trimming
                                    )
                                    TextButton(
                                        onClick = { onSelectSwingBenchmarkVideo(video.id) },
                                        enabled = !swingBenchmarkState.running &&
                                            !swingBenchmarkState.planningTrim &&
                                            !swingBenchmarkState.trimming
                                    ) { Text(video.label) }
                                }
                            }
                            Button(
                                onClick = onBenchmarkSwingDetection,
                                enabled = swingBenchmarkState.selectedVideoId != null &&
                                    !swingBenchmarkState.running &&
                                    !swingBenchmarkState.planningTrim &&
                                    !swingBenchmarkState.trimming
                            ) {
                                Text(
                                    if (swingBenchmarkState.running) "Analyzing…"
                                    else "Benchmark Swing Detection"
                                )
                            }
                        }
                        swingBenchmarkState.error?.let { error ->
                            Text(error, color = MaterialTheme.colorScheme.error)
                        }
                        swingBenchmarkState.result?.let { result ->
                            val presentation = formatSwingDetectionBenchmark(result)
                            Text("Backend: ${presentation.backend}")
                            Text("Video: ${presentation.videoDuration}")
                            Text("Analysis: ${presentation.analysisDuration}")
                            Text("Ratio: ${presentation.processingRatio}")
                            Text("Frames: ${presentation.framesAnalyzed}")
                            Text("Candidates:", style = MaterialTheme.typography.labelLarge)
                            if (result.candidates.isEmpty()) {
                                Text("None")
                            } else {
                                presentation.candidates.forEachIndexed { index, candidate ->
                                    ElevatedCard(Modifier.fillMaxWidth()) {
                                        Column(
                                            Modifier.fillMaxWidth().padding(12.dp),
                                            verticalArrangement = Arrangement.spacedBy(4.dp)
                                        ) {
                                            Text("Candidate ${index + 1}")
                                            Text(candidate)
                                            OutlinedButton(
                                                onClick = { onSelectSwingCandidate(index) },
                                                enabled = !swingBenchmarkState.planningTrim &&
                                                    !swingBenchmarkState.trimming
                                            ) {
                                                Text(
                                                    if (swingBenchmarkState.selectedCandidateIndex == index) {
                                                        "Selected"
                                                    } else {
                                                        "Use this swing"
                                                    }
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        if (swingBenchmarkState.planningTrim) {
                            LinearProgressIndicator(Modifier.fillMaxWidth())
                            Text("Calculating synchronized trim windows\u2026")
                        }
                        swingBenchmarkState.trimError?.let { error ->
                            Text(error, color = MaterialTheme.colorScheme.error)
                        }
                        swingBenchmarkState.trimPlan?.let { plan ->
                            val presentation = formatSwingTrimPlan(plan)
                            HorizontalDivider()
                            Text("Selected candidate", style = MaterialTheme.typography.titleSmall)
                            Text(
                                "${plan.canonicalWindow.candidate.startSeconds}\u2013" +
                                    "${plan.canonicalWindow.candidate.endSeconds} s"
                            )
                            Text("Canonical: ${presentation.canonicalWindow}")
                            Text("Face-On local: ${presentation.faceOnWindow}")
                            Text("DTL local: ${presentation.dtlWindow}")
                            Text("Start synchronization offset: ${presentation.synchronizationOffset}")
                            Text(
                                "Frame-accurate trimming decodes from an earlier keyframe but " +
                                    "discards content before the requested start.",
                                style = MaterialTheme.typography.bodySmall
                            )
                            Button(
                                onClick = onCreateTrimmedSwingPair,
                                enabled = !swingBenchmarkState.trimming
                            ) {
                                Text(
                                    if (swingBenchmarkState.trimming) "Creating trimmed pair\u2026"
                                    else "Create Trimmed Pair"
                                )
                            }
                        }
                        swingBenchmarkState.trimResult?.let { trimResult ->
                            val presentation = formatSwingTrimResult(trimResult)
                            HorizontalDivider()
                            Text("Trimmed pair created", style = MaterialTheme.typography.titleSmall)
                            Text("Face-On: ${presentation.faceOnOutput}")
                            Text("DTL: ${presentation.dtlOutput}")
                            Text("Face-On duration: ${presentation.faceOnDuration}")
                            Text("DTL duration: ${presentation.dtlDuration}")
                            Text("Processing: ${presentation.processingDuration}")
                            Text("Requested trim: ${presentation.requestedFaceOnWindow}")
                            Text("Actual Face-On: ${presentation.actualFaceOnWindow}")
                            Text("Actual DTL: ${presentation.actualDtlWindow}")
                            Text("Backend: ${presentation.backend}")
                            Text(
                                "Requested absolute-start difference: " +
                                    presentation.requestedStartDifference
                            )
                            Text("Actual absolute-start difference: ${presentation.actualStartDifference}")
                            Text(
                                "Face-On GOP diagnostic: ${presentation.faceOnKeyframeDiagnostic}",
                                style = MaterialTheme.typography.bodySmall
                            )
                            Text(
                                "DTL GOP diagnostic: ${presentation.dtlKeyframeDiagnostic}",
                                style = MaterialTheme.typography.bodySmall
                            )
                            OutlinedButton(onClick = onOpenTrimmedSwingPair) {
                                Text("Open Trimmed Pair")
                            }
                        }
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { onSave(draft); onBack() }) { Text("Save settings") }
                TextButton(onClick = {
                    draft = GolfCamSettings()
                    onRestoreDefaults()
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
    onChange: (CameraEndpoint) -> Unit,
    onTest: () -> Unit,
    modifier: Modifier
) {
    ElevatedCard(modifier) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            OutlinedTextField(
                value = endpoint.baseUrl,
                onValueChange = { onChange(endpoint.copy(baseUrl = it)) },
                label = { Text("Base URL") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Text("Preview rotation", style = MaterialTheme.typography.labelLarge)
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                CameraEndpoint.PREVIEW_ROTATIONS.sorted().forEach { rotation ->
                    FilterChip(
                        selected = endpoint.previewRotationDegrees == rotation,
                        onClick = {
                            onChange(endpoint.copy(previewRotationDegrees = rotation))
                        },
                        label = { Text("$rotation°") }
                    )
                }
            }
            Button(onClick = onTest) { Text("Test REST camera") }
            result?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        }
    }
}
