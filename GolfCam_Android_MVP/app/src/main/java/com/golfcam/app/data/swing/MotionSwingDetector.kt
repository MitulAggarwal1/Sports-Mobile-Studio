package com.golfcam.app.data.swing

import com.golfcam.app.domain.SwingCandidate
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round

data class NormalizedRoi(
    val x: Double = 0.0,
    val y: Double = 0.0,
    val width: Double = 1.0,
    val height: Double = 1.0
) {
    init {
        require(x >= 0.0 && y >= 0.0 && width > 0.0 && height > 0.0)
        require(x + width <= 1.0 && y + height <= 1.0)
    }
}

data class SwingDetectorParameters(
    val analysisWidth: Int = 320,
    val analysisFps: Double = 10.0,
    val blurRadius: Int = 2,
    val pixelDifferenceThreshold: Int = 20,
    val smoothingSeconds: Double = 0.3,
    val motionThreshold: Double = 0.015,
    val minimumRegionSeconds: Double = 0.5,
    val maximumRegionSeconds: Double = 5.0,
    val mergeGapSeconds: Double = 0.5,
    val scoreSaturation: Double = 0.12,
    val roi: NormalizedRoi = NormalizedRoi()
) {
    init {
        require(analysisWidth > 0 && analysisFps > 0.0)
        require(blurRadius >= 0)
        require(pixelDifferenceThreshold in 0..255)
        require(smoothingSeconds >= 0.0 && motionThreshold >= 0.0)
        require(minimumRegionSeconds >= 0.0)
        require(maximumRegionSeconds >= minimumRegionSeconds)
        require(mergeGapSeconds >= 0.0 && scoreSaturation > 0.0)
    }
}

data class LumaFrame(
    val mediaTimeSeconds: Double,
    val width: Int,
    val height: Int,
    val pixels: ByteArray
) {
    init {
        require(width > 0 && height > 0)
        require(pixels.size == width * height)
    }
}

data class TimedMotionScore(
    val mediaTimeSeconds: Double,
    val rawScore: Double,
    val smoothedScore: Double
)

class MotionSwingDetector(private val parameters: SwingDetectorParameters = SwingDetectorParameters()) {
    fun detect(frames: List<LumaFrame>): List<SwingCandidate> {
        if (frames.size < 2) return emptyList()
        require(frames.zipWithNext().all { (left, right) ->
            right.mediaTimeSeconds >= left.mediaTimeSeconds
        })
        val prepared = frames.map(::prepareFrame)
        val raw = prepared.zipWithNext().map { (previous, current) ->
            current.mediaTimeSeconds to changedPixelRatio(previous, current)
        }
        return extractCandidates(smooth(raw))
    }

    fun extractCandidates(samples: List<TimedMotionScore>): List<SwingCandidate> {
        require(samples.zipWithNext().all { (left, right) ->
            right.mediaTimeSeconds >= left.mediaTimeSeconds
        })
        val regions = mutableListOf<MutableList<TimedMotionScore>>()
        var current = mutableListOf<TimedMotionScore>()
        samples.forEach { sample ->
            if (sample.smoothedScore >= parameters.motionThreshold) {
                current += sample
            } else if (current.isNotEmpty()) {
                regions += current
                current = mutableListOf()
            }
        }
        if (current.isNotEmpty()) regions += current

        val merged = mutableListOf<MutableList<TimedMotionScore>>()
        regions.forEach { region ->
            val previous = merged.lastOrNull()
            if (previous != null &&
                region.first().mediaTimeSeconds - previous.last().mediaTimeSeconds <=
                parameters.mergeGapSeconds
            ) {
                previous += region
            } else {
                merged += region.toMutableList()
            }
        }

        val samplePeriod = 1.0 / parameters.analysisFps
        return merged.mapNotNull { region ->
            val duration = region.last().mediaTimeSeconds -
                region.first().mediaTimeSeconds + samplePeriod
            if (duration !in parameters.minimumRegionSeconds..parameters.maximumRegionSeconds) {
                return@mapNotNull null
            }
            val peak = region.maxWithOrNull(
                compareBy<TimedMotionScore> { it.smoothedScore }
                    .thenBy { -it.mediaTimeSeconds }
            ) ?: return@mapNotNull null
            SwingCandidate(
                startSeconds = rounded(region.first().mediaTimeSeconds, 3),
                endSeconds = rounded(region.last().mediaTimeSeconds, 3),
                peakMotionSeconds = rounded(peak.mediaTimeSeconds, 3),
                score = rounded(min(1.0, peak.smoothedScore / parameters.scoreSaturation), 4)
            )
        }
    }

    private fun smooth(raw: List<Pair<Double, Double>>): List<TimedMotionScore> {
        val windowSize = max(1, round(parameters.smoothingSeconds * parameters.analysisFps).toInt())
        val window = ArrayDeque<Double>()
        var total = 0.0
        return raw.map { (timestamp, score) ->
            window.addLast(score)
            total += score
            if (window.size > windowSize) total -= window.removeFirst()
            TimedMotionScore(timestamp, score, total / window.size)
        }
    }

    private fun prepareFrame(frame: LumaFrame): LumaFrame {
        val left = (parameters.roi.x * frame.width).roundToInt().coerceIn(0, frame.width - 1)
        val top = (parameters.roi.y * frame.height).roundToInt().coerceIn(0, frame.height - 1)
        val right = ((parameters.roi.x + parameters.roi.width) * frame.width)
            .roundToInt().coerceIn(left + 1, frame.width)
        val bottom = ((parameters.roi.y + parameters.roi.height) * frame.height)
            .roundToInt().coerceIn(top + 1, frame.height)
        val width = right - left
        val height = bottom - top
        val cropped = ByteArray(width * height)
        for (row in 0 until height) {
            frame.pixels.copyInto(
                cropped,
                row * width,
                (top + row) * frame.width + left,
                (top + row) * frame.width + right
            )
        }
        return LumaFrame(
            frame.mediaTimeSeconds,
            width,
            height,
            boxBlur(cropped, width, height, parameters.blurRadius)
        )
    }

    private fun changedPixelRatio(previous: LumaFrame, current: LumaFrame): Double {
        require(previous.width == current.width && previous.height == current.height)
        var changed = 0
        for (index in current.pixels.indices) {
            val difference = kotlin.math.abs(
                (current.pixels[index].toInt() and 0xff) -
                    (previous.pixels[index].toInt() and 0xff)
            )
            if (difference > parameters.pixelDifferenceThreshold) changed++
        }
        return changed.toDouble() / current.pixels.size
    }

    private fun boxBlur(input: ByteArray, width: Int, height: Int, radius: Int): ByteArray {
        if (radius == 0) return input
        val stride = width + 1
        val integral = IntArray((width + 1) * (height + 1))
        for (y in 0 until height) {
            var rowTotal = 0
            for (x in 0 until width) {
                rowTotal += input[y * width + x].toInt() and 0xff
                integral[(y + 1) * stride + x + 1] = integral[y * stride + x + 1] + rowTotal
            }
        }
        return ByteArray(input.size) { index ->
            val x = index % width
            val y = index / width
            val left = max(0, x - radius)
            val top = max(0, y - radius)
            val right = min(width - 1, x + radius)
            val bottom = min(height - 1, y + radius)
            val sum = integral[(bottom + 1) * stride + right + 1] -
                integral[top * stride + right + 1] -
                integral[(bottom + 1) * stride + left] +
                integral[top * stride + left]
            val count = (right - left + 1) * (bottom - top + 1)
            (sum / count).toByte()
        }
    }

    private fun Double.roundToInt(): Int = round(this).toInt()

    private fun rounded(value: Double, decimalPlaces: Int): Double {
        val multiplier = Math.pow(10.0, decimalPlaces.toDouble())
        return round(value * multiplier) / multiplier
    }
}
