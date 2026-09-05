package com.golfcam.app.data.swing

import java.time.Instant
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

object SwingVerifierV2 {
    const val VERSION = "swing-verifier-v2"
    const val SHA = "f99d9474808eed90312c8a5eda52e173a58e37f1ce17e6bbb5a1802e7ed1b2fb"
    const val PREPROCESSING = "export-jpeg88-pillow-bilinear22-rgb-v1"
    const val SAMPLING = "face-padded-0.3-0.5-inclusive10-v1"
    val shape get() = longArrayOf(1, 10, 3, 160, 160)
    fun key(id: String, sha: String = SHA, preprocessing: String = PREPROCESSING,
            sampling: String = SAMPLING) = "$id|$sha|$preprocessing|$sampling"
    fun probability(logit: Double): Double {
        require(logit.isFinite()) { "Non-finite swing_logit" }
        return if (logit >= 0) 1.0 / (1.0 + exp(-logit)) else exp(logit) / (1.0 + exp(logit))
    }
    fun predicted(probability: Double): String {
        require(probability.isFinite() && probability in 0.0..1.0)
        return if (probability >= 0.50) "SWING" else "NOT_SWING"
    }
}

fun swingVerifierV2Times(start: Double, end: Double, duration: Double): List<Double> {
    require(start.isFinite() && end.isFinite() && duration.isFinite() && duration > 0 && end >= start)
    val first = (start - 0.3).coerceIn(0.0, duration)
    val last = (end + 0.5).coerceIn(first, duration)
    return inclusiveSwingVerifierTimes(first, last, 10)
}

fun inclusiveSwingVerifierTimes(first: Double, last: Double, count: Int): List<Double> {
    require(count > 0)
    if (count == 1) return listOf((first + last) / 2.0)
    val step = (last - first) / (count - 1)
    return List(count) { first + step * it }
}

data class VerifierTiming(val extractionMs: Double = 0.0, val preprocessingMs: Double = 0.0,
    val inferenceMs: Double = 0.0, val postprocessingMs: Double = 0.0, val totalMs: Double = 0.0)

data class VerifierInference(val probability: Double? = null, val error: String? = null,
    val timing: VerifierTiming = VerifierTiming(), val parityStatus: String = "NOT_RUN")

data class SwingVerifierPrediction(
    val candidateId: String, val captureId: String,
    val verifierVersion: String = SwingVerifierV2.VERSION,
    val modelSha256: String = SwingVerifierV2.SHA,
    val preprocessingVersion: String = SwingVerifierV2.PREPROCESSING,
    val samplingVersion: String = SwingVerifierV2.SAMPLING,
    val probability: Double?, val predictedClass: String,
    val inferenceTimestamp: String, val candidateGeneratedAt: String,
    val deploymentTimestamp: String, val cohort: String,
    val labelExistedAtInference: Boolean, val timing: VerifierTiming,
    val parityStatus: String, val error: String? = null
) {
    val cacheKey get() = SwingVerifierV2.key(candidateId, modelSha256, preprocessingVersion, samplingVersion)
}

interface SwingVerifierEngine {
    suspend fun verify(item: SwingLabReviewItem): VerifierInference
    suspend fun validateFixtures(): String
}

fun verifierCohort(item: SwingLabReviewItem, deployment: String): String =
    if (item.label == null && item.firstLabeledAt == null &&
        item.analysisTimestamp?.let { Instant.parse(it) > Instant.parse(deployment) } == true &&
        Instant.ofEpochMilli(item.capturedAtMillis) > Instant.parse(deployment)) "PROSPECTIVE"
    else "RETROSPECTIVE"

data class VerifierEvaluationError(val candidateId: String, val captureId: String,
    val humanLabel: String, val probability: Double, val motionScore: Double, val error: String)
data class VerifierEvaluationReport(val cohort: String, val eligibleCandidates: Int,
    val captureGroups: Int, val tp: Int, val tn: Int, val fp: Int, val fn: Int,
    val errors: List<VerifierEvaluationError>) {
    val accuracy get() = ratio(tp + tn, eligibleCandidates)
    val swingPrecision get() = ratio(tp, tp + fp)
    val swingRecall get() = ratio(tp, tp + fn)
    val notSwingRecall get() = ratio(tn, tn + fp)
    val f1 get() = ratio(2 * tp, 2 * tp + fp + fn)
    private fun ratio(a: Int, b: Int) = if (b == 0) 0.0 else a.toDouble() / b
}

fun evaluatePersistedVerifier(items: List<SwingLabReviewItem>, predictions: List<SwingVerifierPrediction>,
                             cohort: String): VerifierEvaluationReport {
    val eligible = items.mapNotNull { item ->
        val label = item.label ?: return@mapNotNull null
        val target = swingVerifierTrainingMapping(label).binaryTarget ?: return@mapNotNull null
        val prediction = predictions.lastOrNull {
            it.cacheKey == SwingVerifierV2.key(stableSwingVerifierCandidateId(item)) &&
                it.verifierVersion == SwingVerifierV2.VERSION
        } ?: return@mapNotNull null
        val labeledAt = item.firstLabeledAt ?: return@mapNotNull null
        if (prediction.cohort != cohort || prediction.labelExistedAtInference ||
            prediction.error != null || prediction.probability == null || prediction.parityStatus != "PASS" ||
            prediction.predictedClass !in setOf("SWING", "NOT_SWING") ||
            Instant.parse(labeledAt) <= Instant.parse(prediction.inferenceTimestamp)) return@mapNotNull null
        if (cohort == "PROSPECTIVE" &&
            (Instant.parse(prediction.candidateGeneratedAt) <= Instant.parse(prediction.deploymentTimestamp) ||
                Instant.parse(prediction.candidateGeneratedAt) > Instant.parse(prediction.inferenceTimestamp) ||
                Instant.ofEpochMilli(item.capturedAtMillis) <= Instant.parse(prediction.deploymentTimestamp))) return@mapNotNull null
        Triple(item, prediction, target.name)
    }.distinctBy { it.second.candidateId }
    fun count(target: String, predicted: String) = eligible.count { it.third == target && it.second.predictedClass == predicted }
    return VerifierEvaluationReport(cohort, eligible.size, eligible.map { it.first.captureId }.distinct().size,
        count("SWING", "SWING"), count("NOT_SWING", "NOT_SWING"),
        count("NOT_SWING", "SWING"), count("SWING", "NOT_SWING"),
        eligible.filter { it.third != it.second.predictedClass }.map { (item, p, target) ->
            VerifierEvaluationError(p.candidateId, item.captureId, item.label!!.name,
                p.probability!!, item.candidate.score, if (target == "SWING") "FN" else "FP")
        })
}

data class VerifierGeometry(val decodedWidth: Int, val decodedHeight: Int,
    val resizedWidth: Int, val resizedHeight: Int, val cropLeft: Int, val cropTop: Int)

fun verifierGeometry(width: Int, height: Int): VerifierGeometry {
    require(width > 0 && height > 0)
    val w = if (width <= height) 176 else (176.0 * width / height).toInt()
    val h = if (height <= width) 176 else (176.0 * height / width).toInt()
    return VerifierGeometry(width, height, w, h,
        Math.rint((w - 160) / 2.0).toInt(), Math.rint((h - 160) / 2.0).toInt())
}

/** Separable antialiased triangle filter, 22-bit coefficients, uint8 rounding per pass.
 * Matches Pillow's RGB bilinear resampling arithmetic (not Bitmap.createScaledBitmap).
 * Reference: https://github.com/python-pillow/Pillow/blob/11.3.0/src/libImaging/Resample.c
 */
fun verifierPreprocessFrame(image: ArgbImage): FloatArray {
    val g = verifierGeometry(image.width, image.height)
    data class Weights(val first: Int, val values: IntArray)
    fun weights(size: Int, out: Int): List<Weights> {
        val scale = size.toDouble() / out
        val support = max(1.0, scale)
        return List(out) { index ->
            val center = (index + 0.5) * scale
            val first = max(0, (center - support + 0.5).toInt())
            val last = min(size, (center + support + 0.5).toInt())
            val values = DoubleArray(last - first) { max(0.0, 1.0 - kotlin.math.abs((it + first - center + 0.5) / support)) }
            val sum = values.sum()
            Weights(first, IntArray(values.size) { (0.5 + values[it] / sum * (1 shl 22)).toInt() })
        }
    }
    val wx = weights(image.width, g.resizedWidth)
    val wy = weights(image.height, g.resizedHeight)
    val horizontal = IntArray(g.resizedWidth * image.height)
    for (y in 0 until image.height) for (x in 0 until g.resizedWidth) {
        var pixel = 0xff000000.toInt()
        for (channel in 0..2) {
            val shift = 16 - channel * 8
            var sum = 1 shl 21
            wx[x].values.forEachIndexed { i, weight ->
                sum += ((image.pixels[y * image.width + wx[x].first + i] ushr shift) and 255) * weight
            }
            pixel = pixel or ((sum shr 22).coerceIn(0, 255) shl shift)
        }
        horizontal[y * g.resizedWidth + x] = pixel
    }
    val output = FloatArray(3 * 160 * 160)
    val means = floatArrayOf(.485f, .456f, .406f)
    val stds = floatArrayOf(.229f, .224f, .225f)
    for (y in 0 until 160) for (x in 0 until 160) for (channel in 0..2) {
        val weights = wy[y + g.cropTop]
        var sum = 1 shl 21
        weights.values.forEachIndexed { i, weight ->
            sum += ((horizontal[(weights.first + i) * g.resizedWidth + x + g.cropLeft] ushr (16 - channel * 8)) and 255) * weight
        }
        val pixel = (sum shr 22).coerceIn(0, 255)
        output[channel * 25600 + y * 160 + x] = (pixel.toFloat() * (1f / 255f) - means[channel]) / stds[channel]
    }
    return output
}
