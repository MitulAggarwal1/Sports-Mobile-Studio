package com.golfcam.app.data.swing

import com.golfcam.app.domain.LocalVideo
import com.golfcam.app.domain.SwingCandidate
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

enum class BallShotClassification {
    REAL_SHOT,
    PRACTICE_SWING,
    UNKNOWN
}

enum class BallCameraView { FACE_ON, DTL }

data class BallObservation(
    val visible: Boolean,
    val confidence: Float,
    val centerX: Float? = null,
    val centerY: Float? = null,
    val radiusOrSize: Float? = null,
    val boundingBox: NormalizedBoundingBox? = null,
    val backend: GolfBallDetectorBackend = GolfBallDetectorBackend.LEGACY_BRIGHT_BLOB
)

data class BallStateValidationResult(
    val classification: BallShotClassification,
    val confidence: Float,
    val ballBefore: BallObservation,
    val ballAfter: BallObservation,
    val displacementPixels: Float? = null,
    val disappearanceEvidence: Float,
    val framesExamined: Int,
    val processingDurationSeconds: Double,
    val reason: String,
    val backend: GolfBallDetectorBackend = GolfBallDetectorBackend.LEGACY_BRIGHT_BLOB,
    val frameTimings: List<GolfBallFrameTiming> = emptyList(),
    val extractionMilliseconds: Double = 0.0,
    val temporalAggregationMilliseconds: Double = 0.0,
    val representativeFullFrameDetections: List<GolfBallDetection> = emptyList(),
    val representativeInsideRoiDetections: List<GolfBallDetection> = emptyList(),
    val representativeSelectedDetection: GolfBallDetection? = null
)

data class CombinedBallStateValidationResult(
    val classification: BallShotClassification,
    val confidence: Float,
    val reason: String,
    val conflict: Boolean,
    val processingDurationSeconds: Double
)

data class DualViewBallStateValidationResult(
    val faceOn: BallStateValidationResult,
    val dtl: BallStateValidationResult,
    val combined: CombinedBallStateValidationResult
)

data class BallValidatorConfiguration(
    val backend: GolfBallDetectorBackend = GolfBallDetectorBackend.ONNX_YOLO,
    val minimumDetectionConfidence: Float = 0.15f,
    val nmsIouThreshold: Float = 0.45f,
    val roi: NormalizedRoi = NormalizedRoi(0.2, 0.55, 0.6, 0.4),
    val analysisWidth: Int = 320,
    val samplesPerWindow: Int = 5,
    val preWindowStartSeconds: Double = 0.8,
    val preWindowEndSeconds: Double = 0.2,
    val postWindowStartSeconds: Double = 0.2,
    val postWindowEndSeconds: Double = 0.8,
    val minimumLuma: Int = 155,
    val minimumLocalContrast: Int = 18,
    val minimumBlobPixels: Int = 2,
    val maximumBlobPixels: Int = 90,
    val minimumConsistentFrames: Int = 3,
    val minimumVisibilityFraction: Double = 0.6,
    val maximumPositionJitterPixels: Double = 7.0,
    val realShotDisplacementPixels: Double = 12.0
) {
    init {
        require(analysisWidth > 0 && samplesPerWindow > 0)
        require(minimumDetectionConfidence in 0f..1f && nmsIouThreshold in 0f..1f)
        require(preWindowStartSeconds >= preWindowEndSeconds && preWindowEndSeconds >= 0.0)
        require(postWindowEndSeconds >= postWindowStartSeconds && postWindowStartSeconds >= 0.0)
        require(minimumLuma in 0..255 && minimumLocalContrast in 0..255)
        require(minimumBlobPixels > 0 && maximumBlobPixels >= minimumBlobPixels)
        require(minimumConsistentFrames > 0)
        require(minimumVisibilityFraction in 0.0..1.0)
        require(maximumPositionJitterPixels >= 0.0 && realShotDisplacementPixels > maximumPositionJitterPixels)
    }

    fun serialized(): String =
        "backend=$backend,confidence=$minimumDetectionConfidence,nms=$nmsIouThreshold," +
            "width=$analysisWidth,samples=$samplesPerWindow,pre=$preWindowStartSeconds-$preWindowEndSeconds," +
            "post=$postWindowStartSeconds-$postWindowEndSeconds,luma=$minimumLuma," +
            "contrast=$minimumLocalContrast,blob=$minimumBlobPixels-$maximumBlobPixels," +
            "consistent=$minimumConsistentFrames,visible=$minimumVisibilityFraction," +
            "jitter=$maximumPositionJitterPixels,displacement=$realShotDisplacementPixels," +
            "roi=${roi.x}:${roi.y}:${roi.width}:${roi.height}"
}

data class BallEvaluationWindows(
    val preSampleSeconds: List<Double>,
    val postSampleSeconds: List<Double>
)

fun ballEvaluationWindows(
    candidate: SwingCandidate,
    videoDurationSeconds: Double,
    configuration: BallValidatorConfiguration = BallValidatorConfiguration()
): BallEvaluationWindows {
    require(videoDurationSeconds >= 0.0)
    fun samples(start: Double, end: Double): List<Double> {
        val low = start.coerceIn(0.0, videoDurationSeconds)
        val high = end.coerceIn(0.0, videoDurationSeconds)
        if (configuration.samplesPerWindow == 1 || high <= low) return listOf(low.coerceAtMost(high))
        return List(configuration.samplesPerWindow) { index ->
            low + (high - low) * index / (configuration.samplesPerWindow - 1)
        }.distinct()
    }
    return BallEvaluationWindows(
        preSampleSeconds = samples(
            candidate.startSeconds - configuration.preWindowStartSeconds,
            candidate.startSeconds - configuration.preWindowEndSeconds
        ),
        postSampleSeconds = samples(
            candidate.endSeconds + configuration.postWindowStartSeconds,
            candidate.endSeconds + configuration.postWindowEndSeconds
        )
    )
}

fun synchronizedCandidateForDtl(
    faceCandidate: SwingCandidate,
    faceRecordingStartedAtSeconds: Double?,
    dtlRecordingStartedAtSeconds: Double?
): SwingCandidate? {
    if (faceRecordingStartedAtSeconds == null || dtlRecordingStartedAtSeconds == null) return null
    val offset = faceRecordingStartedAtSeconds - dtlRecordingStartedAtSeconds
    return faceCandidate.copy(
        startSeconds = faceCandidate.startSeconds + offset,
        endSeconds = faceCandidate.endSeconds + offset,
        peakMotionSeconds = faceCandidate.peakMotionSeconds + offset
    )
}

fun unavailableBallValidation(reason: String) = BallStateValidationResult(
    classification = BallShotClassification.UNKNOWN,
    confidence = 0f,
    ballBefore = BallObservation(false, 0f),
    ballAfter = BallObservation(false, 0f),
    displacementPixels = null,
    disappearanceEvidence = 0f,
    framesExamined = 0,
    processingDurationSeconds = 0.0,
    reason = reason
)

fun fuseBallStateResults(
    faceOn: BallStateValidationResult,
    dtl: BallStateValidationResult
): CombinedBallStateValidationResult {
    val faceKnown = faceOn.classification != BallShotClassification.UNKNOWN
    val dtlKnown = dtl.classification != BallShotClassification.UNKNOWN
    val classification: BallShotClassification
    val confidence: Float
    val reason: String
    val conflict: Boolean
    when {
        !faceKnown && !dtlKnown -> {
            classification = BallShotClassification.UNKNOWN
            confidence = 0f
            reason = "Neither camera view could be evaluated"
            conflict = false
        }
        faceKnown && !dtlKnown -> {
            classification = faceOn.classification
            confidence = faceOn.confidence
            reason = "Face-On evidence; DTL unavailable"
            conflict = false
        }
        !faceKnown && dtlKnown -> {
            classification = dtl.classification
            confidence = dtl.confidence
            reason = "DTL evidence; Face-On unavailable"
            conflict = false
        }
        faceKnown && dtlKnown && faceOn.classification == dtl.classification -> {
            classification = faceOn.classification
            val strongest = maxOf(faceOn.confidence, dtl.confidence)
            confidence = (strongest + (1f - strongest) * 0.2f).coerceAtMost(1f)
            reason = "Face-On and DTL evidence agree"
            conflict = false
        }
        faceKnown && dtlKnown -> {
            val realEvidence = if (faceOn.classification == BallShotClassification.REAL_SHOT) {
                faceOn
            } else dtl
            classification = BallShotClassification.REAL_SHOT
            confidence = realEvidence.confidence
            reason = if (faceOn.classification == BallShotClassification.REAL_SHOT) {
                "Face-On indicates a real shot; DTL did not confirm displacement"
            } else {
                "DTL indicates a real shot despite Face-On practice-swing evidence"
            }
            conflict = true
        }
        else -> {
            classification = BallShotClassification.UNKNOWN
            confidence = 0f
            reason = "Neither camera view could be evaluated"
            conflict = false
        }
    }
    return CombinedBallStateValidationResult(
        classification,
        confidence,
        reason,
        conflict,
        faceOn.processingDurationSeconds + dtl.processingDurationSeconds
    )
}

data class RoiOverlayRect(val left: Float, val top: Float, val width: Float, val height: Float)

fun mapNormalizedRoiToFittedContent(
    roi: NormalizedRoi,
    sourceWidth: Int,
    sourceHeight: Int,
    containerWidth: Float,
    containerHeight: Float
): RoiOverlayRect {
    require(sourceWidth > 0 && sourceHeight > 0 && containerWidth >= 0f && containerHeight >= 0f)
    val scale = minOf(containerWidth / sourceWidth, containerHeight / sourceHeight)
    val displayedWidth = sourceWidth * scale
    val displayedHeight = sourceHeight * scale
    val offsetX = (containerWidth - displayedWidth) / 2f
    val offsetY = (containerHeight - displayedHeight) / 2f
    return RoiOverlayRect(
        left = offsetX + roi.x.toFloat() * displayedWidth,
        top = offsetY + roi.y.toFloat() * displayedHeight,
        width = roi.width.toFloat() * displayedWidth,
        height = roi.height.toFloat() * displayedHeight
    )
}

interface BallStateValidator {
    val version: String

    suspend fun validate(
        video: LocalVideo,
        candidate: SwingCandidate,
        sourceDurationSeconds: Double,
        configuration: BallValidatorConfiguration
    ): BallStateValidationResult
}

class LumaBallStateAnalyzer(
    private val configuration: BallValidatorConfiguration = BallValidatorConfiguration()
) {
    fun validate(
        preFrames: List<LumaFrame>,
        postFrames: List<LumaFrame>,
        processingDurationSeconds: Double = 0.0
    ): BallStateValidationResult {
        return validateObservations(
            preFrames.map(::detect), postFrames.map(::detect), processingDurationSeconds,
            GolfBallDetectorBackend.LEGACY_BRIGHT_BLOB
        )
    }

    fun validateObservations(
        preDetections: List<BallObservation>,
        postDetections: List<BallObservation>,
        processingDurationSeconds: Double = 0.0,
        backend: GolfBallDetectorBackend = configuration.backend,
        frameTimings: List<GolfBallFrameTiming> = emptyList()
    ): BallStateValidationResult {
        val pre = aggregate(preDetections)
        val post = aggregate(postDetections)
        if (!pre.visible) return result(
            BallShotClassification.PRACTICE_SWING,
            (1f - pre.confidence).coerceIn(0f, 1f),
            pre,
            post,
            null,
            0f,
            preDetections.size + postDetections.size,
            processingDurationSeconds,
            "No pre-swing ball detected", backend, frameTimings
        )

        val originalX = requireNotNull(pre.centerX)
        val originalY = requireNotNull(pre.centerY)
        val nearOriginal = postDetections.count { observation ->
            observation.visible && observation.centerX != null && observation.centerY != null &&
                distance(originalX, originalY, observation.centerX, observation.centerY) <=
                configuration.maximumPositionJitterPixels
        }
        val required = requiredConsistent(postDetections.size)
        if (nearOriginal >= required) return result(
            BallShotClassification.PRACTICE_SWING,
            minOf(pre.confidence, nearOriginal.toFloat() / postDetections.size.coerceAtLeast(1)),
            pre,
            aggregate(postDetections.filter { observation ->
                observation.visible && observation.centerX != null && observation.centerY != null &&
                    distance(originalX, originalY, observation.centerX, observation.centerY) <=
                    configuration.maximumPositionJitterPixels
            }),
            post.centerX?.let { distance(originalX, originalY, it, requireNotNull(post.centerY)) },
            0f,
            preDetections.size + postDetections.size,
            processingDurationSeconds,
            "Ball remained at original position", backend, frameTimings
        )

        if (post.visible && post.centerX != null && post.centerY != null) {
            val displacement = distance(originalX, originalY, post.centerX, post.centerY)
            if (displacement >= configuration.realShotDisplacementPixels) return result(
                BallShotClassification.REAL_SHOT,
                minOf(pre.confidence, post.confidence),
                pre,
                post,
                displacement,
                0f,
                preDetections.size + postDetections.size,
                processingDurationSeconds,
                "Pre-swing ball detected; displaced after swing", backend, frameTimings
            )
        }

        val absenceFraction = postDetections.count { !it.visible }.toFloat() /
            postDetections.size.coerceAtLeast(1)
        if (postDetections.size >= configuration.minimumConsistentFrames &&
            absenceFraction >= configuration.minimumVisibilityFraction
        ) return result(
            BallShotClassification.REAL_SHOT,
            minOf(pre.confidence, absenceFraction),
            pre,
            invisibleObservation(absenceFraction, backend),
            null,
            absenceFraction,
            preDetections.size + postDetections.size,
            processingDurationSeconds,
            "Pre-swing ball detected; absent after swing", backend, frameTimings
        )

        return result(
            BallShotClassification.PRACTICE_SWING,
            minOf(pre.confidence, 0.5f),
            pre,
            post,
            post.centerX?.let { distance(originalX, originalY, it, requireNotNull(post.centerY)) },
            absenceFraction,
            preDetections.size + postDetections.size,
            processingDurationSeconds,
            "No convincing ball displacement", backend, frameTimings
        )
    }

    fun detect(frame: LumaFrame): BallObservation {
        val bounds = roiBounds(configuration.roi, frame.width, frame.height)
        val candidates = ArrayList<PixelCandidate>()
        for (y in bounds.top until bounds.bottom) {
            for (x in bounds.left until bounds.right) {
                val value = frame.luma(x, y)
                if (value < configuration.minimumLuma) continue
                val background = localBackground(frame, x, y)
                if (value - background >= configuration.minimumLocalContrast) {
                    candidates += PixelCandidate(x, y)
                }
            }
        }
        if (candidates.isEmpty()) return invisibleObservation()
        val candidateSet = candidates.mapTo(HashSet()) { it.y * frame.width + it.x }
        val visited = HashSet<Int>()
        var best: List<PixelCandidate>? = null
        candidates.forEach { seed ->
            val seedKey = seed.y * frame.width + seed.x
            if (!visited.add(seedKey)) return@forEach
            val component = mutableListOf<PixelCandidate>()
            val queue = ArrayDeque<PixelCandidate>().apply { add(seed) }
            while (queue.isNotEmpty()) {
                val pixel = queue.removeFirst()
                component += pixel
                for (dy in -1..1) for (dx in -1..1) {
                    if (dx == 0 && dy == 0) continue
                    val nx = pixel.x + dx
                    val ny = pixel.y + dy
                    val key = ny * frame.width + nx
                    if (key in candidateSet && visited.add(key)) queue.add(PixelCandidate(nx, ny))
                }
            }
            val xs = component.map(PixelCandidate::x)
            val ys = component.map(PixelCandidate::y)
            val blobWidth = xs.max() - xs.min() + 1
            val blobHeight = ys.max() - ys.min() + 1
            val aspect = minOf(blobWidth, blobHeight).toDouble() / maxOf(blobWidth, blobHeight)
            if (component.size in configuration.minimumBlobPixels..configuration.maximumBlobPixels &&
                aspect >= 0.45 && (best == null || component.size > best!!.size)
            ) best = component
        }
        val blob = best ?: return invisibleObservation()
        val centerX = blob.map { it.x }.average().toFloat()
        val centerY = blob.map { it.y }.average().toFloat()
        val confidence = (0.55 + 0.45 *
            (blob.size.toDouble() / configuration.maximumBlobPixels).coerceAtMost(1.0)).toFloat()
        return BallObservation(true, confidence, centerX, centerY, blob.size.toFloat())
    }

    private fun aggregate(observations: List<BallObservation>): BallObservation {
        val backend = observations.firstOrNull()?.backend ?: configuration.backend
        val visible = observations.filter { it.visible && it.centerX != null && it.centerY != null }
        val required = requiredConsistent(observations.size)
        if (visible.size < required) return invisibleObservation(
            visible.size.toFloat() / observations.size.coerceAtLeast(1), backend
        )
        val medianX = requireNotNull(visible.map { requireNotNull(it.centerX) }.sorted().median())
        val medianY = requireNotNull(visible.map { requireNotNull(it.centerY) }.sorted().median())
        val consistent = visible.filter {
            distance(medianX, medianY, requireNotNull(it.centerX), requireNotNull(it.centerY)) <=
                configuration.maximumPositionJitterPixels
        }
        if (consistent.size < required) return invisibleObservation(
            consistent.size.toFloat() / observations.size.coerceAtLeast(1), backend
        )
        val x = requireNotNull(consistent.map { requireNotNull(it.centerX) }.sorted().median())
        val y = requireNotNull(consistent.map { requireNotNull(it.centerY) }.sorted().median())
        val visibility = consistent.size.toFloat() / observations.size.coerceAtLeast(1)
        val detectorConfidence = consistent.map(BallObservation::confidence).average().toFloat()
        val representative = consistent.maxByOrNull(BallObservation::confidence)
        return BallObservation(
            true,
            minOf(visibility, detectorConfidence),
            x,
            y,
            consistent.mapNotNull(BallObservation::radiusOrSize).sorted().median(),
            representative?.boundingBox,
            backend
        )
    }

    private fun requiredConsistent(frameCount: Int): Int = maxOf(
        configuration.minimumConsistentFrames,
        (frameCount * configuration.minimumVisibilityFraction).roundToInt()
    )

    private fun localBackground(frame: LumaFrame, x: Int, y: Int): Int {
        var total = 0
        var count = 0
        for (dy in -4..4) for (dx in -4..4) {
            if (abs(dx) <= 1 && abs(dy) <= 1) continue
            val nx = x + dx
            val ny = y + dy
            if (nx in 0 until frame.width && ny in 0 until frame.height) {
                total += frame.luma(nx, ny)
                count++
            }
        }
        return if (count == 0) frame.luma(x, y) else total / count
    }

    private fun LumaFrame.luma(x: Int, y: Int) = pixels[y * width + x].toInt() and 0xff

    private fun result(
        classification: BallShotClassification,
        confidence: Float,
        before: BallObservation,
        after: BallObservation,
        displacement: Float?,
        disappearance: Float,
        frames: Int,
        duration: Double,
        reason: String,
        backend: GolfBallDetectorBackend = GolfBallDetectorBackend.LEGACY_BRIGHT_BLOB,
        frameTimings: List<GolfBallFrameTiming> = emptyList()
    ) = BallStateValidationResult(
        classification, confidence.coerceIn(0f, 1f), before, after, displacement,
        disappearance.coerceIn(0f, 1f), frames, duration, reason, backend, frameTimings
    )

    private fun invisibleObservation(
        confidence: Float = 0f,
        backend: GolfBallDetectorBackend = GolfBallDetectorBackend.LEGACY_BRIGHT_BLOB
    ) = BallObservation(false, confidence.coerceIn(0f, 1f), backend = backend)

    private fun distance(x1: Float, y1: Float, x2: Float, y2: Float) =
        hypot((x2 - x1).toDouble(), (y2 - y1).toDouble()).toFloat()

    private fun List<Float>.median(): Float? = if (isEmpty()) null else if (size % 2 == 1) this[size / 2]
        else (this[size / 2 - 1] + this[size / 2]) / 2f

    private data class PixelCandidate(val x: Int, val y: Int)
}

data class PixelRoi(val left: Int, val top: Int, val right: Int, val bottom: Int)

fun roiBounds(roi: NormalizedRoi, width: Int, height: Int): PixelRoi {
    require(width > 0 && height > 0)
    val left = (roi.x * width).roundToInt().coerceIn(0, width - 1)
    val top = (roi.y * height).roundToInt().coerceIn(0, height - 1)
    val right = ((roi.x + roi.width) * width).roundToInt().coerceIn(left + 1, width)
    val bottom = ((roi.y + roi.height) * height).roundToInt().coerceIn(top + 1, height)
    return PixelRoi(left, top, right, bottom)
}

const val BALL_VALIDATOR_VERSION = "android-ball-state-onnx-v1.3-binary-classification"
