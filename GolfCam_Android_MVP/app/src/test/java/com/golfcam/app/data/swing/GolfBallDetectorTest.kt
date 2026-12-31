package com.golfcam.app.data.swing

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GolfBallDetectorTest {
    @Test fun modelAssetIsPackagedAndNonEmpty() {
        val model = File("src/main/assets/golfball_v1.onnx")
        org.junit.Assume.assumeTrue("Frozen ball weights withheld", model.exists())
        assertTrue(model.isFile)
        assertTrue(model.length() > 1_000_000)
        val bytes = requireGolfBallModelBytes(model.readBytes())
        assertEquals(model.length().toInt(), bytes.size)
        assertEquals(
            "8807d940012264c301ea07e94398596528cd54b535770b1be50f7d6a2cfcf771",
            sha256Hex(bytes)
        )
    }

    @Test fun preprocessingProducesRgbFloatChwTensor() {
        val image = ArgbImage(1, 1, intArrayOf(0xff804020.toInt()))
        val input = preprocessGolfBallYolo(image, NormalizedRoi(0.0, 0.0, 1.0, 1.0), 2)
        assertEquals(12, input.tensor.size)
        assertTrue(input.shape.contentEquals(longArrayOf(1, 3, 2, 2)))
        assertEquals(128f / 255f, input.tensor[0], 0.0001f)
        assertEquals(64f / 255f, input.tensor[4], 0.0001f)
        assertEquals(32f / 255f, input.tensor[8], 0.0001f)
    }

    @Test fun letterboxPreservesAspectAndMapsBackToSource() {
        val image = ArgbImage(200, 100, IntArray(20_000))
        val input = preprocessGolfBallYolo(image, NormalizedRoi(0.0, 0.0, 1.0, 1.0))
        assertEquals(3.2f, input.transform.scale, 0.0001f)
        assertEquals(0f, input.transform.padX, 0.0001f)
        assertEquals(160f, input.transform.padY, 0.0001f)
        val box = input.transform.modelBoxToSource(320f, 320f, 64f, 64f)!!
        assertEquals(0.45f, box.left, 0.0001f)
        assertEquals(0.40f, box.top, 0.0001f)
        assertEquals(0.55f, box.right, 0.0001f)
        assertEquals(0.60f, box.bottom, 0.0001f)
    }

    @Test fun ultralyticsLetterboxUsesRoundedDimensionsAndSymmetricPadding() {
        val input = preprocessGolfBallYolo(
            ArgbImage(848, 480, IntArray(848 * 480)), null
        )
        assertEquals(640, input.transform.resizedWidth)
        assertEquals(362, input.transform.resizedHeight)
        assertEquals(0, input.transform.paddingLeft)
        assertEquals(139, input.transform.paddingTop)
        assertEquals(0, input.transform.paddingRight)
        assertEquals(139, input.transform.paddingBottom)
    }

    @Test fun nullRoiUsesFullFrameWhileRoiUsesOnlyConfiguredCrop() {
        val image = ArgbImage(200, 100, IntArray(20_000))
        val full = preprocessGolfBallYolo(image, null).transform
        val cropped = preprocessGolfBallYolo(image, NormalizedRoi(0.25, 0.2, 0.5, 0.6)).transform
        assertEquals(0, full.cropLeft)
        assertEquals(200, full.cropWidth)
        assertEquals(50, cropped.cropLeft)
        assertEquals(20, cropped.cropTop)
        assertEquals(100, cropped.cropWidth)
        assertEquals(60, cropped.cropHeight)
    }

    @Test fun roiNeverChangesOnnxInputTensor() {
        val pixels = IntArray(200 * 100) { index -> 0xff000000.toInt() or index }
        val image = ArgbImage(200, 100, pixels)
        val roi = NormalizedRoi(0.25, 0.2, 0.5, 0.6)
        val normal = preprocessGolfBallOnnxFullFrame(image, roi)
        val ignored = preprocessGolfBallOnnxFullFrame(image, null)
        assertTrue(normal.tensor.contentEquals(ignored.tensor))
        assertTrue(normal.letterboxedPixels.contentEquals(ignored.letterboxedPixels))
        assertEquals(0, normal.transform.cropLeft)
        assertEquals(200, normal.transform.cropWidth)
    }

    @Test fun roiCropIsRemappedToWholeSourceCoordinates() {
        val input = preprocessGolfBallYolo(
            ArgbImage(200, 100, IntArray(20_000)), NormalizedRoi(0.25, 0.25, 0.5, 0.5)
        )
        val box = input.transform.modelBoxToSource(320f, 320f, 64f, 64f)!!
        assertEquals(0.475f, box.left, 0.0001f)
        assertEquals(0.45f, box.top, 0.0001f)
        assertEquals(0.525f, box.right, 0.0001f)
        assertEquals(0.55f, box.bottom, 0.0001f)
    }

    @Test(expected = IllegalArgumentException::class)
    fun wrongOutputShapeIsRejected() {
        decodeGolfBallYolo(FloatArray(5 * 8400), longArrayOf(1, 8400, 5), transform(), 0.15f, 0.45f)
    }

    @Test fun decoderFiltersConfidenceAndDecodesChannelFirstOutput() {
        val output = FloatArray(5 * 8400)
        prediction(output, 0, 320f, 320f, 64f, 64f, 0.9f)
        prediction(output, 1, 100f, 100f, 20f, 20f, 0.1f)
        val detections = decodeGolfBallYolo(output, longArrayOf(1, 5, 8400), transform(), 0.15f, 0.45f)
        assertEquals(1, detections.size)
        assertEquals(0.9f, detections.single().confidence, 0f)
        assertEquals(0.5f, detections.single().centerX, 0.0001f)
    }

    @Test fun nmsSuppressesOverlappingLowerConfidenceBox() {
        val output = FloatArray(5 * 8400)
        prediction(output, 0, 320f, 320f, 100f, 100f, 0.8f)
        prediction(output, 1, 322f, 322f, 100f, 100f, 0.9f)
        prediction(output, 2, 100f, 100f, 20f, 20f, 0.7f)
        val detections = decodeGolfBallYolo(output, longArrayOf(1, 5, 8400), transform(), 0.15f, 0.45f)
        assertEquals(2, detections.size)
        assertEquals(0.9f, detections.first().confidence, 0f)
    }

    @Test fun rawDiagnosticsAreCapturedBeforeFilteringAndNms() {
        val output = FloatArray(5 * 8400)
        prediction(output, 7, 320f, 320f, 100f, 100f, 0.2f)
        prediction(output, 8, 322f, 322f, 100f, 100f, 0.3f)
        prediction(output, 9, 100f, 100f, 20f, 20f, 0.1f)
        val debug = inspectGolfBallYoloOutput(
            output, longArrayOf(1, 5, 8400), transform(), 0.15f, 0.45f
        )
        assertEquals(0.3f, debug.maximumRawConfidence, 0f)
        assertEquals(8, debug.topRawPredictions.first().index)
        assertEquals(listOf(8, 7), debug.topThresholdPredictions.map { it.index })
        assertEquals(2, debug.boxesBeforeNms)
        assertEquals(1, debug.detections.size)
    }

    @Test fun roiFilteringOccursAfterSourceCoordinateRemapping() {
        val output = FloatArray(5 * 8400)
        prediction(output, 0, 160f, 320f, 20f, 20f, 0.8f)
        prediction(output, 1, 480f, 320f, 20f, 20f, 0.7f)
        val decoded = decodeGolfBallYolo(
            output, longArrayOf(1, 5, 8400), transform(), 0.15f, 0.45f
        )
        val leftRoi = NormalizedRoi(0.0, 0.0, 0.5, 1.0)
        val filtered = filterGolfBallDetectionsByCenter(decoded, leftRoi)
        assertEquals(2, decoded.size)
        assertEquals(1, filtered.size)
        assertEquals(0.25f, filtered.single().centerX, 0.0001f)
    }

    @Test fun faceOnAndDtlRoisFilterIndependentlyWithoutChangingRawDetections() {
        val detections = listOf(detection(0.2f, 0.7f, 0.6f), detection(0.8f, 0.7f, 0.5f))
        val face = filterGolfBallDetectionsByCenter(
            detections, NormalizedRoi(0.0, 0.5, 0.4, 0.5)
        )
        val dtl = filterGolfBallDetectionsByCenter(
            detections, NormalizedRoi(0.6, 0.5, 0.4, 0.5)
        )
        assertEquals(0.2f, face.single().centerX, 0.0001f)
        assertEquals(0.8f, dtl.single().centerX, 0.0001f)
        assertEquals(2, detections.size)
    }

    @Test fun temporalConsistencyBeatsOneFrameHigherConfidenceFalsePositives() {
        val stable = listOf(0.300f, 0.302f, 0.299f, 0.301f).map { detection(it, 0.7f, 0.55f) }
        val frames = stable.mapIndexed { index, ball ->
            listOf(ball, detection(0.65f + index * 0.08f, 0.3f, 0.98f))
        }
        val selected = selectTemporallyConsistentDetections(frames, 1000, 500, 8.0)
        assertEquals(4, selected.filterNotNull().size)
        selected.filterNotNull().forEach { assertTrue(it.centerX in 0.295f..0.305f) }
    }

    @Test fun normalAndIgnoreRoiShareRawOutputAndDifferOnlyInRetainedBoxes() {
        val output = FloatArray(5 * 8400)
        prediction(output, 0, 160f, 320f, 20f, 20f, 0.8f)
        prediction(output, 1, 480f, 320f, 20f, 20f, 0.7f)
        val rawNormal = inspectGolfBallYoloOutput(
            output, longArrayOf(1, 5, 8400), transform(), 0.15f, 0.45f
        )
        val rawIgnored = inspectGolfBallYoloOutput(
            output, longArrayOf(1, 5, 8400), transform(), 0.15f, 0.45f
        )
        assertEquals(rawNormal.maximumRawConfidence, rawIgnored.maximumRawConfidence, 0f)
        assertEquals(rawNormal.topRawPredictions, rawIgnored.topRawPredictions)
        assertEquals(1, filterGolfBallDetectionsByCenter(
            rawNormal.detections, NormalizedRoi(0.0, 0.0, 0.5, 1.0)
        ).size)
        assertEquals(2, filterGolfBallDetectionsByCenter(rawIgnored.detections, null).size)
    }

    @Test fun defaultConfigurationUsesOnnxAndThresholdsAffectCacheIdentity() {
        val original = BallValidatorConfiguration()
        assertEquals(GolfBallDetectorBackend.ONNX_YOLO, original.backend)
        assertEquals(0.15f, original.minimumDetectionConfidence, 0f)
        assertTrue(original.serialized() != original.copy(nmsIouThreshold = 0.5f).serialized())
        assertTrue(original.serialized() != original.copy(minimumDetectionConfidence = 0.2f).serialized())
    }

    @Test fun missingOrEmptyModelFailsClearly() {
        listOf<ByteArray?>(null, byteArrayOf()).forEach { bytes ->
            val error = runCatching { requireGolfBallModelBytes(bytes) }.exceptionOrNull()
            assertTrue(error is GolfBallModelException)
            assertTrue(error!!.message!!.contains("missing or empty"))
        }
    }

    @Test fun onnxObservationsUseExistingTemporalClassification() {
        val config = BallValidatorConfiguration(
            minimumConsistentFrames = 2, minimumVisibilityFraction = 0.5,
            maximumPositionJitterPixels = 4.0, realShotDisplacementPixels = 10.0
        )
        fun observation(x: Float) = BallObservation(
            true, 0.9f, x, 20f, 4f,
            NormalizedBoundingBox(0.4f, 0.4f, 0.5f, 0.5f), GolfBallDetectorBackend.ONNX_YOLO
        )
        val result = LumaBallStateAnalyzer(config).validateObservations(
            listOf(observation(20f), observation(21f)),
            listOf(observation(40f), observation(41f)),
            backend = GolfBallDetectorBackend.ONNX_YOLO
        )
        assertEquals(BallShotClassification.REAL_SHOT, result.classification)
        assertEquals(GolfBallDetectorBackend.ONNX_YOLO, result.backend)
    }

    private fun transform() = YoloLetterboxTransform(100, 100, 0, 0, 100, 100, 6.4f, 0f, 0f)

    private fun detection(x: Float, y: Float, confidence: Float): GolfBallDetection =
        GolfBallDetection(
            NormalizedBoundingBox(x - 0.01f, y - 0.01f, x + 0.01f, y + 0.01f),
            confidence
        )

    private fun prediction(
        output: FloatArray, index: Int, x: Float, y: Float, width: Float, height: Float, confidence: Float
    ) {
        output[index] = x
        output[8400 + index] = y
        output[16800 + index] = width
        output[25200 + index] = height
        output[33600 + index] = confidence
    }
}
