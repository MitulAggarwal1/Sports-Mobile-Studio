package com.golfcam.app.data.swing

import com.golfcam.app.domain.CameraTrimWindow
import com.golfcam.app.domain.SwingCandidate
import com.golfcam.app.domain.TwoCameraTrimPlan
import java.io.File
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong

data class CandidatePreviewSource(
    val path: String,
    val recordingStartedAtSeconds: Double,
    val startSeconds: Double,
    val endSeconds: Double
) {
    val durationSeconds: Double get() = endSeconds - startSeconds
}

data class PostStopCandidatePreview(
    val captureId: String,
    val candidateIndex: Int,
    val candidate: SwingCandidate,
    val faceOn: CandidatePreviewSource,
    val dtl: CandidatePreviewSource,
    val canonicalStartSeconds: Double,
    val canonicalEndSeconds: Double,
    val trimPlan: TwoCameraTrimPlan,
    val ballAssessment: BallShotClassification? = null
) {
    val stableId: String = listOf(
        captureId,
        candidateIndex,
        faceOn.path,
        dtl.path,
        canonicalStartSeconds,
        canonicalEndSeconds
    ).joinToString("|")
    val canUseThisSwing: Boolean get() = true
}

data class PostStopCandidateReview(
    val captureId: String,
    val items: List<PostStopCandidatePreview>,
    val currentIndex: Int = 0
) {
    init {
        require(items.isEmpty() || currentIndex in items.indices)
    }

    val current: PostStopCandidatePreview? get() = items.getOrNull(currentIndex)
    val hasPrevious: Boolean get() = currentIndex > 0
    val hasNext: Boolean get() = currentIndex < items.lastIndex

    fun previous(): PostStopCandidateReview =
        copy(currentIndex = (currentIndex - 1).coerceAtLeast(0))

    fun next(): PostStopCandidateReview =
        copy(currentIndex = (currentIndex + 1).coerceAtMost(items.lastIndex.coerceAtLeast(0)))
}

fun postStopCandidatePreview(
    captureId: String,
    candidateIndex: Int,
    facePath: String,
    dtlPath: String,
    plan: TwoCameraTrimPlan
): PostStopCandidatePreview {
    val faceAbsoluteStart = plan.faceOnTrim.absoluteStartSeconds()
    val dtlAbsoluteStart = plan.dtlTrim.absoluteStartSeconds()
    val faceAbsoluteEnd = plan.faceOnTrim.absoluteEndSeconds()
    val dtlAbsoluteEnd = plan.dtlTrim.absoluteEndSeconds()
    val commonStart = max(faceAbsoluteStart, dtlAbsoluteStart)
    val commonEnd = min(faceAbsoluteEnd, dtlAbsoluteEnd)
    require(commonEnd > commonStart) {
        "Candidate preview does not overlap both camera recordings"
    }
    return PostStopCandidatePreview(
        captureId = captureId,
        candidateIndex = candidateIndex,
        candidate = plan.canonicalWindow.candidate,
        faceOn = plan.faceOnTrim.previewSource(facePath, commonStart, commonEnd),
        dtl = plan.dtlTrim.previewSource(dtlPath, commonStart, commonEnd),
        canonicalStartSeconds = commonStart,
        canonicalEndSeconds = commonEnd,
        trimPlan = plan
    )
}

private fun CameraTrimWindow.absoluteStartSeconds() =
    recordingStartedAtSeconds + localStartSeconds

private fun CameraTrimWindow.absoluteEndSeconds() =
    recordingStartedAtSeconds + localEndSeconds

private fun CameraTrimWindow.previewSource(
    path: String,
    commonStartSeconds: Double,
    commonEndSeconds: Double
) = CandidatePreviewSource(
    path = File(path).absolutePath,
    recordingStartedAtSeconds = recordingStartedAtSeconds,
    startSeconds = commonStartSeconds - recordingStartedAtSeconds,
    endSeconds = commonEndSeconds - recordingStartedAtSeconds
)

data class SynchronizedPreviewPlaybackState(
    val canonicalPositionSeconds: Double,
    val facePositionMillis: Long,
    val dtlPositionMillis: Long,
    val dtlExpectedPositionMillis: Long,
    val driftMillis: Long,
    val shouldCorrectDrift: Boolean,
    val reachedEnd: Boolean
)

fun synchronizedPreviewPlaybackState(
    preview: PostStopCandidatePreview,
    facePositionMillis: Long,
    dtlPositionMillis: Long,
    driftThresholdMillis: Long = 80L
): SynchronizedPreviewPlaybackState {
    require(driftThresholdMillis >= 0L)
    val canonicalPosition = preview.faceOn.recordingStartedAtSeconds +
        facePositionMillis / 1_000.0
    val expectedDtl = ((canonicalPosition - preview.dtl.recordingStartedAtSeconds) * 1_000.0)
        .roundToLong()
        .coerceIn(
            (preview.dtl.startSeconds * 1_000.0).roundToLong(),
            (preview.dtl.endSeconds * 1_000.0).roundToLong()
        )
    val drift = abs(dtlPositionMillis - expectedDtl)
    return SynchronizedPreviewPlaybackState(
        canonicalPositionSeconds = canonicalPosition,
        facePositionMillis = facePositionMillis,
        dtlPositionMillis = dtlPositionMillis,
        dtlExpectedPositionMillis = expectedDtl,
        driftMillis = drift,
        shouldCorrectDrift = drift > driftThresholdMillis,
        reachedEnd = canonicalPosition >= preview.canonicalEndSeconds
    )
}
