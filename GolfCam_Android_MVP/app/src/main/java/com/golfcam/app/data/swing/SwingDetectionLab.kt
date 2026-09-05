package com.golfcam.app.data.swing

import com.golfcam.app.domain.LocalVideo
import com.golfcam.app.domain.SwingCandidate
import com.golfcam.app.domain.SwingDetectionEngine
import com.golfcam.app.domain.SwingDetectionResult
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.time.Instant
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class SwingLabVideo(
    val id: String,
    val displayName: String,
    val localPath: String,
    val byteCount: Long,
    val mimeType: String?,
    val savedCapture: SwingLabSavedCapture? = null
)

data class SwingLabSavedCapture(
    val captureId: String,
    val capturedAtMillis: Long,
    val facePath: String?,
    val dtlPath: String?,
    val faceAvailable: Boolean,
    val dtlAvailable: Boolean,
    val faceBytes: Long,
    val dtlBytes: Long,
    val faceDurationSeconds: Double? = null,
    val faceRecordingStartedAtSeconds: Double? = null,
    val dtlRecordingStartedAtSeconds: Double? = null,
    val faceVideoIdentity: String? = null,
    val dtlVideoIdentity: String? = null,
    val dtlDurationSeconds: Double? = null
)

enum class SwingLabDeveloperLabel(val displayName: String) {
    REAL_SWING("Real swing"),
    PRACTICE_SWING("Practice swing"),
    PARTIAL_SWING("Partial / half swing"),
    NOT_A_SWING("Not a swing"),
    BAD_DETECTION("Bad detection"),
    CONTAINS_UNDETECTED_SWING("No swing detected, but video contains a swing")
}

data class SwingLabCachedAnalysis(
    val captureId: String,
    val capturedAtMillis: Long,
    val faceVideoIdentity: String,
    val dtlVideoIdentity: String?,
    val facePath: String,
    val dtlPath: String?,
    val faceRecordingStartedAtSeconds: Double?,
    val dtlRecordingStartedAtSeconds: Double?,
    val detectorVersion: String,
    val detectorConfiguration: String,
    val sourceDurationSeconds: Double,
    val candidates: List<SwingCandidate>,
    val analysisTimestamp: String,
    val analysisDurationSeconds: Double,
    val backend: String,
    val framesAnalyzed: Int,
    val dtlDurationSeconds: Double? = null
)

data class SwingLabReviewDecision(
    val captureId: String,
    val faceVideoIdentity: String,
    val candidateIndex: Int,
    val candidateStartSeconds: Double,
    val candidateEndSeconds: Double,
    val peakMotionSeconds: Double,
    val score: Double,
    val label: String,
    val detectorVersion: String,
    val detectorConfiguration: String,
    val labeledAt: String,
    val notSwingSubtype: String? = null,
    val firstLabeledAt: String = labeledAt
)

data class SwingLabMissedSwing(
    val captureId: String,
    val faceVideoIdentity: String,
    val detectorVersion: String,
    val detectorConfiguration: String,
    val missedSwing: Boolean,
    val labeledAt: String
)

data class SwingLabBallValidation(
    val captureId: String,
    val faceVideoIdentity: String,
    val candidateIndex: Int,
    val candidateStartSeconds: Double,
    val candidateEndSeconds: Double,
    val ballValidatorVersion: String,
    val ballValidatorConfiguration: String,
    val result: BallStateValidationResult,
    val validatedAt: String,
    val dtlVideoIdentity: String? = null,
    val dtlBallValidatorConfiguration: String? = null,
    val dtlResult: BallStateValidationResult? = null,
    val combinedResult: CombinedBallStateValidationResult? = null,
    val dtlCandidateStartSeconds: Double? = null,
    val dtlCandidateEndSeconds: Double? = null
)

data class SwingLabBatchDataset(
    val verifierDeploymentTimestamp: String? = null,
    val verifierPredictions: List<SwingVerifierPrediction> = emptyList(),
    val analyses: List<SwingLabCachedAnalysis> = emptyList(),
    val decisions: List<SwingLabReviewDecision> = emptyList(),
    val missedSwings: List<SwingLabMissedSwing> = emptyList(),
    val ballValidations: List<SwingLabBallValidation> = emptyList(),
    val faceBallValidatorConfiguration: BallValidatorConfiguration = BallValidatorConfiguration(),
    val dtlBallValidatorConfiguration: BallValidatorConfiguration = BallValidatorConfiguration()
)

interface SwingLabBatchStore {
    suspend fun load(): SwingLabBatchDataset
    suspend fun save(dataset: SwingLabBatchDataset)
    suspend fun saveVerifierEvaluation(reports: List<VerifierEvaluationReport>) {}
}

data class SwingLabReviewItem(
    val captureId: String,
    val capturedAtMillis: Long,
    val candidateIndex: Int,
    val candidate: SwingCandidate,
    val faceVideoIdentity: String,
    val facePath: String,
    val dtlPath: String?,
    val faceRecordingStartedAtSeconds: Double?,
    val dtlRecordingStartedAtSeconds: Double?,
    val detectorVersion: String,
    val detectorConfiguration: String,
    val sourceDurationSeconds: Double,
    val label: SwingLabDeveloperLabel? = null,
    val ballValidation: SwingLabBallValidation? = null,
    val dtlDurationSeconds: Double? = null,
    val dtlVideoIdentity: String? = null,
    val notSwingSubtype: SwingLabNotSwingSubtype? = null,
    val firstLabeledAt: String? = null,
    val analysisTimestamp: String? = null,
    val verifierPrediction: SwingVerifierPrediction? = null,
    val verifierEnabled: Boolean = false
) {
    val stableId: String
        get() = listOf(
            captureId,
            faceVideoIdentity,
            detectorVersion,
            candidateIndex.toString(),
            candidate.startSeconds.toString(),
            candidate.endSeconds.toString()
        ).joinToString("|")
}

data class SwingLabReviewSession(
    val items: List<SwingLabReviewItem>,
    val currentIndex: Int,
    val active: Boolean = true,
    val mode: SwingLabReviewMode = SwingLabReviewMode.ALL,
    val complete: Boolean = false
) {
    val current: SwingLabReviewItem?
        get() = items.getOrNull(currentIndex).takeIf { active && !complete }
}

enum class SwingLabReviewMode { ALL, UNLABELED }

data class SwingLabBatchProgress(
    val processed: Int,
    val total: Int,
    val currentCaptureId: String?,
    val candidatesFound: Int,
    val cancelled: Boolean = false
)

data class SwingLabProgressCounts(
    val analyzedCaptures: Int = 0,
    val detectedCandidates: Int = 0,
    val reviewed: Int = 0
) {
    val remaining: Int get() = (detectedCandidates - reviewed).coerceAtLeast(0)
}

data class BallValidatorEvaluationReport(
    val evaluatedRealSwings: Int,
    val evaluatedPracticeSwings: Int,
    val realShotCorrect: Int,
    val practiceSwingCorrect: Int,
    val unknownCount: Int,
    val incorrectCount: Int,
    val realAsReal: Int,
    val realAsPractice: Int,
    val realAsUnknown: Int,
    val practiceAsReal: Int,
    val practiceAsPractice: Int,
    val practiceAsUnknown: Int,
    val conflicts: Int = 0,
    val preBallFound: Int = 0,
    val preBallNotFound: Int = 0
) {
    val eligibleCount: Int get() = evaluatedRealSwings + evaluatedPracticeSwings
    val coveredCount: Int get() = eligibleCount - unknownCount
    val coverage: Double get() = if (eligibleCount == 0) 0.0 else coveredCount.toDouble() / eligibleCount
    val realShotAccuracy: Double get() = (realAsReal + realAsPractice).let { coveredReal ->
        if (coveredReal == 0) 0.0 else realShotCorrect.toDouble() / coveredReal
    }
    val practiceSwingAccuracy: Double get() =
        (practiceAsReal + practiceAsPractice).let { coveredPractice ->
            if (coveredPractice == 0) 0.0 else practiceSwingCorrect.toDouble() / coveredPractice
        }
    val overallAccuracy: Double get() = if (coveredCount == 0) 0.0
        else (realShotCorrect + practiceSwingCorrect).toDouble() / coveredCount
    val accuracy: Double get() = overallAccuracy
    val falseRealShots: Int get() = practiceAsReal
    val falsePracticeSwings: Int get() = realAsPractice
}

data class DualViewBallValidatorEvaluationReport(
    val faceOn: BallValidatorEvaluationReport,
    val dtl: BallValidatorEvaluationReport,
    val combined: BallValidatorEvaluationReport
)

data class SwingLabLabelRecord(
    val videoId: String,
    val videoDisplayName: String,
    val candidateStartSeconds: Double?,
    val candidateEndSeconds: Double?,
    val peakMotionSeconds: Double?,
    val score: Double?,
    val label: String,
    val detectorVersion: String,
    val detectorConfiguration: String,
    val createdAt: String
)

fun interface SwingLabLabelStore {
    suspend fun save(record: SwingLabLabelRecord)
}

fun interface SwingLabVideoImporter {
    suspend fun import(sourceId: String): SwingLabVideo
}

data class SwingLabPreview(
    val candidateIndex: Int,
    val localPath: String,
    val startSeconds: Double,
    val endSeconds: Double,
    val stableId: String = "$localPath|$candidateIndex|$startSeconds|$endSeconds",
    val available: Boolean = true
)

enum class SwingLabReviewPreviewMode(val displayName: String) {
    FACE_ON("Face-On"), DTL("DTL"), BOTH("Both")
}

enum class SwingLabReviewCameraRole { FACE_ON, DTL }

fun swingLabReviewPlayerIdentity(
    item: SwingLabReviewItem,
    preview: SwingLabPreview,
    mode: SwingLabReviewPreviewMode,
    role: SwingLabReviewCameraRole
): String {
    val sourcePathToken = MessageDigest.getInstance("SHA-256")
        .digest(preview.localPath.toByteArray())
        .take(8)
        .joinToString("") { "%02x".format(it.toInt() and 0xff) }
    val sourceIdentity = when (role) {
        SwingLabReviewCameraRole.FACE_ON -> item.faceVideoIdentity
        SwingLabReviewCameraRole.DTL -> item.dtlVideoIdentity ?: sourcePathToken
    }
    return listOf(
        "swing-lab-player-v2",
        item.captureId,
        item.candidateIndex.toString(),
        sourceIdentity,
        sourcePathToken,
        preview.startSeconds.toString(),
        preview.endSeconds.toString(),
        mode.name,
        role.name
    ).joinToString("|")
}

data class SwingLabReviewLayoutPolicy(
    val normalLoopScrollable: Boolean = false,
    val advancedDebugCollapsedByDefault: Boolean = true,
    val labelsAlwaysVisible: Boolean = true
)

val SWING_LAB_REVIEW_LAYOUT_POLICY = SwingLabReviewLayoutPolicy()

data class SwingDetectionLabState(
    val verifierRunningId: String? = null,
    val verifierParity: String = "NOT_RUN",
    val verifierEvaluation: List<VerifierEvaluationReport> = emptyList(),
    val savedCaptures: List<SwingLabSavedCapture> = emptyList(),
    val pickerOpen: Boolean = false,
    val importing: Boolean = false,
    val selectedVideo: SwingLabVideo? = null,
    val running: Boolean = false,
    val result: SwingDetectionResult? = null,
    val error: String? = null,
    val labels: Map<Int, SwingLabDeveloperLabel> = emptyMap(),
    val containsUndetectedSwing: Boolean = false,
    val preview: SwingLabPreview? = null,
    val batchRunning: Boolean = false,
    val batchProgress: SwingLabBatchProgress? = null,
    val progressCounts: SwingLabProgressCounts = SwingLabProgressCounts(),
    val analyzedCaptureIds: Set<String> = emptySet(),
    val missedSwingCaptureIds: Set<String> = emptySet(),
    val reviewSession: SwingLabReviewSession? = null,
    val reviewLabelSaving: Boolean = false,
    val persistenceError: String? = null,
    val ballValidationRunning: Boolean = false,
    val onnxFrameDebugRunning: Boolean = false,
    val onnxFrameDebugView: BallCameraView? = null,
    val onnxFrameDebugReport: OnnxFrameDebugReport? = null,
    val ballEvaluationReport: DualViewBallValidatorEvaluationReport? = null,
    val verifierExportRunning: Boolean = false,
    val verifierExportResult: SwingVerifierExportResult? = null,
    val ballValidatorConfiguration: BallValidatorConfiguration = BallValidatorConfiguration(),
    val dtlBallValidatorConfiguration: BallValidatorConfiguration = BallValidatorConfiguration()
)

class SwingDetectionLabController(
    private val importer: SwingLabVideoImporter,
    private val detectionEngine: SwingDetectionEngine,
    private val labelStore: SwingLabLabelStore,
    private val batchStore: SwingLabBatchStore = InMemorySwingLabBatchStore(),
    private val ballValidator: BallStateValidator? = null,
    private val verifierExporter: SwingVerifierDatasetExporter? = null,
    private val reviewLog: (String) -> Unit = {},
    private val now: () -> String = { Instant.now().toString() },
    private val swingVerifier: SwingVerifierEngine? = null
) {
    private val _state = MutableStateFlow(SwingDetectionLabState())
    val state = _state.asStateFlow()
    private val datasetMutex = Mutex()
    private var dataset = SwingLabBatchDataset()
    private var datasetLoaded = false
    private val verifierMutex = Mutex()

    private fun currentVerifierPrediction(item: SwingLabReviewItem) = dataset.verifierPredictions.lastOrNull {
        it.cacheKey == SwingVerifierV2.key(stableSwingVerifierCandidateId(item))
    }

    suspend fun verifyCurrentReviewItem() {
        val item = _state.value.reviewSession?.current ?: return
        verifyItem(item)
    }

    suspend fun verifyAllCandidates() {
        loadPersistedData()
        for (item in reviewItems()) verifyItem(item)
    }

    private suspend fun verifyItem(item: SwingLabReviewItem) {
        val engine = swingVerifier ?: return
        loadPersistedData()
        verifierMutex.withLock {
            // Successful historical predictions are immutable. Explicit verification can retry an error;
            // retain the previous error record, and never count a retry after a label as prospective.
            if (currentVerifierPrediction(item)?.probability != null) return
            val id = stableSwingVerifierCandidateId(item)
            _state.update { it.copy(verifierRunningId = id) }
            try {
                val result = try { engine.verify(item) }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (error: Exception) { VerifierInference(error = error.message ?: error.javaClass.simpleName) }
                // Timestamp only after inference finishes; commit before enabling human labeling.
                val timestamp = now()
                val p = result.probability?.takeIf { it.isFinite() && it in 0.0..1.0 && result.error == null }
                datasetMutex.withLock {
                    val latest = reviewItems().firstOrNull { stableSwingVerifierCandidateId(it) == id } ?: item
                    val deployment = requireNotNull(dataset.verifierDeploymentTimestamp)
                    val prediction = SwingVerifierPrediction(id, item.captureId, probability = p,
                        predictedClass = p?.let(SwingVerifierV2::predicted) ?: "VERIFIER_ERROR",
                        inferenceTimestamp = timestamp, candidateGeneratedAt = item.analysisTimestamp ?: timestamp,
                        deploymentTimestamp = deployment, cohort = verifierCohort(latest, deployment),
                        labelExistedAtInference = latest.label != null || latest.firstLabeledAt != null,
                        timing = result.timing, parityStatus = result.parityStatus,
                        error = if (p == null) result.error ?: "Invalid verifier probability" else null)
                    val updated = dataset.copy(verifierPredictions = dataset.verifierPredictions + prediction)
                    batchStore.save(updated)
                    dataset = updated
                    _state.update { state -> state.copy(verifierParity = result.parityStatus,
                        reviewSession = state.reviewSession?.let { review -> review.copy(items = review.items.map {
                            it.copy(verifierPrediction = currentVerifierPrediction(it))
                        }) }) }
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                _state.update { it.copy(persistenceError = "VERIFIER_ERROR: ${error.message}") }
            } finally { _state.update { it.copy(verifierRunningId = null) } }
        }
    }

    suspend fun validateVerifierFixtures() {
        val engine = swingVerifier ?: return
        _state.update { it.copy(verifierParity = "RUNNING") }
        val status = try { engine.validateFixtures() }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) { "FAIL: ${error.message}" }
        _state.update { it.copy(verifierParity = status) }
    }

    suspend fun evaluateVerifierAgainstLabels() {
        loadPersistedData()
        val reports = listOf("PROSPECTIVE", "RETROSPECTIVE").map { cohort ->
            evaluatePersistedVerifier(reviewItems(), dataset.verifierPredictions, cohort)
        }
        try {
            batchStore.saveVerifierEvaluation(reports)
            _state.update { it.copy(verifierEvaluation = reports) }
        } catch (error: Exception) {
            _state.update { it.copy(error = "Could not save verifier evaluation: ${error.message}") }
        }
    }

    suspend fun loadPersistedData() = datasetMutex.withLock {
        if (!datasetLoaded) {
            dataset = batchStore.load()
            if (swingVerifier != null && dataset.verifierDeploymentTimestamp == null) {
                dataset = dataset.copy(verifierDeploymentTimestamp = now())
                batchStore.save(dataset)
            }
            datasetLoaded = true
            _state.update {
                it.copy(
                    ballValidatorConfiguration = dataset.faceBallValidatorConfiguration,
                    dtlBallValidatorConfiguration = dataset.dtlBallValidatorConfiguration
                )
            }
            publishDatasetState()
        }
    }

    fun setSavedCaptures(captures: List<SwingLabSavedCapture>) {
        _state.update {
            it.copy(savedCaptures = captures.sortedByDescending(SwingLabSavedCapture::capturedAtMillis))
        }
    }

    suspend fun setBallRoi(view: BallCameraView, roi: NormalizedRoi) {
        val current = if (view == BallCameraView.FACE_ON) {
            _state.value.ballValidatorConfiguration
        } else _state.value.dtlBallValidatorConfiguration
        setBallConfiguration(view, current.copy(roi = roi))
    }

    suspend fun setBallConfiguration(
        view: BallCameraView,
        configuration: BallValidatorConfiguration
    ) {
        loadPersistedData()
        try {
            datasetMutex.withLock {
                val updated = if (view == BallCameraView.FACE_ON) dataset.copy(
                    faceBallValidatorConfiguration = configuration
                ) else dataset.copy(
                    dtlBallValidatorConfiguration = configuration
                )
                batchStore.save(updated)
                dataset = updated
            }
        } catch (error: Throwable) {
            _state.update {
                it.copy(persistenceError = error.message ?: "Could not save ball ROI")
            }
            return
        }
        _state.update {
            if (view == BallCameraView.FACE_ON) it.copy(
                ballValidatorConfiguration = configuration,
                ballEvaluationReport = null
            ) else it.copy(
                dtlBallValidatorConfiguration = configuration,
                ballEvaluationReport = null
            )
        }
        val review = _state.value.reviewSession ?: return
        val refreshed = review.items.map { it.copy(ballValidation = null) }
        _state.update { it.copy(reviewSession = review.copy(items = refreshed)) }
    }

    suspend fun analyzeAllSavedCaptures() {
        loadPersistedData()
        val captures = _state.value.savedCaptures
        if (_state.value.batchRunning || captures.isEmpty()) return
        _state.update {
            it.copy(
                batchRunning = true,
                batchProgress = SwingLabBatchProgress(0, captures.size, null, 0),
                error = null,
                persistenceError = null
            )
        }
        var processed = 0
        var found = 0
        try {
            captures.forEach { capture ->
                _state.update {
                    it.copy(batchProgress = SwingLabBatchProgress(
                        processed,
                        captures.size,
                        capture.captureId,
                        found
                    ))
                }
                if (capture.faceAvailable && capture.facePath != null &&
                    capture.faceVideoIdentity != null
                ) {
                    val cached = dataset.analyses.firstOrNull { it.matches(capture) }
                    val analysis = cached?.copy(
                        dtlVideoIdentity = capture.dtlVideoIdentity,
                        dtlPath = capture.dtlPath,
                        faceRecordingStartedAtSeconds = capture.faceRecordingStartedAtSeconds,
                        dtlRecordingStartedAtSeconds = capture.dtlRecordingStartedAtSeconds,
                        dtlDurationSeconds = capture.dtlDurationSeconds
                    ) ?: analyzeSavedCapture(capture)
                    found += analysis.candidates.size
                    if (cached != analysis) {
                        datasetMutex.withLock {
                            dataset = dataset.copy(
                                analyses = dataset.analyses
                                    .filterNot { it.captureId == capture.captureId } + analysis
                            )
                            batchStore.save(dataset)
                            publishDatasetState()
                        }
                    }
                }
                processed++
                _state.update {
                    it.copy(batchProgress = SwingLabBatchProgress(
                        processed,
                        captures.size,
                        capture.captureId,
                        found
                    ))
                }
            }
            _state.update { it.copy(batchRunning = false) }
        } catch (cancelled: CancellationException) {
            _state.update {
                it.copy(
                    batchRunning = false,
                    batchProgress = SwingLabBatchProgress(
                        processed,
                        captures.size,
                        null,
                        found,
                        cancelled = true
                    )
                )
            }
            throw cancelled
        } catch (error: Throwable) {
            _state.update {
                it.copy(batchRunning = false, error = error.message ?: "Batch analysis failed")
            }
        }
    }

    suspend fun startReview(unlabeledOnly: Boolean) {
        loadPersistedData()
        val items = reviewItems()
        val startIndex = if (unlabeledOnly) items.indexOfFirst { it.label == null } else 0
        val mode = if (unlabeledOnly) SwingLabReviewMode.UNLABELED else SwingLabReviewMode.ALL
        val complete = items.isEmpty() || startIndex < 0
        val session = SwingLabReviewSession(
            items = items,
            currentIndex = startIndex.coerceAtLeast(0),
            active = true,
            mode = mode,
            complete = complete
        )
        _state.update {
            it.copy(
                reviewSession = session,
                reviewLabelSaving = false,
                persistenceError = null
            )
        }
        reviewLog(
            "REVIEW_OPEN candidate=${session.currentIndex} queueSize=${items.size} " +
                "mode=${mode.name} complete=$complete"
        )
    }

    suspend fun continueReview() = startReview(unlabeledOnly = true)

    fun closeReview(reason: String = "user_explicit_close") {
        val review = _state.value.reviewSession
        reviewLog(
            "REVIEW_CLOSE reason=$reason candidate=${review?.currentIndex ?: -1} " +
                "queueSize=${review?.items?.size ?: 0}"
        )
        _state.update {
            it.copy(
                reviewSession = it.reviewSession?.copy(active = false),
                reviewLabelSaving = false,
                persistenceError = null
            )
        }
    }

    fun previousReviewItem() {
        _state.update { current ->
            val review = current.reviewSession ?: return@update current
            current.copy(reviewSession = review.copy(
                currentIndex = (review.currentIndex - 1).coerceAtLeast(0),
                complete = false
            ))
        }
    }

    fun skipReviewItem() {
        _state.update { current ->
            val review = current.reviewSession ?: return@update current
            val next = when (review.mode) {
                SwingLabReviewMode.ALL -> (review.currentIndex + 1)
                    .takeIf { it < review.items.size }
                SwingLabReviewMode.UNLABELED -> review.items.indices.firstOrNull { index ->
                    index > review.currentIndex && review.items[index].label == null
                }
            }
            if (next == null) {
                reviewLog("ADVANCE from=${review.currentIndex} to=complete reason=skip")
                current.copy(reviewSession = review.copy(complete = true))
            } else {
                reviewLog("ADVANCE from=${review.currentIndex} to=$next reason=skip")
                current.copy(reviewSession = review.copy(currentIndex = next, complete = false))
            }
        }
    }

    suspend fun labelCurrentReviewItem(
        label: SwingLabDeveloperLabel,
        notSwingSubtype: SwingLabNotSwingSubtype? = null
    ) {
        require(label != SwingLabDeveloperLabel.CONTAINS_UNDETECTED_SWING)
        require(label == SwingLabDeveloperLabel.NOT_A_SWING || notSwingSubtype == null)
        if (_state.value.reviewLabelSaving) return
        _state.update { it.copy(reviewLabelSaving = true, persistenceError = null) }
        loadPersistedData()
        val review = _state.value.reviewSession
        val item = review?.current
        if (review == null || item == null) {
            _state.update { it.copy(reviewLabelSaving = false) }
            return
        }
        if (swingVerifier != null && currentVerifierPrediction(item) == null) {
            _state.update { it.copy(reviewLabelSaving = false,
                persistenceError = "Wait for the independent verifier prediction or VERIFIER_ERROR before labeling.") }
            return
        }
        reviewLog("LABEL_START candidate=${review.currentIndex} label=${label.name}")
        val labelTimestamp = now()
        val decision = SwingLabReviewDecision(
            item.captureId,
            item.faceVideoIdentity,
            item.candidateIndex,
            item.candidate.startSeconds,
            item.candidate.endSeconds,
            item.candidate.peakMotionSeconds,
            item.candidate.score,
            label.name,
            item.detectorVersion,
            item.detectorConfiguration,
            labelTimestamp,
            notSwingSubtype?.name,
            item.firstLabeledAt ?: labelTimestamp
        )
        datasetMutex.withLock {
            val updated = dataset.copy(
                decisions = dataset.decisions.filterNot {
                    it.captureId == item.captureId &&
                        it.faceVideoIdentity == item.faceVideoIdentity &&
                        it.candidateIndex == item.candidateIndex &&
                        it.detectorVersion == item.detectorVersion &&
                        it.detectorConfiguration == item.detectorConfiguration
                } + decision
            )
            try {
                batchStore.save(updated)
            } catch (error: Throwable) {
                _state.update {
                    it.copy(
                        reviewLabelSaving = false,
                        persistenceError = error.message ?: "Could not save label"
                    )
                }
                reviewLog(
                    "LABEL_FAILED candidate=${review.currentIndex} label=${label.name} " +
                        "reason=${error.javaClass.simpleName}"
                )
                return
            }
            dataset = updated
            publishDatasetState()
        }
        val updatedItems = review.items.mapIndexed { index, existing ->
            if (index == review.currentIndex) existing.copy(
                label = label,
                notSwingSubtype = notSwingSubtype,
                firstLabeledAt = decision.firstLabeledAt,
                verifierPrediction = currentVerifierPrediction(existing)
            ) else existing
        }
        reviewLog("LABEL_SAVED candidate=${review.currentIndex} label=${label.name}")
        val next = when (review.mode) {
            SwingLabReviewMode.ALL -> (review.currentIndex + 1).takeIf { it < updatedItems.size }
            SwingLabReviewMode.UNLABELED -> updatedItems.indices.firstOrNull { index ->
                index > review.currentIndex && updatedItems[index].label == null
            } ?: updatedItems.indices.firstOrNull { index ->
                index < review.currentIndex && updatedItems[index].label == null
            }
        }
        reviewLog(
            "ADVANCE from=${review.currentIndex} to=${next?.toString() ?: "complete"} " +
                "reason=label"
        )
        _state.update {
            it.copy(
                reviewSession = review.copy(
                    items = updatedItems,
                    currentIndex = next ?: review.currentIndex,
                    active = true,
                    complete = next == null
                ),
                reviewLabelSaving = false,
                persistenceError = null
            )
        }
    }

    suspend fun exportSwingVerifierTrainingSet() {
        loadPersistedData()
        val exporter = verifierExporter
        if (exporter == null) {
            _state.update { it.copy(error = "Swing verifier exporter is unavailable") }
            return
        }
        if (_state.value.verifierExportRunning) return
        _state.update {
            it.copy(verifierExportRunning = true, verifierExportResult = null, error = null)
        }
        try {
            val manifest = buildSwingVerifierDatasetManifest(reviewItems(), now())
            val result = exporter.export(manifest)
            _state.update {
                it.copy(verifierExportRunning = false, verifierExportResult = result)
            }
        } catch (cancelled: CancellationException) {
            _state.update { it.copy(verifierExportRunning = false) }
            throw cancelled
        } catch (error: Throwable) {
            _state.update {
                it.copy(
                    verifierExportRunning = false,
                    error = error.message ?: "Swing verifier export failed"
                )
            }
        }
    }

    suspend fun validateCurrentReviewItem() {
        loadPersistedData()
        val item = _state.value.reviewSession?.current ?: return
        runBallValidation(listOf(item), publishEvaluation = false)
    }

    suspend fun debugCurrentOnnxFrame(view: BallCameraView, ignoreRoi: Boolean) {
        val item = _state.value.reviewSession?.current ?: return
        val debugger = ballValidator as? OnnxFrameDebugger
        if (debugger == null) {
            _state.update { it.copy(error = "ONNX frame debugger is unavailable") }
            return
        }
        if (_state.value.onnxFrameDebugRunning) return
        val source: LocalVideo
        val timestamp: Double
        val configuration: BallValidatorConfiguration
        when (view) {
            BallCameraView.FACE_ON -> {
                source = LocalVideo(item.captureId, item.facePath)
                timestamp = (item.candidate.startSeconds - 0.5)
                    .coerceIn(0.0, item.sourceDurationSeconds)
                configuration = _state.value.ballValidatorConfiguration
            }
            BallCameraView.DTL -> {
                val path = item.dtlPath
                val duration = item.dtlDurationSeconds
                val candidate = synchronizedCandidateForDtl(
                    item.candidate, item.faceRecordingStartedAtSeconds,
                    item.dtlRecordingStartedAtSeconds
                )
                if (path == null || duration == null || candidate == null) {
                    _state.update { it.copy(error = "DTL video or synchronization metadata unavailable") }
                    return
                }
                source = LocalVideo("${item.captureId}-dtl", path)
                timestamp = (candidate.startSeconds - 0.5).coerceIn(0.0, duration)
                configuration = _state.value.dtlBallValidatorConfiguration
            }
        }
        _state.update {
            it.copy(
                onnxFrameDebugRunning = true, onnxFrameDebugView = view,
                onnxFrameDebugReport = null, error = null
            )
        }
        try {
            val report = debugger.debugOnnxFrame(source, timestamp, configuration, ignoreRoi)
            _state.update {
                it.copy(onnxFrameDebugRunning = false, onnxFrameDebugReport = report)
            }
        } catch (cancelled: CancellationException) {
            _state.update { it.copy(onnxFrameDebugRunning = false) }
            throw cancelled
        } catch (error: Throwable) {
            _state.update {
                it.copy(
                    onnxFrameDebugRunning = false,
                    error = error.message ?: "ONNX frame debug failed"
                )
            }
        }
    }

    suspend fun evaluateBallValidatorAgainstLabels() {
        loadPersistedData()
        val eligible = reviewItems().filter {
            it.label == SwingLabDeveloperLabel.REAL_SWING ||
                it.label == SwingLabDeveloperLabel.PRACTICE_SWING
        }
        runBallValidation(eligible, publishEvaluation = true)
    }

    private suspend fun runBallValidation(
        items: List<SwingLabReviewItem>,
        publishEvaluation: Boolean
    ) {
        val validator = ballValidator
        if (validator == null) {
            _state.update { it.copy(error = "Ball validator is unavailable") }
            return
        }
        if (_state.value.ballValidationRunning) return
        _state.update {
            it.copy(ballValidationRunning = true, error = null, persistenceError = null)
        }
        try {
            val faceConfiguration = _state.value.ballValidatorConfiguration
            val dtlConfiguration = _state.value.dtlBallValidatorConfiguration
            items.forEach { item ->
                val existing = candidateBallValidation(item, validator.version)
                val faceResult = existing?.result?.takeIf {
                    existing.ballValidatorConfiguration == faceConfiguration.serialized()
                } ?: if (File(item.facePath).isFile && File(item.facePath).canRead()) {
                    validateViewOrUnavailable("Face-On processing failed") {
                        validator.validate(
                            LocalVideo(id = item.captureId, path = item.facePath),
                            item.candidate,
                            item.sourceDurationSeconds,
                            faceConfiguration
                        )
                    }
                } else unavailableBallValidation("Face-On video unavailable")

                val dtlCandidate = synchronizedCandidateForDtl(
                    item.candidate,
                    item.faceRecordingStartedAtSeconds,
                    item.dtlRecordingStartedAtSeconds
                )
                val dtlResult = existing?.dtlResult?.takeIf {
                    existing.dtlVideoIdentity == item.dtlVideoIdentity &&
                        existing.dtlBallValidatorConfiguration == dtlConfiguration.serialized() &&
                        existing.dtlCandidateStartSeconds == dtlCandidate?.startSeconds &&
                        existing.dtlCandidateEndSeconds == dtlCandidate?.endSeconds
                } ?: validateDtlView(item, validator, dtlConfiguration)
                val record = SwingLabBallValidation(
                    captureId = item.captureId,
                    faceVideoIdentity = item.faceVideoIdentity,
                    candidateIndex = item.candidateIndex,
                    candidateStartSeconds = item.candidate.startSeconds,
                    candidateEndSeconds = item.candidate.endSeconds,
                    ballValidatorVersion = validator.version,
                    ballValidatorConfiguration = faceConfiguration.serialized(),
                    result = faceResult,
                    validatedAt = now(),
                    dtlVideoIdentity = item.dtlVideoIdentity,
                    dtlBallValidatorConfiguration = dtlConfiguration.serialized(),
                    dtlResult = dtlResult,
                    combinedResult = fuseBallStateResults(faceResult, dtlResult),
                    dtlCandidateStartSeconds = dtlCandidate?.startSeconds,
                    dtlCandidateEndSeconds = dtlCandidate?.endSeconds
                )
                datasetMutex.withLock {
                    val updated = dataset.copy(
                        ballValidations = dataset.ballValidations.filterNot {
                            it.captureId == item.captureId &&
                                it.faceVideoIdentity == item.faceVideoIdentity &&
                                it.candidateIndex == item.candidateIndex
                        } + record
                    )
                    batchStore.save(updated)
                    dataset = updated
                }
            }
            val refreshedItems = reviewItems()
            _state.update { state ->
                val currentId = state.reviewSession?.current?.stableId
                val currentIndex = refreshedItems.indexOfFirst { it.stableId == currentId }
                    .takeIf { it >= 0 } ?: state.reviewSession?.currentIndex ?: 0
                state.copy(
                    ballValidationRunning = false,
                    reviewSession = state.reviewSession?.let {
                        it.copy(
                            items = refreshedItems,
                            currentIndex = currentIndex.coerceIn(
                                0,
                                (refreshedItems.size - 1).coerceAtLeast(0)
                            )
                        )
                    },
                    ballEvaluationReport = if (publishEvaluation) {
                        dualViewBallValidatorEvaluation(refreshedItems)
                    } else state.ballEvaluationReport
                )
            }
        } catch (cancelled: CancellationException) {
            _state.update { it.copy(ballValidationRunning = false) }
            throw cancelled
        } catch (error: Throwable) {
            _state.update {
                it.copy(
                    ballValidationRunning = false,
                    error = error.message ?: "Ball state validation failed"
                )
            }
        }
    }

    private suspend fun validateDtlView(
        item: SwingLabReviewItem,
        validator: BallStateValidator,
        configuration: BallValidatorConfiguration
    ): BallStateValidationResult {
        val path = item.dtlPath
        if (path == null || !File(path).isFile || !File(path).canRead()) {
            return unavailableBallValidation("DTL video unavailable")
        }
        val dtlCandidate = synchronizedCandidateForDtl(
            item.candidate,
            item.faceRecordingStartedAtSeconds,
            item.dtlRecordingStartedAtSeconds
        ) ?: return unavailableBallValidation("DTL timing metadata unavailable")
        val duration = item.dtlDurationSeconds
            ?: return unavailableBallValidation("DTL duration unavailable")
        if (dtlCandidate.endSeconds < 0.0 || dtlCandidate.startSeconds > duration) {
            return unavailableBallValidation("Synchronized candidate falls outside DTL video")
        }
        return validateViewOrUnavailable("DTL processing failed") {
            validator.validate(
                LocalVideo(id = "${item.captureId}-dtl", path = path),
                dtlCandidate,
                duration,
                configuration
            )
        }
    }

    private suspend fun validateViewOrUnavailable(
        failureReason: String,
        validate: suspend () -> BallStateValidationResult
    ): BallStateValidationResult = try {
        validate()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Throwable) {
        val detail = error.message?.takeIf { it.isNotBlank() }
        unavailableBallValidation(if (detail == null) failureReason else "$failureReason: $detail")
    }

    suspend fun markMissedSwing(captureId: String) {
        loadPersistedData()
        val analysis = dataset.analyses.firstOrNull { it.captureId == captureId } ?: return
        val marker = SwingLabMissedSwing(
            captureId,
            analysis.faceVideoIdentity,
            analysis.detectorVersion,
            analysis.detectorConfiguration,
            true,
            now()
        )
        datasetMutex.withLock {
            val updated = dataset.copy(
                missedSwings = dataset.missedSwings.filterNot { it.captureId == captureId } + marker
            )
            try {
                batchStore.save(updated)
            } catch (error: Throwable) {
                _state.update {
                    it.copy(persistenceError = error.message ?: "Could not save missed-swing label")
                }
                return
            }
            dataset = updated
            publishDatasetState()
        }
    }

    fun selectSavedCapture(captureId: String) {
        val capture = _state.value.savedCaptures.firstOrNull { it.captureId == captureId } ?: return
        if (!capture.faceAvailable || capture.facePath == null) {
            _state.update {
                it.copy(
                    selectedVideo = null,
                    result = null,
                    labels = emptyMap(),
                    containsUndetectedSwing = false,
                    preview = null,
                    error = "Face-On video is missing or unreadable for this capture"
                )
            }
            return
        }
        _state.update {
            it.copy(
                selectedVideo = SwingLabVideo(
                    id = capture.captureId,
                    displayName = capture.captureId,
                    localPath = capture.facePath,
                    byteCount = capture.faceBytes,
                    mimeType = "video/mp4",
                    savedCapture = capture
                ),
                result = null,
                error = null,
                labels = emptyMap(),
                containsUndetectedSwing = false,
                preview = null
            )
        }
    }

    fun beginVideoSelection() {
        if (!_state.value.running && !_state.value.importing) {
            _state.update { it.copy(pickerOpen = true, error = null) }
        }
    }

    fun cancelVideoSelection() {
        _state.update { it.copy(pickerOpen = false) }
    }

    suspend fun acceptVideo(sourceId: String?) {
        if (sourceId == null) {
            cancelVideoSelection()
            return
        }
        _state.update { it.copy(pickerOpen = false, importing = true, error = null) }
        runCatching { importer.import(sourceId) }
            .onSuccess { video ->
                _state.update {
                    it.copy(
                        pickerOpen = false,
                        importing = false,
                        selectedVideo = video,
                        running = false,
                        result = null,
                        error = null,
                        labels = emptyMap(),
                        containsUndetectedSwing = false,
                        preview = null
                    )
                }
            }
            .onFailure { error ->
                _state.update {
                    it.copy(importing = false, error = error.message ?: "Video import failed")
                }
            }
    }

    suspend fun analyze() {
        val video = _state.value.selectedVideo ?: return
        if (_state.value.running || _state.value.importing) return
        _state.update {
            it.copy(running = true, result = null, error = null, labels = emptyMap(),
                containsUndetectedSwing = false, preview = null)
        }
        runCatching {
            detectionEngine.analyze(LocalVideo(id = video.id, path = video.localPath))
                .let { result ->
                    if (video.savedCapture?.faceRecordingStartedAtSeconds == null) result
                    else result.copy(
                        sourceRecordingStartedAtSeconds =
                            video.savedCapture.faceRecordingStartedAtSeconds
                    )
                }
        }.onSuccess { result ->
            _state.update { it.copy(running = false, result = result) }
        }.onFailure { error ->
            _state.update {
                it.copy(running = false, error = error.message ?: "Swing detection failed")
            }
        }
    }

    fun previewCandidate(candidateIndex: Int) {
        val current = _state.value
        val video = current.selectedVideo ?: return
        val result = current.result ?: return
        val candidate = result.candidates.getOrNull(candidateIndex) ?: return
        val bounds = swingLabPreviewBounds(candidate, result.sourceDurationSeconds)
        _state.update {
            it.copy(
                preview = SwingLabPreview(
                    candidateIndex,
                    video.localPath,
                    bounds.first,
                    bounds.second
                )
            )
        }
    }

    fun closePreview() {
        _state.update { it.copy(preview = null) }
    }

    suspend fun labelCandidate(candidateIndex: Int, label: SwingLabDeveloperLabel) {
        require(label != SwingLabDeveloperLabel.CONTAINS_UNDETECTED_SWING)
        val current = _state.value
        val video = current.selectedVideo ?: return
        val result = current.result ?: return
        val candidate = result.candidates.getOrNull(candidateIndex) ?: return
        runCatching { labelStore.save(labelRecord(video, result, candidate, label)) }
            .onSuccess {
                _state.update {
                    it.copy(labels = it.labels + (candidateIndex to label), error = null)
                }
            }
            .onFailure { error ->
                _state.update { it.copy(error = error.message ?: "Could not save label") }
            }
    }

    suspend fun labelUndetectedSwing() {
        val current = _state.value
        val video = current.selectedVideo ?: return
        val result = current.result ?: return
        runCatching {
            labelStore.save(
                labelRecord(
                    video,
                    result,
                    candidate = null,
                    SwingLabDeveloperLabel.CONTAINS_UNDETECTED_SWING
                )
            )
        }.onSuccess {
            _state.update { it.copy(containsUndetectedSwing = true, error = null) }
        }.onFailure { error ->
            _state.update { it.copy(error = error.message ?: "Could not save label") }
        }
    }

    fun resultJson(): String? {
        val current = _state.value
        val video = current.selectedVideo ?: return null
        val result = current.result ?: return null
        return swingLabResultJson(video, result, current.labels, current.containsUndetectedSwing)
    }

    private suspend fun analyzeSavedCapture(capture: SwingLabSavedCapture): SwingLabCachedAnalysis {
        val facePath = requireNotNull(capture.facePath)
        val identity = requireNotNull(capture.faceVideoIdentity)
        val result = detectionEngine.analyze(
            LocalVideo(
                id = capture.captureId,
                path = facePath,
                recordingStartedAtSeconds = capture.faceRecordingStartedAtSeconds
            )
        )
        return SwingLabCachedAnalysis(
            captureId = capture.captureId,
            capturedAtMillis = capture.capturedAtMillis,
            faceVideoIdentity = identity,
            dtlVideoIdentity = capture.dtlVideoIdentity,
            facePath = facePath,
            dtlPath = capture.dtlPath,
            faceRecordingStartedAtSeconds = capture.faceRecordingStartedAtSeconds,
            dtlRecordingStartedAtSeconds = capture.dtlRecordingStartedAtSeconds,
            detectorVersion = SWING_LAB_DETECTOR_VERSION,
            detectorConfiguration = SWING_LAB_DETECTOR_CONFIGURATION,
            sourceDurationSeconds = result.sourceDurationSeconds,
            candidates = result.candidates,
            analysisTimestamp = now(),
            analysisDurationSeconds = result.analysisDurationSeconds,
            backend = result.backend,
            framesAnalyzed = result.framesAnalyzed,
            dtlDurationSeconds = capture.dtlDurationSeconds
        )
    }

    private fun SwingLabCachedAnalysis.matches(capture: SwingLabSavedCapture): Boolean =
        captureId == capture.captureId &&
            faceVideoIdentity == capture.faceVideoIdentity &&
            detectorVersion == SWING_LAB_DETECTOR_VERSION &&
            detectorConfiguration == SWING_LAB_DETECTOR_CONFIGURATION

    private fun reviewItems(): List<SwingLabReviewItem> = currentAnalyses()
        .sortedByDescending(SwingLabCachedAnalysis::capturedAtMillis)
        .flatMap { analysis ->
            val savedCapture = _state.value.savedCaptures.firstOrNull {
                it.captureId == analysis.captureId
            }
            analysis.candidates.mapIndexed { index, candidate ->
                val decision = dataset.decisions.lastOrNull {
                    it.captureId == analysis.captureId &&
                        it.faceVideoIdentity == analysis.faceVideoIdentity &&
                        it.candidateIndex == index &&
                        it.detectorVersion == analysis.detectorVersion &&
                        it.detectorConfiguration == analysis.detectorConfiguration
                }
                SwingLabReviewItem(
                    captureId = analysis.captureId,
                    capturedAtMillis = analysis.capturedAtMillis,
                    candidateIndex = index,
                    candidate = candidate,
                    faceVideoIdentity = analysis.faceVideoIdentity,
                    facePath = analysis.facePath,
                    dtlPath = savedCapture?.dtlPath ?: analysis.dtlPath,
                    faceRecordingStartedAtSeconds = savedCapture?.faceRecordingStartedAtSeconds
                        ?: analysis.faceRecordingStartedAtSeconds,
                    dtlRecordingStartedAtSeconds = savedCapture?.dtlRecordingStartedAtSeconds
                        ?: analysis.dtlRecordingStartedAtSeconds,
                    detectorVersion = analysis.detectorVersion,
                    detectorConfiguration = analysis.detectorConfiguration,
                    sourceDurationSeconds = analysis.sourceDurationSeconds,
                    label = decision?.label?.let {
                        runCatching { SwingLabDeveloperLabel.valueOf(it) }.getOrNull()
                    },
                    firstLabeledAt = decision?.firstLabeledAt,
                    analysisTimestamp = analysis.analysisTimestamp,
                    verifierEnabled = swingVerifier != null,
                    notSwingSubtype = decision?.notSwingSubtype?.let {
                        runCatching { SwingLabNotSwingSubtype.valueOf(it) }.getOrNull()
                    },
                    ballValidation = null,
                    dtlDurationSeconds = savedCapture?.dtlDurationSeconds
                        ?: analysis.dtlDurationSeconds,
                    dtlVideoIdentity = savedCapture?.dtlVideoIdentity ?: analysis.dtlVideoIdentity
                ).let { it.copy(ballValidation = currentBallValidation(it),
                    verifierPrediction = currentVerifierPrediction(it)) }
            }
        }

    private fun currentAnalyses() = dataset.analyses.filter {
        it.detectorVersion == SWING_LAB_DETECTOR_VERSION &&
            it.detectorConfiguration == SWING_LAB_DETECTOR_CONFIGURATION
    }

    private fun candidateBallValidation(
        item: SwingLabReviewItem,
        validatorVersion: String
    ): SwingLabBallValidation? = dataset.ballValidations.lastOrNull {
        it.captureId == item.captureId &&
            it.faceVideoIdentity == item.faceVideoIdentity &&
            it.candidateIndex == item.candidateIndex &&
            it.candidateStartSeconds == item.candidate.startSeconds &&
            it.candidateEndSeconds == item.candidate.endSeconds &&
            it.ballValidatorVersion == validatorVersion
    }

    private fun currentBallValidation(item: SwingLabReviewItem): SwingLabBallValidation? {
        val validator = ballValidator ?: return null
        val faceConfiguration = _state.value.ballValidatorConfiguration
        val dtlConfiguration = _state.value.dtlBallValidatorConfiguration
        return candidateBallValidation(item, validator.version)?.takeIf {
            it.ballValidatorConfiguration == faceConfiguration.serialized() &&
                it.dtlVideoIdentity == item.dtlVideoIdentity &&
                it.dtlBallValidatorConfiguration == dtlConfiguration.serialized() &&
                it.dtlCandidateStartSeconds == synchronizedCandidateForDtl(
                    item.candidate,
                    item.faceRecordingStartedAtSeconds,
                    item.dtlRecordingStartedAtSeconds
                )?.startSeconds &&
                it.dtlCandidateEndSeconds == synchronizedCandidateForDtl(
                    item.candidate,
                    item.faceRecordingStartedAtSeconds,
                    item.dtlRecordingStartedAtSeconds
                )?.endSeconds
        }
    }

    private fun publishDatasetState() {
        val analyses = currentAnalyses()
        val candidateCount = analyses.sumOf { it.candidates.size }
        val validKeys = analyses.flatMap { analysis ->
            analysis.candidates.indices.map { index ->
                SwingLabReviewKey(
                    analysis.captureId,
                    analysis.faceVideoIdentity,
                    index,
                    analysis.detectorVersion,
                    analysis.detectorConfiguration
                )
            }
        }.toSet()
        val reviewed = dataset.decisions.map {
            SwingLabReviewKey(
                it.captureId,
                it.faceVideoIdentity,
                it.candidateIndex,
                it.detectorVersion,
                it.detectorConfiguration
            )
        }.toSet().count { it in validKeys }
        _state.update {
            it.copy(
                progressCounts = SwingLabProgressCounts(analyses.size, candidateCount, reviewed),
                analyzedCaptureIds = analyses.mapTo(linkedSetOf()) { it.captureId },
                missedSwingCaptureIds = dataset.missedSwings
                    .filter { missed -> analyses.any {
                        it.captureId == missed.captureId &&
                            it.faceVideoIdentity == missed.faceVideoIdentity &&
                            it.detectorVersion == missed.detectorVersion &&
                            it.detectorConfiguration == missed.detectorConfiguration
                    } }
                    .mapTo(linkedSetOf()) { it.captureId }
            )
        }
    }

    private fun labelRecord(
        video: SwingLabVideo,
        result: SwingDetectionResult,
        candidate: SwingCandidate?,
        label: SwingLabDeveloperLabel
    ) = SwingLabLabelRecord(
        videoId = video.id,
        videoDisplayName = video.displayName,
        candidateStartSeconds = candidate?.startSeconds,
        candidateEndSeconds = candidate?.endSeconds,
        peakMotionSeconds = candidate?.peakMotionSeconds,
        score = candidate?.score,
        label = label.name,
        detectorVersion = SWING_LAB_DETECTOR_VERSION,
        detectorConfiguration = SWING_LAB_DETECTOR_CONFIGURATION,
        createdAt = now()
    )
}

class InMemorySwingLabBatchStore(
    initial: SwingLabBatchDataset = SwingLabBatchDataset()
) : SwingLabBatchStore {
    private var dataset = initial
    override suspend fun load(): SwingLabBatchDataset = dataset
    override suspend fun save(dataset: SwingLabBatchDataset) {
        this.dataset = dataset
    }
}

private data class SwingLabReviewKey(
    val captureId: String,
    val faceVideoIdentity: String,
    val candidateIndex: Int,
    val detectorVersion: String,
    val detectorConfiguration: String
)

enum class BallEvaluationView { FACE_ON, DTL, COMBINED }

fun dualViewBallValidatorEvaluation(
    items: List<SwingLabReviewItem>
) = DualViewBallValidatorEvaluationReport(
    faceOn = ballValidatorEvaluation(items, BallEvaluationView.FACE_ON),
    dtl = ballValidatorEvaluation(items, BallEvaluationView.DTL),
    combined = ballValidatorEvaluation(items, BallEvaluationView.COMBINED)
)

fun ballValidatorEvaluation(
    items: List<SwingLabReviewItem>,
    view: BallEvaluationView = BallEvaluationView.COMBINED
): BallValidatorEvaluationReport {
    val eligible = items.filter {
        it.label == SwingLabDeveloperLabel.REAL_SWING ||
            it.label == SwingLabDeveloperLabel.PRACTICE_SWING
    }
    fun classification(item: SwingLabReviewItem): BallShotClassification? = when (view) {
        BallEvaluationView.FACE_ON -> item.ballValidation?.result?.classification
        BallEvaluationView.DTL -> item.ballValidation?.dtlResult?.classification
        BallEvaluationView.COMBINED -> item.ballValidation?.combinedResult?.classification
    }
    fun preObservation(item: SwingLabReviewItem): BallObservation? = when (view) {
        BallEvaluationView.FACE_ON -> item.ballValidation?.result?.ballBefore
        BallEvaluationView.DTL -> item.ballValidation?.dtlResult?.ballBefore
        BallEvaluationView.COMBINED -> null
    }
    fun count(label: SwingLabDeveloperLabel, expected: BallShotClassification) =
        eligible.count { it.label == label && classification(it) == expected }
    val realAsReal = count(SwingLabDeveloperLabel.REAL_SWING, BallShotClassification.REAL_SHOT)
    val realAsPractice = count(
        SwingLabDeveloperLabel.REAL_SWING,
        BallShotClassification.PRACTICE_SWING
    )
    val realAsUnknown = eligible.count {
        it.label == SwingLabDeveloperLabel.REAL_SWING &&
            (classification(it) == null || classification(it) == BallShotClassification.UNKNOWN)
    }
    val practiceAsReal = count(
        SwingLabDeveloperLabel.PRACTICE_SWING,
        BallShotClassification.REAL_SHOT
    )
    val practiceAsPractice = count(
        SwingLabDeveloperLabel.PRACTICE_SWING,
        BallShotClassification.PRACTICE_SWING
    )
    val practiceAsUnknown = eligible.count {
        it.label == SwingLabDeveloperLabel.PRACTICE_SWING &&
            (classification(it) == null || classification(it) == BallShotClassification.UNKNOWN)
    }
    return BallValidatorEvaluationReport(
        evaluatedRealSwings = eligible.count { it.label == SwingLabDeveloperLabel.REAL_SWING },
        evaluatedPracticeSwings = eligible.count {
            it.label == SwingLabDeveloperLabel.PRACTICE_SWING
        },
        realShotCorrect = realAsReal,
        practiceSwingCorrect = practiceAsPractice,
        unknownCount = realAsUnknown + practiceAsUnknown,
        incorrectCount = realAsPractice + practiceAsReal,
        realAsReal = realAsReal,
        realAsPractice = realAsPractice,
        realAsUnknown = realAsUnknown,
        practiceAsReal = practiceAsReal,
        practiceAsPractice = practiceAsPractice,
        practiceAsUnknown = practiceAsUnknown,
        conflicts = if (view == BallEvaluationView.COMBINED) eligible.count {
            it.ballValidation?.combinedResult?.conflict == true
        } else 0,
        preBallFound = eligible.count { preObservation(it)?.visible == true },
        preBallNotFound = if (view == BallEvaluationView.COMBINED) 0 else eligible.count {
            preObservation(it)?.visible != true
        }
    )
}

fun swingLabPreviewBounds(
    candidate: SwingCandidate,
    sourceDurationSeconds: Double,
    preRollSeconds: Double = 0.5,
    postRollSeconds: Double = 0.8
): Pair<Double, Double> {
    require(sourceDurationSeconds >= 0.0)
    val start = (candidate.startSeconds - preRollSeconds).coerceAtLeast(0.0)
    val end = (candidate.endSeconds + postRollSeconds).coerceAtMost(sourceDurationSeconds)
    return start.coerceAtMost(end) to end
}

fun swingLabReviewPreview(
    item: SwingLabReviewItem,
    isReadable: (String) -> Boolean = { path -> File(path).isFile && File(path).canRead() }
): SwingLabPreview {
    val bounds = swingLabPreviewBounds(item.candidate, item.sourceDurationSeconds)
    return SwingLabPreview(
        candidateIndex = item.candidateIndex,
        localPath = item.facePath,
        startSeconds = bounds.first,
        endSeconds = bounds.second,
        stableId = item.stableId,
        available = isReadable(item.facePath)
    )
}

fun swingLabDtlReviewPreview(
    item: SwingLabReviewItem,
    isReadable: (String) -> Boolean = { path -> File(path).isFile && File(path).canRead() }
): SwingLabPreview? {
    val path = item.dtlPath ?: return null
    val duration = item.dtlDurationSeconds ?: return null
    val candidate = synchronizedCandidateForDtl(
        item.candidate,
        item.faceRecordingStartedAtSeconds,
        item.dtlRecordingStartedAtSeconds
    ) ?: return null
    val bounds = swingLabPreviewBounds(candidate, duration)
    return SwingLabPreview(
        candidateIndex = item.candidateIndex,
        localPath = path,
        startSeconds = bounds.first,
        endSeconds = bounds.second,
        stableId = "${item.stableId}|dtl|$path|${bounds.first}|${bounds.second}",
        available = isReadable(path)
    )
}

class SwingLabImportCache(private val cacheDirectory: File) {
    fun import(displayName: String, mimeType: String?, input: InputStream): SwingLabVideo {
        require(isSupportedSwingLabVideo(displayName, mimeType)) {
            "Unsupported video type. Select a locally readable video file."
        }
        cacheDirectory.mkdirs()
        val temporary = File.createTempFile("import-", ".video", cacheDirectory)
        return try {
            val digest = MessageDigest.getInstance("SHA-256")
            var byteCount = 0L
            temporary.outputStream().buffered().use { output ->
                input.use { source ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    while (true) {
                        val count = source.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                        digest.update(buffer, 0, count)
                        byteCount += count
                    }
                }
            }
            require(byteCount > 0) { "Selected video is empty" }
            val id = digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
            val extension = displayName.substringAfterLast('.', "mp4")
                .lowercase(Locale.US).takeIf { it in SUPPORTED_VIDEO_EXTENSIONS } ?: "mp4"
            val destination = File(cacheDirectory, "selected-$id.$extension")
            cacheDirectory.listFiles()?.filter { it != temporary && it != destination }
                ?.forEach(File::delete)
            if (destination.exists()) destination.delete()
            require(temporary.renameTo(destination)) { "Could not prepare selected video" }
            SwingLabVideo(id, displayName, destination.absolutePath, byteCount, mimeType)
        } catch (error: Throwable) {
            temporary.delete()
            throw error
        }
    }

    fun clear() {
        cacheDirectory.listFiles()?.forEach(File::delete)
    }
}

fun isSupportedSwingLabVideo(displayName: String, mimeType: String?): Boolean {
    if (mimeType?.startsWith("video/", ignoreCase = true) == true) return true
    return displayName.substringAfterLast('.', "").lowercase(Locale.US) in SUPPORTED_VIDEO_EXTENSIONS
}

const val SWING_LAB_DETECTOR_VERSION = "android-motion-v1"
const val SWING_LAB_DETECTOR_CONFIGURATION =
    "width=320,fps=10,blur=2,pixelDiff=20,smoothing=0.3,motion=0.015," +
        "minRegion=0.5,maxRegion=5.0,mergeGap=0.5,scoreSaturation=0.12,roi=full"

private val SUPPORTED_VIDEO_EXTENSIONS = setOf("mp4", "m4v", "mov", "3gp", "webm", "mkv")

fun swingLabResultJson(
    video: SwingLabVideo,
    result: SwingDetectionResult,
    labels: Map<Int, SwingLabDeveloperLabel>,
    containsUndetectedSwing: Boolean
): String = buildString {
    fun escaped(value: String) = value.replace("\\", "\\\\").replace("\"", "\\\"")
    append("{\n  \"videoId\": \"").append(escaped(video.id)).append("\",")
    append("\n  \"displayName\": \"").append(escaped(video.displayName)).append("\",")
    append("\n  \"detectorVersion\": \"").append(SWING_LAB_DETECTOR_VERSION).append("\",")
    append("\n  \"detectorConfiguration\": \"")
        .append(escaped(SWING_LAB_DETECTOR_CONFIGURATION)).append("\",")
    append("\n  \"backend\": \"").append(escaped(result.backend)).append("\",")
    append("\n  \"sourceDurationSeconds\": ").append(result.sourceDurationSeconds).append(',')
    append("\n  \"analysisDurationSeconds\": ").append(result.analysisDurationSeconds).append(',')
    append("\n  \"processingRatio\": ").append(result.processingRatio).append(',')
    append("\n  \"framesAnalyzed\": ").append(result.framesAnalyzed).append(',')
    append("\n  \"containsUndetectedSwing\": ").append(containsUndetectedSwing).append(',')
    append("\n  \"candidates\": [")
    result.candidates.forEachIndexed { index, candidate ->
        if (index > 0) append(',')
        append("\n    {\"startSeconds\": ").append(candidate.startSeconds)
        append(", \"endSeconds\": ").append(candidate.endSeconds)
        append(", \"peakMotionSeconds\": ").append(candidate.peakMotionSeconds)
        append(", \"score\": ").append(candidate.score)
        labels[index]?.let { append(", \"label\": \"").append(it.name).append('"') }
        append('}')
    }
    append("\n  ]\n}")
}
