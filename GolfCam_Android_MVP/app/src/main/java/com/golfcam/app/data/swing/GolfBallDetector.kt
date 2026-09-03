package com.golfcam.app.data.swing

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

const val GOLF_BALL_MODEL_INPUT_SIZE = 640
const val GOLF_BALL_MODEL_PREDICTIONS = 8400

enum class GolfBallDetectorBackend { ONNX_YOLO, LEGACY_BRIGHT_BLOB }

data class NormalizedBoundingBox(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float
) {
    init {
        require(left in 0f..1f && top in 0f..1f && right in 0f..1f && bottom in 0f..1f)
        require(right >= left && bottom >= top)
    }
    val centerX: Float get() = (left + right) / 2f
    val centerY: Float get() = (top + bottom) / 2f
}

data class GolfBallDetection(
    val boundingBox: NormalizedBoundingBox,
    val confidence: Float,
    val classId: Int = 0,
    val className: String = "Golfball",
    val preprocessMilliseconds: Double = 0.0,
    val inferenceMilliseconds: Double = 0.0,
    val postprocessMilliseconds: Double = 0.0,
    val totalMilliseconds: Double = 0.0,
    val backend: GolfBallDetectorBackend = GolfBallDetectorBackend.ONNX_YOLO
) {
    val centerX: Float get() = boundingBox.centerX
    val centerY: Float get() = boundingBox.centerY
}

data class GolfBallFrameTiming(
    val preprocessMilliseconds: Double,
    val inferenceMilliseconds: Double,
    val postprocessMilliseconds: Double,
    val totalMilliseconds: Double,
    val roiFilteringMilliseconds: Double = 0.0
)

data class ArgbImage(val width: Int, val height: Int, val pixels: IntArray) {
    init { require(width > 0 && height > 0 && pixels.size == width * height) }
}

data class YoloLetterboxTransform(
    val sourceWidth: Int,
    val sourceHeight: Int,
    val cropLeft: Int,
    val cropTop: Int,
    val cropWidth: Int,
    val cropHeight: Int,
    val scale: Float,
    val padX: Float,
    val padY: Float,
    val inputSize: Int = GOLF_BALL_MODEL_INPUT_SIZE
) {
    val resizedWidth: Int get() = (cropWidth * scale).roundToInt()
    val resizedHeight: Int get() = (cropHeight * scale).roundToInt()
    val paddingLeft: Int get() = (padX - 0.1f).roundToInt()
    val paddingTop: Int get() = (padY - 0.1f).roundToInt()
    val paddingRight: Int get() = inputSize - resizedWidth - paddingLeft
    val paddingBottom: Int get() = inputSize - resizedHeight - paddingTop

    fun modelBoxToSource(x: Float, y: Float, width: Float, height: Float): NormalizedBoundingBox? {
        val cropRight = cropLeft + cropWidth
        val cropBottom = cropTop + cropHeight
        val clippedLeft = ((x - width / 2f - padX) / scale + cropLeft)
            .coerceIn(cropLeft.toFloat(), cropRight.toFloat()) / sourceWidth
        val clippedTop = ((y - height / 2f - padY) / scale + cropTop)
            .coerceIn(cropTop.toFloat(), cropBottom.toFloat()) / sourceHeight
        val clippedRight = ((x + width / 2f - padX) / scale + cropLeft)
            .coerceIn(cropLeft.toFloat(), cropRight.toFloat()) / sourceWidth
        val clippedBottom = ((y + height / 2f - padY) / scale + cropTop)
            .coerceIn(cropTop.toFloat(), cropBottom.toFloat()) / sourceHeight
        if (clippedRight <= clippedLeft || clippedBottom <= clippedTop) return null
        return NormalizedBoundingBox(clippedLeft, clippedTop, clippedRight, clippedBottom)
    }
}

data class YoloInput(
    val tensor: FloatArray,
    val transform: YoloLetterboxTransform,
    val shape: LongArray = longArrayOf(1, 3, GOLF_BALL_MODEL_INPUT_SIZE.toLong(), GOLF_BALL_MODEL_INPUT_SIZE.toLong()),
    val letterboxedPixels: IntArray = IntArray(0)
) {
    val minimum: Float get() = tensor.minOrNull() ?: 0f
    val maximum: Float get() = tensor.maxOrNull() ?: 0f
    val mean: Double get() = if (tensor.isEmpty()) 0.0 else tensor.sumOf { it.toDouble() } / tensor.size
}

data class YoloRawPrediction(
    val index: Int,
    val centerX: Float,
    val centerY: Float,
    val width: Float,
    val height: Float,
    val confidence: Float
)

data class YoloDecodeDiagnostics(
    val maximumRawConfidence: Float,
    val topRawPredictions: List<YoloRawPrediction>,
    val topThresholdPredictions: List<YoloRawPrediction>,
    val boxesBeforeNms: Int,
    val detections: List<GolfBallDetection>
)

fun preprocessGolfBallYolo(
    image: ArgbImage,
    roi: NormalizedRoi? = null,
    inputSize: Int = GOLF_BALL_MODEL_INPUT_SIZE
): YoloInput {
    require(inputSize > 0)
    val searchRoi = roi ?: NormalizedRoi(0.0, 0.0, 1.0, 1.0)
    val left = floor(searchRoi.x * image.width).toInt().coerceIn(0, image.width - 1)
    val top = floor(searchRoi.y * image.height).toInt().coerceIn(0, image.height - 1)
    val right = ceil((searchRoi.x + searchRoi.width) * image.width).toInt().coerceIn(left + 1, image.width)
    val bottom = ceil((searchRoi.y + searchRoi.height) * image.height).toInt().coerceIn(top + 1, image.height)
    val cropWidth = right - left
    val cropHeight = bottom - top
    val scale = min(inputSize.toFloat() / cropWidth, inputSize.toFloat() / cropHeight)
    val resizedWidth = (cropWidth * scale).roundToInt()
    val resizedHeight = (cropHeight * scale).roundToInt()
    val padX = (inputSize - resizedWidth) / 2f
    val padY = (inputSize - resizedHeight) / 2f
    val paddingLeft = (padX - 0.1f).roundToInt()
    val paddingTop = (padY - 0.1f).roundToInt()
    val plane = inputSize * inputSize
    val tensor = FloatArray(plane * 3) { 114f / 255f }
    val letterboxed = IntArray(plane) { 0xff727272.toInt() }
    for (resizedY in 0 until resizedHeight) {
        val sourceY = (resizedY + 0.5f) * cropHeight / resizedHeight - 0.5f
        val y0 = floor(sourceY).toInt().coerceIn(0, cropHeight - 1)
        val y1 = (y0 + 1).coerceAtMost(cropHeight - 1)
        val weightY = (sourceY - floor(sourceY)).coerceIn(0f, 1f)
        val dy = paddingTop + resizedY
        for (resizedX in 0 until resizedWidth) {
            val sourceX = (resizedX + 0.5f) * cropWidth / resizedWidth - 0.5f
            val x0 = floor(sourceX).toInt().coerceIn(0, cropWidth - 1)
            val x1 = (x0 + 1).coerceAtMost(cropWidth - 1)
            val weightX = (sourceX - floor(sourceX)).coerceIn(0f, 1f)
            val dx = paddingLeft + resizedX
            val color = bilinearArgb(
                image.pixels[(top + y0) * image.width + left + x0],
                image.pixels[(top + y0) * image.width + left + x1],
                image.pixels[(top + y1) * image.width + left + x0],
                image.pixels[(top + y1) * image.width + left + x1],
                weightX, weightY
            )
            val index = dy * inputSize + dx
            letterboxed[index] = color
            tensor[index] = ((color ushr 16) and 0xff) / 255f
            tensor[plane + index] = ((color ushr 8) and 0xff) / 255f
            tensor[plane * 2 + index] = (color and 0xff) / 255f
        }
    }
    return YoloInput(tensor, YoloLetterboxTransform(
        image.width, image.height, left, top, cropWidth, cropHeight, scale, padX, padY, inputSize
    ), longArrayOf(1, 3, inputSize.toLong(), inputSize.toLong()), letterboxed)
}

/** ONNX always receives the complete oriented frame; ROI is deliberately ignored here. */
fun preprocessGolfBallOnnxFullFrame(image: ArgbImage, @Suppress("UNUSED_PARAMETER") roi: NormalizedRoi?): YoloInput =
    preprocessGolfBallYolo(image, null)

fun filterGolfBallDetectionsByCenter(
    detections: List<GolfBallDetection>,
    roi: NormalizedRoi?
): List<GolfBallDetection> {
    if (roi == null) return detections
    val right = roi.x + roi.width
    val bottom = roi.y + roi.height
    return detections.filter {
        it.centerX.toDouble() in roi.x..right && it.centerY.toDouble() in roi.y..bottom
    }
}

fun selectTemporallyConsistentDetections(
    frames: List<List<GolfBallDetection>>,
    sourceWidth: Int,
    sourceHeight: Int,
    maximumJitterPixels: Double
): List<GolfBallDetection?> {
    require(sourceWidth > 0 && sourceHeight > 0 && maximumJitterPixels >= 0.0)
    if (frames.isEmpty() || frames.all { it.isEmpty() }) return List(frames.size) { null }
    data class Track(
        val matches: List<GolfBallDetection?>,
        val count: Int,
        val jitter: Double,
        val sizeVariation: Double,
        val meanConfidence: Double
    )
    fun distance(a: GolfBallDetection, b: GolfBallDetection): Double {
        val dx = (a.centerX - b.centerX) * sourceWidth
        val dy = (a.centerY - b.centerY) * sourceHeight
        return sqrt((dx * dx + dy * dy).toDouble())
    }
    val tracks = frames.flatten().map { anchor ->
        val matches = frames.map { detections ->
            detections.minByOrNull { distance(anchor, it) }
                ?.takeIf { distance(anchor, it) <= maximumJitterPixels }
        }
        val present = matches.filterNotNull()
        val meanX = present.map { it.centerX }.average()
        val meanY = present.map { it.centerY }.average()
        val jitter = present.map {
            val dx = (it.centerX - meanX) * sourceWidth
            val dy = (it.centerY - meanY) * sourceHeight
            sqrt(dx * dx + dy * dy)
        }.average()
        val sizes = present.map {
            (it.boundingBox.right - it.boundingBox.left) * sourceWidth *
                (it.boundingBox.bottom - it.boundingBox.top) * sourceHeight
        }
        val meanSize = sizes.average()
        val sizeVariation = if (meanSize <= 0.0) Double.POSITIVE_INFINITY
            else sizes.map { kotlin.math.abs(it - meanSize) / meanSize }.average()
        Track(matches, present.size, jitter, sizeVariation, present.map { it.confidence }.average())
    }
    return tracks.sortedWith(
        compareByDescending<Track> { it.count }
            .thenBy { it.jitter }
            .thenBy { it.sizeVariation }
            .thenByDescending { it.meanConfidence }
    ).first().matches
}

private fun bilinearArgb(c00: Int, c10: Int, c01: Int, c11: Int, wx: Float, wy: Float): Int {
    fun channel(shift: Int): Int {
        val top = ((c00 ushr shift) and 0xff) * (1f - wx) + ((c10 ushr shift) and 0xff) * wx
        val bottom = ((c01 ushr shift) and 0xff) * (1f - wx) + ((c11 ushr shift) and 0xff) * wx
        return (top * (1f - wy) + bottom * wy).roundToInt().coerceIn(0, 255)
    }
    return (0xff shl 24) or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
}

fun decodeGolfBallYolo(
    output: FloatArray,
    shape: LongArray,
    transform: YoloLetterboxTransform,
    minimumConfidence: Float,
    nmsIouThreshold: Float
): List<GolfBallDetection> {
    return inspectGolfBallYoloOutput(
        output, shape, transform, minimumConfidence, nmsIouThreshold
    ).detections
}

fun inspectGolfBallYoloOutput(
    output: FloatArray,
    shape: LongArray,
    transform: YoloLetterboxTransform,
    minimumConfidence: Float,
    nmsIouThreshold: Float
): YoloDecodeDiagnostics {
    require(shape.contentEquals(longArrayOf(1, 5, GOLF_BALL_MODEL_PREDICTIONS.toLong()))) {
        "Expected ONNX output [1,5,$GOLF_BALL_MODEL_PREDICTIONS], got ${shape.contentToString()}"
    }
    require(output.size == 5 * GOLF_BALL_MODEL_PREDICTIONS)
    require(minimumConfidence in 0f..1f && nmsIouThreshold in 0f..1f)
    val raw = ArrayList<YoloRawPrediction>(GOLF_BALL_MODEL_PREDICTIONS)
    val decoded = ArrayList<IndexedValue<GolfBallDetection>>()
    for (index in 0 until GOLF_BALL_MODEL_PREDICTIONS) {
        // Ultralytics single-class detection export: channel-first cx, cy, w, h, class score.
        val confidence = output[4 * GOLF_BALL_MODEL_PREDICTIONS + index]
        val prediction = YoloRawPrediction(
            index, output[index], output[GOLF_BALL_MODEL_PREDICTIONS + index],
            output[2 * GOLF_BALL_MODEL_PREDICTIONS + index],
            output[3 * GOLF_BALL_MODEL_PREDICTIONS + index], confidence
        )
        raw += prediction
        if (!confidence.isFinite() || confidence < minimumConfidence) continue
        val box = transform.modelBoxToSource(
            prediction.centerX, prediction.centerY, prediction.width, prediction.height
        ) ?: continue
        decoded += IndexedValue(index, GolfBallDetection(box, confidence.coerceIn(0f, 1f)))
    }
    val sorted = decoded.sortedWith(compareByDescending<IndexedValue<GolfBallDetection>> { it.value.confidence }
        .thenBy { it.index })
    val kept = ArrayList<GolfBallDetection>()
    for (candidate in sorted) {
        if (kept.none { intersectionOverUnion(it.boundingBox, candidate.value.boundingBox) > nmsIouThreshold }) {
            kept += candidate.value
        }
    }
    val ranked = raw.filter { it.confidence.isFinite() }
        .sortedWith(compareByDescending<YoloRawPrediction> { it.confidence }.thenBy { it.index })
    return YoloDecodeDiagnostics(
        maximumRawConfidence = ranked.firstOrNull()?.confidence ?: Float.NaN,
        topRawPredictions = ranked.take(10),
        topThresholdPredictions = ranked.filter { it.confidence >= minimumConfidence }.take(10),
        boxesBeforeNms = decoded.size,
        detections = kept
    )
}

fun intersectionOverUnion(a: NormalizedBoundingBox, b: NormalizedBoundingBox): Float {
    val intersectionWidth = max(0f, min(a.right, b.right) - max(a.left, b.left))
    val intersectionHeight = max(0f, min(a.bottom, b.bottom) - max(a.top, b.top))
    val intersection = intersectionWidth * intersectionHeight
    val areaA = (a.right - a.left) * (a.bottom - a.top)
    val areaB = (b.right - b.left) * (b.bottom - b.top)
    val union = areaA + areaB - intersection
    return if (union <= 0f) 0f else intersection / union
}
