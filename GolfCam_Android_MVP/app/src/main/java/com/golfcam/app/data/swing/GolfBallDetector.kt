package com.golfcam.app.data.swing

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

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
    val totalMilliseconds: Double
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
    val shape: LongArray = longArrayOf(1, 3, GOLF_BALL_MODEL_INPUT_SIZE.toLong(), GOLF_BALL_MODEL_INPUT_SIZE.toLong())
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
    val scaledWidth = cropWidth * scale
    val scaledHeight = cropHeight * scale
    val padX = (inputSize - scaledWidth) / 2f
    val padY = (inputSize - scaledHeight) / 2f
    val plane = inputSize * inputSize
    val tensor = FloatArray(plane * 3) { 114f / 255f }
    for (dy in 0 until inputSize) {
        val sourceY = (dy - padY) / scale
        if (sourceY < 0f || sourceY >= cropHeight) continue
        val sy = (top + sourceY.toInt()).coerceIn(top, bottom - 1)
        for (dx in 0 until inputSize) {
            val sourceX = (dx - padX) / scale
            if (sourceX < 0f || sourceX >= cropWidth) continue
            val sx = (left + sourceX.toInt()).coerceIn(left, right - 1)
            val color = image.pixels[sy * image.width + sx]
            val index = dy * inputSize + dx
            tensor[index] = ((color ushr 16) and 0xff) / 255f
            tensor[plane + index] = ((color ushr 8) and 0xff) / 255f
            tensor[plane * 2 + index] = (color and 0xff) / 255f
        }
    }
    return YoloInput(tensor, YoloLetterboxTransform(
        image.width, image.height, left, top, cropWidth, cropHeight, scale, padX, padY, inputSize
    ), longArrayOf(1, 3, inputSize.toLong(), inputSize.toLong()))
}

fun decodeGolfBallYolo(
    output: FloatArray,
    shape: LongArray,
    transform: YoloLetterboxTransform,
    minimumConfidence: Float,
    nmsIouThreshold: Float
): List<GolfBallDetection> {
    require(shape.contentEquals(longArrayOf(1, 5, GOLF_BALL_MODEL_PREDICTIONS.toLong()))) {
        "Expected ONNX output [1,5,$GOLF_BALL_MODEL_PREDICTIONS], got ${shape.contentToString()}"
    }
    require(output.size == 5 * GOLF_BALL_MODEL_PREDICTIONS)
    require(minimumConfidence in 0f..1f && nmsIouThreshold in 0f..1f)
    val decoded = ArrayList<IndexedValue<GolfBallDetection>>()
    for (index in 0 until GOLF_BALL_MODEL_PREDICTIONS) {
        val confidence = output[4 * GOLF_BALL_MODEL_PREDICTIONS + index]
        if (!confidence.isFinite() || confidence < minimumConfidence) continue
        val box = transform.modelBoxToSource(
            output[index], output[GOLF_BALL_MODEL_PREDICTIONS + index],
            output[2 * GOLF_BALL_MODEL_PREDICTIONS + index],
            output[3 * GOLF_BALL_MODEL_PREDICTIONS + index]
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
    return kept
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
