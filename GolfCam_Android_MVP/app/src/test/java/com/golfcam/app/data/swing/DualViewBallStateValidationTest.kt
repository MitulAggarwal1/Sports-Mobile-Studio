package com.golfcam.app.data.swing

import com.golfcam.app.domain.LocalVideo
import com.golfcam.app.domain.SwingCandidate
import com.golfcam.app.domain.SwingDetectionEngine
import com.golfcam.app.domain.SwingDetectionResult
import java.io.File
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DualViewBallStateValidationTest {
    private val candidate = SwingCandidate(3.0, 4.0, 3.5, 0.8)

    @Test
    fun synchronizedCandidateUsesAbsoluteCaptureTime() {
        val dtl = synchronizedCandidateForDtl(candidate, 100.25, 99.75)!!

        assertEquals(3.5, dtl.startSeconds, 0.0)
        assertEquals(4.5, dtl.endSeconds, 0.0)
        assertEquals(4.0, dtl.peakMotionSeconds, 0.0)
        assertNull(synchronizedCandidateForDtl(candidate, null, 99.75))
    }

    @Test
    fun faceOnlyAndDtlOnlyKnownResultsAreUsed() {
        val real = result(BallShotClassification.REAL_SHOT, 0.82f)
        val practice = result(BallShotClassification.PRACTICE_SWING, 0.77f)
        val unknown = unavailableBallValidation("video unavailable")

        val faceOnly = fuseBallStateResults(real, unknown)
        val dtlOnly = fuseBallStateResults(unknown, practice)

        assertEquals(BallShotClassification.REAL_SHOT, faceOnly.classification)
        assertEquals(0.82f, faceOnly.confidence, 0f)
        assertTrue(faceOnly.reason.contains("Face-On"))
        assertEquals(BallShotClassification.PRACTICE_SWING, dtlOnly.classification)
        assertEquals(0.77f, dtlOnly.confidence, 0f)
        assertTrue(dtlOnly.reason.contains("DTL"))
    }

    @Test
    fun agreementBoostsConfidence() {
        val combined = fuseBallStateResults(
            result(BallShotClassification.REAL_SHOT, 0.8f),
            result(BallShotClassification.REAL_SHOT, 0.7f)
        )

        assertEquals(BallShotClassification.REAL_SHOT, combined.classification)
        assertTrue(combined.confidence > 0.8f)
        assertFalse(combined.conflict)
    }

    @Test
    fun realShotEvidenceWinsWhenViewsDiffer() {
        val combined = fuseBallStateResults(
            result(BallShotClassification.REAL_SHOT),
            result(BallShotClassification.PRACTICE_SWING)
        )

        assertEquals(BallShotClassification.REAL_SHOT, combined.classification)
        assertTrue(combined.conflict)
        assertTrue(combined.reason.contains("Face-On indicates a real shot"))
    }

    @Test
    fun technicalFailuresInBothViewsRemainUnknown() {
        val combined = fuseBallStateResults(
            unavailableBallValidation("Face-On unavailable"),
            unavailableBallValidation("DTL unavailable")
        )

        assertEquals(BallShotClassification.UNKNOWN, combined.classification)
        assertFalse(combined.conflict)
    }

    @Test
    fun faceProcessingFailureDoesNotPreventDtlResult() = runTest {
        val face = temporaryVideo("face-failure")
        val dtl = temporaryVideo("dtl-success")
        val store = Store(dataset(face, dtl, timing = true))
        val controller = controller(
            store,
            object : BallStateValidator {
                override val version = BALL_VALIDATOR_VERSION

                override suspend fun validate(
                    video: LocalVideo,
                    candidate: SwingCandidate,
                    sourceDurationSeconds: Double,
                    configuration: BallValidatorConfiguration
                ): BallStateValidationResult {
                    if (!video.id.endsWith("-dtl")) error("decode failure")
                    return result(BallShotClassification.REAL_SHOT, 0.91f)
                }
            }
        )

        controller.startReview(false)
        controller.validateCurrentReviewItem()

        val record = store.dataset.ballValidations.single()
        assertEquals(BallShotClassification.UNKNOWN, record.result.classification)
        assertTrue(record.result.reason.contains("Face-On processing failed"))
        assertEquals(BallShotClassification.REAL_SHOT, record.dtlResult!!.classification)
        assertEquals(BallShotClassification.REAL_SHOT, record.combinedResult!!.classification)
    }

    @Test
    fun noDetectionInBothViewsIsPracticeButDtlRealShotOverridesFacePractice() {
        val noDetection = LumaBallStateAnalyzer().validate(
            List(5) { blankFrame() }, List(5) { blankFrame() }
        )
        val bothNoDetection = fuseBallStateResults(noDetection, noDetection)
        val dtlReal = fuseBallStateResults(
            noDetection, result(BallShotClassification.REAL_SHOT, 0.88f)
        )

        assertEquals(BallShotClassification.PRACTICE_SWING, noDetection.classification)
        assertEquals(BallShotClassification.PRACTICE_SWING, bothNoDetection.classification)
        assertEquals(BallShotClassification.REAL_SHOT, dtlReal.classification)
        assertEquals(0.88f, dtlReal.confidence, 0f)
    }

    @Test
    fun overlayMappingAccountsForLandscapeAndPortraitLetterboxing() {
        val face = mapNormalizedRoiToFittedContent(
            NormalizedRoi(0.2, 0.5, 0.6, 0.4), 1920, 1080, 1000f, 1000f
        )
        val dtl = mapNormalizedRoiToFittedContent(
            NormalizedRoi(0.1, 0.6, 0.5, 0.3), 1080, 1920, 1000f, 500f
        )

        assertEquals(200f, face.left, 0.01f)
        assertEquals(500f, face.top, 0.01f)
        assertEquals(600f, face.width, 0.01f)
        assertEquals(225f, face.height, 0.01f)
        assertEquals(387.5f, dtl.left, 0.01f)
        assertEquals(300f, dtl.top, 0.01f)
        assertEquals(140.625f, dtl.width, 0.01f)
        assertEquals(150f, dtl.height, 0.01f)
    }

    @Test
    fun changingOneRoiInvalidatesOnlyThatViewAndSourcesStayUnchanged() = runTest {
        val face = temporaryVideo("face")
        val dtl = temporaryVideo("dtl")
        val faceBytes = face.readBytes()
        val dtlBytes = dtl.readBytes()
        val store = Store(dataset(face, dtl, timing = true))
        val validator = RecordingValidator()
        val controller = controller(store, validator)
        controller.startReview(false)

        controller.validateCurrentReviewItem()
        assertEquals(listOf(face.absolutePath, dtl.absolutePath), validator.paths)
        assertEquals(3.0, validator.candidates[0].startSeconds, 0.0)
        assertEquals(3.5, validator.candidates[1].startSeconds, 0.0)

        validator.paths.clear()
        validator.candidates.clear()
        controller.setBallRoi(BallCameraView.DTL, NormalizedRoi(0.1, 0.6, 0.7, 0.3))
        assertEquals(0.2, controller.state.value.ballValidatorConfiguration.roi.x, 0.0)
        assertEquals(0.1, controller.state.value.dtlBallValidatorConfiguration.roi.x, 0.0)
        assertEquals(0.2, store.dataset.faceBallValidatorConfiguration.roi.x, 0.0)
        assertEquals(0.1, store.dataset.dtlBallValidatorConfiguration.roi.x, 0.0)
        controller.validateCurrentReviewItem()
        assertEquals(listOf(dtl.absolutePath), validator.paths)

        validator.paths.clear()
        validator.candidates.clear()
        controller.setBallRoi(BallCameraView.FACE_ON, NormalizedRoi(0.1, 0.5, 0.7, 0.4))
        controller.validateCurrentReviewItem()
        assertEquals(listOf(face.absolutePath), validator.paths)
        assertTrue(faceBytes.contentEquals(face.readBytes()))
        assertTrue(dtlBytes.contentEquals(dtl.readBytes()))
        face.delete()
        dtl.delete()
    }

    @Test
    fun confidenceAndNmsChangesInvalidateOnlyConfiguredView() = runTest {
        val face = temporaryVideo("face-threshold")
        val dtl = temporaryVideo("dtl-threshold")
        val store = Store(dataset(face, dtl, timing = true))
        val validator = RecordingValidator()
        val controller = controller(store, validator)
        controller.startReview(false)
        controller.validateCurrentReviewItem()

        validator.paths.clear()
        val changed = controller.state.value.dtlBallValidatorConfiguration.copy(
            minimumDetectionConfidence = 0.22f,
            nmsIouThreshold = 0.55f
        )
        controller.setBallConfiguration(BallCameraView.DTL, changed)
        controller.validateCurrentReviewItem()

        assertEquals(listOf(dtl.absolutePath), validator.paths)
        assertEquals(0.22f, store.dataset.dtlBallValidatorConfiguration.minimumDetectionConfidence)
        assertEquals(0.55f, store.dataset.dtlBallValidatorConfiguration.nmsIouThreshold)
        assertEquals(0.15f, store.dataset.faceBallValidatorConfiguration.minimumDetectionConfidence)
        face.delete()
        dtl.delete()
    }

    @Test
    fun missingDtlFallsBackToFaceWithoutCrash() = runTest {
        val face = temporaryVideo("face-only")
        val store = Store(dataset(face, null, timing = true))
        val validator = RecordingValidator()
        val controller = controller(store, validator)
        controller.startReview(false)

        controller.validateCurrentReviewItem()

        val record = store.dataset.ballValidations.single()
        assertEquals(listOf(face.absolutePath), validator.paths)
        assertEquals(BallShotClassification.UNKNOWN, record.dtlResult!!.classification)
        assertTrue(record.dtlResult!!.reason.contains("unavailable", true))
        assertEquals(BallShotClassification.REAL_SHOT, record.combinedResult!!.classification)
        face.delete()
    }

    @Test
    fun missingTimingDoesNotGuessDtlAlignment() = runTest {
        val face = temporaryVideo("face-no-timing")
        val dtl = temporaryVideo("dtl-no-timing")
        val store = Store(dataset(face, dtl, timing = false))
        val validator = RecordingValidator()
        val controller = controller(store, validator)
        controller.startReview(false)

        controller.validateCurrentReviewItem()

        val record = store.dataset.ballValidations.single()
        assertEquals(listOf(face.absolutePath), validator.paths)
        assertEquals("DTL timing metadata unavailable", record.dtlResult!!.reason)
        face.delete()
        dtl.delete()
    }

    @Test
    fun metricsAreReportedForEachViewAndCombinedConflicts() {
        val real = reviewItem(
            SwingLabDeveloperLabel.REAL_SWING,
            BallShotClassification.REAL_SHOT,
            BallShotClassification.REAL_SHOT
        )
        val practiceConflict = reviewItem(
            SwingLabDeveloperLabel.PRACTICE_SWING,
            BallShotClassification.PRACTICE_SWING,
            BallShotClassification.REAL_SHOT
        )

        val report = dualViewBallValidatorEvaluation(listOf(real, practiceConflict))

        assertEquals(2, report.faceOn.coveredCount)
        assertEquals(2, report.faceOn.realShotCorrect + report.faceOn.practiceSwingCorrect)
        assertEquals(1, report.dtl.incorrectCount)
        assertEquals(1, report.combined.realShotCorrect)
        assertEquals(0, report.combined.unknownCount)
        assertEquals(1, report.combined.conflicts)
        assertEquals(1.0, report.combined.coverage, 0.0)
        assertEquals(0.5, report.combined.overallAccuracy, 0.0)
    }

    private fun reviewItem(
        label: SwingLabDeveloperLabel,
        faceClass: BallShotClassification,
        dtlClass: BallShotClassification
    ): SwingLabReviewItem {
        val face = result(faceClass)
        val dtl = result(dtlClass)
        val record = SwingLabBallValidation(
            "capture", "face-id", 0, 3.0, 4.0, BALL_VALIDATOR_VERSION,
            "face-config", face, "now", "dtl-id", "dtl-config", dtl,
            fuseBallStateResults(face, dtl)
        )
        return SwingLabReviewItem(
            "capture", 1L, 0, candidate, "face-id", "/face", "/dtl", 100.0, 100.0,
            SWING_LAB_DETECTOR_VERSION, SWING_LAB_DETECTOR_CONFIGURATION, 10.0, label,
            record, 10.0, "dtl-id"
        )
    }

    private fun controller(store: Store, validator: BallStateValidator) = SwingDetectionLabController(
        SwingLabVideoImporter { error("unused") },
        object : SwingDetectionEngine {
            override suspend fun analyze(video: LocalVideo): SwingDetectionResult = error("unused")
        },
        SwingLabLabelStore { },
        store,
        validator
    )

    private fun dataset(face: File, dtl: File?, timing: Boolean): SwingLabBatchDataset {
        val analysis = SwingLabCachedAnalysis(
            captureId = "capture",
            capturedAtMillis = 1L,
            faceVideoIdentity = "face-id",
            dtlVideoIdentity = dtl?.let { "dtl-id" },
            facePath = face.absolutePath,
            dtlPath = dtl?.absolutePath,
            faceRecordingStartedAtSeconds = if (timing) 100.0 else null,
            dtlRecordingStartedAtSeconds = if (timing) 99.5 else null,
            detectorVersion = SWING_LAB_DETECTOR_VERSION,
            detectorConfiguration = SWING_LAB_DETECTOR_CONFIGURATION,
            sourceDurationSeconds = 10.0,
            candidates = listOf(candidate),
            analysisTimestamp = "now",
            analysisDurationSeconds = 1.0,
            backend = "test",
            framesAnalyzed = 10,
            dtlDurationSeconds = dtl?.let { 10.0 }
        )
        return SwingLabBatchDataset(analyses = listOf(analysis))
    }

    private fun result(
        classification: BallShotClassification,
        confidence: Float = 0.8f
    ) = BallStateValidationResult(
        classification, confidence, BallObservation(true, confidence, 10f, 10f, 4f),
        BallObservation(false, confidence), null, 1f, 10, 0.01, "test evidence"
    )

    private fun blankFrame() = LumaFrame(0.0, 100, 100, ByteArray(10_000) { 40 })

    private fun temporaryVideo(name: String) = File.createTempFile(name, ".mp4").apply {
        writeBytes(name.encodeToByteArray())
    }

    private class RecordingValidator : BallStateValidator {
        override val version = BALL_VALIDATOR_VERSION
        val paths = mutableListOf<String>()
        val candidates = mutableListOf<SwingCandidate>()
        override suspend fun validate(
            video: LocalVideo,
            candidate: SwingCandidate,
            sourceDurationSeconds: Double,
            configuration: BallValidatorConfiguration
        ): BallStateValidationResult {
            paths += video.path
            candidates += candidate
            return BallStateValidationResult(
                BallShotClassification.REAL_SHOT, 0.8f,
                BallObservation(true, 0.8f, 10f, 10f, 4f),
                BallObservation(false, 0.8f), null, 1f, 10, 0.01,
                "test"
            )
        }
    }

    private class Store(initial: SwingLabBatchDataset) : SwingLabBatchStore {
        var dataset = initial
        override suspend fun load() = dataset
        override suspend fun save(dataset: SwingLabBatchDataset) { this.dataset = dataset }
    }
}
