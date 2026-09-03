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

class BallStateValidationTest {
    private val candidate = SwingCandidate(3.0, 4.0, 3.5, 0.8)
    private val analyzer = LumaBallStateAnalyzer()

    @Test
    fun stableBallBeforeAndAfterIsPracticeSwing() {
        val result = analyzer.validate(framesAt(40, 70), framesAt(42, 69))

        assertEquals(BallShotClassification.PRACTICE_SWING, result.classification)
        assertTrue(result.ballBefore.visible)
        assertTrue(result.ballAfter.visible)
        assertTrue(requireNotNull(result.displacementPixels) < 7f)
    }

    @Test
    fun stableBallBeforeAndAbsentAfterIsRealShot() {
        val result = analyzer.validate(framesAt(40, 70), blankFrames())

        assertEquals(BallShotClassification.REAL_SHOT, result.classification)
        assertTrue(result.ballBefore.visible)
        assertFalse(result.ballAfter.visible)
        assertTrue(result.disappearanceEvidence >= 0.6f)
    }

    @Test
    fun stableBallBeforeAndDisplacedAfterIsRealShot() {
        val result = analyzer.validate(framesAt(40, 70), framesAt(65, 75))

        assertEquals(BallShotClassification.REAL_SHOT, result.classification)
        assertTrue(requireNotNull(result.displacementPixels) >= 12f)
    }

    @Test
    fun noReliablePreBallIsPracticeSwing() {
        val result = analyzer.validate(blankFrames(), framesAt(40, 70))

        assertEquals(BallShotClassification.PRACTICE_SWING, result.classification)
        assertFalse(result.ballBefore.visible)
        assertTrue(result.ballAfter.visible)
        assertEquals("No pre-swing ball detected", result.reason)
    }

    @Test
    fun noBallDetectedAnywhereIsPracticeSwing() {
        val result = analyzer.validate(blankFrames(), blankFrames())

        assertEquals(BallShotClassification.PRACTICE_SWING, result.classification)
        assertFalse(result.ballBefore.visible)
        assertFalse(result.ballAfter.visible)
    }

    @Test
    fun noisySingleFrameFalseBallIsIgnored() {
        val pre = blankFrames().toMutableList().also { it[2] = frameWithBall(40, 70, 2.0) }

        val result = analyzer.validate(pre, blankFrames())

        assertEquals(BallShotClassification.PRACTICE_SWING, result.classification)
    }

    @Test
    fun temporalMedianRejectsOneSpatialOutlier() {
        val pre = listOf(
            frameWithBall(39, 70, 0.0),
            frameWithBall(40, 69, 0.1),
            frameWithBall(41, 70, 0.2),
            frameWithBall(40, 71, 0.3),
            frameWithBall(75, 75, 0.4)
        )

        val result = analyzer.validate(pre, framesAt(40, 70))

        assertEquals(BallShotClassification.PRACTICE_SWING, result.classification)
        assertEquals(40f, requireNotNull(result.ballBefore.centerX), 1f)
        assertEquals(70f, requireNotNull(result.ballBefore.centerY), 1f)
    }

    @Test
    fun candidateWindowsClampAtVideoBoundaries() {
        val start = ballEvaluationWindows(SwingCandidate(0.1, 0.4, 0.2, 0.5), 1.0)
        val end = ballEvaluationWindows(SwingCandidate(0.7, 0.95, 0.8, 0.5), 1.0)

        assertTrue(start.preSampleSeconds.all { it in 0.0..1.0 })
        assertEquals(0.0, start.preSampleSeconds.first(), 0.0)
        assertTrue(end.postSampleSeconds.all { it in 0.0..1.0 })
        assertEquals(1.0, end.postSampleSeconds.last(), 0.0)
    }

    @Test
    fun normalizedRoiProducesClampedPixelBounds() {
        assertEquals(PixelRoi(20, 55, 80, 95), roiBounds(NormalizedRoi(0.2, 0.55, 0.6, 0.4), 100, 100))
        assertEquals(PixelRoi(90, 90, 100, 100), roiBounds(NormalizedRoi(0.9, 0.9, 0.1, 0.1), 100, 100))
    }

    @Test
    fun evaluationMapsHumanLabelsAndCountsUnknownInCoverage() {
        val items = listOf(
            reviewItem(SwingLabDeveloperLabel.REAL_SWING, BallShotClassification.REAL_SHOT, 0),
            reviewItem(SwingLabDeveloperLabel.REAL_SWING, BallShotClassification.UNKNOWN, 1),
            reviewItem(SwingLabDeveloperLabel.PRACTICE_SWING, BallShotClassification.REAL_SHOT, 2),
            reviewItem(SwingLabDeveloperLabel.PRACTICE_SWING, BallShotClassification.PRACTICE_SWING, 3),
            reviewItem(SwingLabDeveloperLabel.NOT_A_SWING, BallShotClassification.REAL_SHOT, 4)
        )

        val report = ballValidatorEvaluation(items)

        assertEquals(2, report.evaluatedRealSwings)
        assertEquals(2, report.evaluatedPracticeSwings)
        assertEquals(1, report.realShotCorrect)
        assertEquals(1, report.practiceSwingCorrect)
        assertEquals(1, report.unknownCount)
        assertEquals(1, report.incorrectCount)
        assertEquals(0.75, report.coverage, 0.0)
        assertEquals(1.0, report.realShotAccuracy, 0.0)
        assertEquals(0.5, report.practiceSwingAccuracy, 0.0)
        assertEquals(2.0 / 3.0, report.overallAccuracy, 0.0)
        assertEquals(1, report.falseRealShots)
        assertEquals(0, report.falsePracticeSwings)
    }

    @Test
    fun staleCacheIsReplacedWithoutChangingHumanLabelOrSource() = runTest {
        val source = File.createTempFile("ball-validator-source", ".mp4")
        source.writeBytes(byteArrayOf(1, 2, 3, 4, 5))
        val original = source.readBytes()
        val analysis = cachedAnalysis(source)
        val decision = decision()
        val stale = validation("old-version", "old-config")
        val store = RecordingStore(SwingLabBatchDataset(
            analyses = listOf(analysis),
            decisions = listOf(decision),
            ballValidations = listOf(stale)
        ))
        var calls = 0
        val validator = object : BallStateValidator {
            override val version = "new-version"
            override suspend fun validate(
                video: LocalVideo,
                candidate: SwingCandidate,
                sourceDurationSeconds: Double,
                configuration: BallValidatorConfiguration
            ): BallStateValidationResult {
                calls++
                return validationResult(BallShotClassification.REAL_SHOT)
            }
        }
        val controller = SwingDetectionLabController(
            importer = SwingLabVideoImporter { error("unused") },
            detectionEngine = unusedEngine(),
            labelStore = SwingLabLabelStore { },
            batchStore = store,
            ballValidator = validator
        )

        controller.startReview(unlabeledOnly = false)
        assertNull(controller.state.value.reviewSession!!.current!!.ballValidation)
        controller.validateCurrentReviewItem()

        assertEquals(1, calls)
        assertEquals(1, store.dataset.decisions.size)
        assertEquals(SwingLabDeveloperLabel.REAL_SWING.name, store.dataset.decisions.single().label)
        assertEquals("new-version", store.dataset.ballValidations.single().ballValidatorVersion)
        assertEquals(BallShotClassification.REAL_SHOT,
            controller.state.value.reviewSession!!.current!!.ballValidation!!.result.classification)
        controller.setBallRoi(
            BallCameraView.FACE_ON,
            NormalizedRoi(0.1, 0.5, 0.7, 0.4)
        )
        controller.validateCurrentReviewItem()
        assertEquals(2, calls)
        assertTrue(store.dataset.ballValidations.single().ballValidatorConfiguration.contains(
            "roi=0.1:0.5:0.7:0.4"
        ))
        assertEquals(SwingLabDeveloperLabel.REAL_SWING.name, store.dataset.decisions.single().label)
        assertTrue(original.contentEquals(source.readBytes()))
        source.delete()
    }

    private fun framesAt(x: Int, y: Int) = List(5) { frameWithBall(x + (it % 2), y, it / 10.0) }

    private fun blankFrames() = List(5) { blankFrame(it / 10.0) }

    private fun blankFrame(time: Double): LumaFrame = LumaFrame(time, 100, 100, ByteArray(10_000) { 40 })

    private fun frameWithBall(x: Int, y: Int, time: Double): LumaFrame {
        val pixels = ByteArray(10_000) { 40 }
        for (dy in -1..1) for (dx in -1..1) pixels[(y + dy) * 100 + x + dx] = 240.toByte()
        return LumaFrame(time, 100, 100, pixels)
    }

    private fun validationResult(classification: BallShotClassification) = BallStateValidationResult(
        classification, 0.9f, BallObservation(true, 0.9f, 40f, 70f, 9f),
        BallObservation(false, 1f), null, 1f, 10, 0.01, "test"
    )

    private fun reviewItem(
        label: SwingLabDeveloperLabel,
        classification: BallShotClassification,
        index: Int
    ) = SwingLabReviewItem(
        "capture", 1L, index, candidate, "identity", "/face.mp4", null, null, null,
        SWING_LAB_DETECTOR_VERSION, SWING_LAB_DETECTOR_CONFIGURATION, 10.0, label,
        dualValidation(classification)
    )

    private fun dualValidation(classification: BallShotClassification): SwingLabBallValidation {
        val result = validationResult(classification)
        return validation(BALL_VALIDATOR_VERSION, BallValidatorConfiguration().serialized()).copy(
            result = result,
            dtlResult = result,
            combinedResult = CombinedBallStateValidationResult(
                classification,
                result.confidence,
                "test",
                false,
                result.processingDurationSeconds * 2
            )
        )
    }

    private fun cachedAnalysis(source: File) = SwingLabCachedAnalysis(
        "capture", 1L, "identity", null, source.absolutePath, null, null, null,
        SWING_LAB_DETECTOR_VERSION, SWING_LAB_DETECTOR_CONFIGURATION, 10.0,
        listOf(candidate), "now", 1.0, "test", 10
    )

    private fun decision() = SwingLabReviewDecision(
        "capture", "identity", 0, candidate.startSeconds, candidate.endSeconds,
        candidate.peakMotionSeconds, candidate.score, SwingLabDeveloperLabel.REAL_SWING.name,
        SWING_LAB_DETECTOR_VERSION, SWING_LAB_DETECTOR_CONFIGURATION, "now"
    )

    private fun validation(version: String, config: String) = SwingLabBallValidation(
        "capture", "identity", 0, candidate.startSeconds, candidate.endSeconds,
        version, config, validationResult(BallShotClassification.PRACTICE_SWING), "now"
    )

    private fun unusedEngine() = object : SwingDetectionEngine {
        override suspend fun analyze(video: LocalVideo): SwingDetectionResult = error("unused")
    }

    private class RecordingStore(initial: SwingLabBatchDataset) : SwingLabBatchStore {
        var dataset = initial
        override suspend fun load() = dataset
        override suspend fun save(dataset: SwingLabBatchDataset) { this.dataset = dataset }
    }
}
