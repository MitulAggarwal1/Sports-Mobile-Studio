package com.golfcam.app.data.swing

import java.security.MessageDigest
import kotlin.math.max
import kotlin.math.min

enum class SwingLabNotSwingSubtype(val displayName: String) {
    SETUP("Setup"),
    WAGGLE("Waggle"),
    WALKING("Walking"),
    ADDRESS_MOVEMENT("Address movement"),
    OTHER("Other")
}

enum class SwingVerifierBinaryTarget { SWING, NOT_SWING }

data class SwingVerifierTrainingMapping(
    val binaryTarget: SwingVerifierBinaryTarget?,
    val includedInBinaryV1: Boolean,
    val exclusionReason: String? = null
)

fun swingVerifierTrainingMapping(label: SwingLabDeveloperLabel): SwingVerifierTrainingMapping =
    when (label) {
        SwingLabDeveloperLabel.REAL_SWING,
        SwingLabDeveloperLabel.PRACTICE_SWING -> SwingVerifierTrainingMapping(
            SwingVerifierBinaryTarget.SWING, true
        )
        SwingLabDeveloperLabel.NOT_A_SWING -> SwingVerifierTrainingMapping(
            SwingVerifierBinaryTarget.NOT_SWING, true
        )
        SwingLabDeveloperLabel.PARTIAL_SWING -> SwingVerifierTrainingMapping(
            null, false, "PARTIAL_SWING excluded from binary v1"
        )
        SwingLabDeveloperLabel.BAD_DETECTION -> SwingVerifierTrainingMapping(
            null, false, "BAD_DETECTION excluded from training"
        )
        SwingLabDeveloperLabel.CONTAINS_UNDETECTED_SWING -> SwingVerifierTrainingMapping(
            null, false, "Video-level missed-swing label"
        )
    }

data class SwingVerifierSample(
    val candidateId: String,
    val captureGroupId: String,
    val captureId: String,
    val candidateIndex: Int,
    val humanLabel: String,
    val binaryTarget: String?,
    val includedInBinaryV1: Boolean,
    val exclusionReason: String?,
    val notSwingSubtype: String?,
    val candidateStartSeconds: Double,
    val candidateEndSeconds: Double,
    val paddedStartSeconds: Double,
    val paddedEndSeconds: Double,
    val faceOnPath: String,
    val dtlPath: String?,
    val faceRecordingStartedAtSeconds: Double?,
    val dtlRecordingStartedAtSeconds: Double?,
    val motionScore: Double,
    val ballAssessment: String?,
    val detectorVersion: String,
    val detectorConfiguration: String,
    val sourceIdentity: String,
    val frameFiles: List<String> = emptyList()
)

data class SwingVerifierDatasetManifest(
    val schemaVersion: Int = 1,
    val createdAt: String,
    val frameCountPerIncludedSample: Int,
    val splitUnit: String = "captureGroupId",
    val samples: List<SwingVerifierSample>
) {
    val includedSampleCount: Int get() = samples.count { it.includedInBinaryV1 }
    val excludedSampleCount: Int get() = samples.size - includedSampleCount
}

data class SwingVerifierExportResult(
    val directoryPath: String,
    val metadataPath: String,
    val includedSamples: Int,
    val excludedSamples: Int,
    val framesWritten: Int
)

fun interface SwingVerifierDatasetExporter {
    suspend fun export(manifest: SwingVerifierDatasetManifest): SwingVerifierExportResult
}

fun buildSwingVerifierDatasetManifest(
    items: List<SwingLabReviewItem>,
    createdAt: String,
    frameCount: Int = 10,
    preRollSeconds: Double = 0.3,
    postRollSeconds: Double = 0.5
): SwingVerifierDatasetManifest {
    require(frameCount in 8..12)
    val samples = items.mapNotNull { item ->
        val label = item.label ?: return@mapNotNull null
        val mapping = swingVerifierTrainingMapping(label)
        val paddedStart = max(0.0, item.candidate.startSeconds - preRollSeconds)
        val paddedEnd = min(item.sourceDurationSeconds, item.candidate.endSeconds + postRollSeconds)
        SwingVerifierSample(
            candidateId = stableSwingVerifierCandidateId(item),
            captureGroupId = item.captureId,
            captureId = item.captureId,
            candidateIndex = item.candidateIndex,
            humanLabel = label.name,
            binaryTarget = mapping.binaryTarget?.name,
            includedInBinaryV1 = mapping.includedInBinaryV1,
            exclusionReason = mapping.exclusionReason,
            notSwingSubtype = item.notSwingSubtype?.name,
            candidateStartSeconds = item.candidate.startSeconds,
            candidateEndSeconds = item.candidate.endSeconds,
            paddedStartSeconds = paddedStart,
            paddedEndSeconds = paddedEnd,
            faceOnPath = item.facePath,
            dtlPath = item.dtlPath,
            faceRecordingStartedAtSeconds = item.faceRecordingStartedAtSeconds,
            dtlRecordingStartedAtSeconds = item.dtlRecordingStartedAtSeconds,
            motionScore = item.candidate.score,
            ballAssessment = item.ballValidation?.combinedResult?.classification?.name
                ?: item.ballValidation?.result?.classification?.name,
            detectorVersion = item.detectorVersion,
            detectorConfiguration = item.detectorConfiguration,
            sourceIdentity = item.faceVideoIdentity
        )
    }
    return SwingVerifierDatasetManifest(
        createdAt = createdAt,
        frameCountPerIncludedSample = frameCount,
        samples = samples
    )
}

fun stableSwingVerifierCandidateId(item: SwingLabReviewItem): String {
    val identity = listOf(
        item.captureId,
        item.faceVideoIdentity,
        item.detectorVersion,
        item.detectorConfiguration,
        item.candidateIndex,
        item.candidate.startSeconds,
        item.candidate.endSeconds
    ).joinToString("|")
    val digest = MessageDigest.getInstance("SHA-256").digest(identity.toByteArray())
    return "candidate-" + digest.take(12).joinToString("") {
        "%02x".format(it.toInt() and 0xff)
    }
}

fun deterministicSwingVerifierFrameTimes(sample: SwingVerifierSample, count: Int): List<Double> {
    require(count > 0)
    if (count == 1) return listOf((sample.paddedStartSeconds + sample.paddedEndSeconds) / 2.0)
    val step = (sample.paddedEndSeconds - sample.paddedStartSeconds) / (count - 1)
    return List(count) { sample.paddedStartSeconds + step * it }
}

data class SwingVerifierEvaluation(
    val truePositive: Int,
    val falsePositive: Int,
    val trueNegative: Int,
    val falseNegative: Int,
    val notSwingSubtypeErrors: Map<String, Int>
) {
    val precision: Double get() = ratio(truePositive, truePositive + falsePositive)
    val recall: Double get() = ratio(truePositive, truePositive + falseNegative)
    val f1: Double get() = if (precision + recall == 0.0) 0.0
        else 2.0 * precision * recall / (precision + recall)
}

fun evaluateSwingVerifier(
    samples: List<SwingVerifierSample>,
    predictions: Map<String, SwingVerifierBinaryTarget>
): SwingVerifierEvaluation {
    val eligible = samples.filter { it.includedInBinaryV1 && it.binaryTarget != null }
    fun expected(sample: SwingVerifierSample) = SwingVerifierBinaryTarget.valueOf(sample.binaryTarget!!)
    val tp = eligible.count { expected(it) == SwingVerifierBinaryTarget.SWING && predictions[it.candidateId] == SwingVerifierBinaryTarget.SWING }
    val fp = eligible.count { expected(it) == SwingVerifierBinaryTarget.NOT_SWING && predictions[it.candidateId] == SwingVerifierBinaryTarget.SWING }
    val tn = eligible.count { expected(it) == SwingVerifierBinaryTarget.NOT_SWING && predictions[it.candidateId] == SwingVerifierBinaryTarget.NOT_SWING }
    val fn = eligible.count { expected(it) == SwingVerifierBinaryTarget.SWING && predictions[it.candidateId] == SwingVerifierBinaryTarget.NOT_SWING }
    return SwingVerifierEvaluation(
        tp, fp, tn, fn,
        eligible.filter {
            expected(it) == SwingVerifierBinaryTarget.NOT_SWING &&
                predictions[it.candidateId] == SwingVerifierBinaryTarget.SWING
        }.groupingBy { it.notSwingSubtype ?: "UNSPECIFIED" }.eachCount()
    )
}

private fun ratio(numerator: Int, denominator: Int) =
    if (denominator == 0) 0.0 else numerator.toDouble() / denominator
