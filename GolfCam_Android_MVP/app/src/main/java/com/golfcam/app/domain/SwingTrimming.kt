package com.golfcam.app.domain

import kotlin.math.max
import kotlin.math.min
import kotlin.math.abs

data class CanonicalSwingWindow(
    val absoluteStartSeconds: Double,
    val absoluteEndSeconds: Double,
    val candidate: SwingCandidate,
    val preRollSeconds: Double,
    val postRollSeconds: Double
)

data class CameraTrimWindow(
    val camera: CameraRole,
    val recordingStartedAtSeconds: Double,
    val sourceDurationSeconds: Double,
    val localStartSeconds: Double,
    val localEndSeconds: Double,
    val clampedAtStart: Boolean,
    val clampedAtEnd: Boolean
) {
    val durationSeconds: Double get() = localEndSeconds - localStartSeconds
}

data class TwoCameraTrimPlan(
    val canonicalWindow: CanonicalSwingWindow,
    val faceOnTrim: CameraTrimWindow,
    val dtlTrim: CameraTrimWindow
) {
    val synchronizationOffsetSeconds: Double
        get() = faceOnTrim.recordingStartedAtSeconds - dtlTrim.recordingStartedAtSeconds
}

data class CameraRecordingTiming(
    val camera: CameraRole,
    val recordingStartedAtSeconds: Double?,
    val sourceDurationSeconds: Double
)

class SwingTrimPlanningException(message: String) : IllegalArgumentException(message)

class TwoCameraSwingTrimPlanner(
    private val preRollSeconds: Double = 0.5,
    private val postRollSeconds: Double = 0.8
) {
    init {
        require(preRollSeconds >= 0.0)
        require(postRollSeconds >= 0.0)
    }

    fun plan(
        candidate: SwingCandidate,
        faceOn: CameraRecordingTiming,
        dtl: CameraRecordingTiming
    ): TwoCameraTrimPlan {
        require(faceOn.camera == CameraRole.FACE)
        require(dtl.camera == CameraRole.DTL)
        validateCandidate(candidate)
        val faceStart = faceOn.recordingStartedAtSeconds
            ?: throw SwingTrimPlanningException("Face-On recordingStartedAt is missing")
        val dtlStart = dtl.recordingStartedAtSeconds
            ?: throw SwingTrimPlanningException("DTL recordingStartedAt is missing")
        validateTiming(faceOn, faceStart)
        validateTiming(dtl, dtlStart)

        val canonical = CanonicalSwingWindow(
            absoluteStartSeconds = faceStart + candidate.startSeconds - preRollSeconds,
            absoluteEndSeconds = faceStart + candidate.endSeconds + postRollSeconds,
            candidate = candidate,
            preRollSeconds = preRollSeconds,
            postRollSeconds = postRollSeconds
        )
        return TwoCameraTrimPlan(
            canonical,
            cameraWindow(faceOn, faceStart, canonical),
            cameraWindow(dtl, dtlStart, canonical)
        )
    }

    private fun cameraWindow(
        timing: CameraRecordingTiming,
        startedAt: Double,
        canonical: CanonicalSwingWindow
    ): CameraTrimWindow {
        val requestedStart = canonical.absoluteStartSeconds - startedAt
        val requestedEnd = canonical.absoluteEndSeconds - startedAt
        val localStart = max(0.0, requestedStart)
        val localEnd = min(timing.sourceDurationSeconds, requestedEnd)
        if (localEnd <= localStart) {
            throw SwingTrimPlanningException(
                "Canonical swing window does not overlap the ${timing.camera.title} recording"
            )
        }
        return CameraTrimWindow(
            camera = timing.camera,
            recordingStartedAtSeconds = startedAt,
            sourceDurationSeconds = timing.sourceDurationSeconds,
            localStartSeconds = localStart,
            localEndSeconds = localEnd,
            clampedAtStart = localStart != requestedStart,
            clampedAtEnd = localEnd != requestedEnd
        )
    }

    private fun validateCandidate(candidate: SwingCandidate) {
        if (!candidate.startSeconds.isFinite() || !candidate.endSeconds.isFinite() ||
            candidate.startSeconds < 0.0 || candidate.endSeconds <= candidate.startSeconds
        ) {
            throw SwingTrimPlanningException("Selected swing candidate has an invalid time range")
        }
    }

    private fun validateTiming(timing: CameraRecordingTiming, startedAt: Double) {
        if (!startedAt.isFinite()) {
            throw SwingTrimPlanningException("${timing.camera.title} recordingStartedAt is invalid")
        }
        if (!timing.sourceDurationSeconds.isFinite() || timing.sourceDurationSeconds <= 0.0) {
            throw SwingTrimPlanningException("${timing.camera.title} source duration is invalid")
        }
    }
}

data class TrimmedCameraVideo(
    val camera: CameraRole,
    val outputPath: String,
    val requestedLocalStartSeconds: Double,
    val requestedLocalEndSeconds: Double,
    val actualLocalStartSeconds: Double,
    val actualLocalEndSeconds: Double,
    val outputDurationSeconds: Double,
    val trimBackend: TrimBackend = TrimBackend.FRAME_ACCURATE,
    val precedingKeyframeStartSeconds: Double? = null
)

enum class TrimBackend {
    FRAME_ACCURATE,
    KEYFRAME_COPY
}

fun isFrameAccurateStart(
    requestedStartSeconds: Double,
    actualStartSeconds: Double,
    sourceFrameRate: Double
): Boolean {
    require(sourceFrameRate.isFinite() && sourceFrameRate > 0.0)
    return abs(actualStartSeconds - requestedStartSeconds) <= 1.0 / sourceFrameRate + 1e-6
}

data class TwoCameraTrimResult(
    val plan: TwoCameraTrimPlan,
    val selectedCandidate: SwingCandidate,
    val faceOnOutput: TrimmedCameraVideo,
    val dtlOutput: TrimmedCameraVideo,
    val processingDurationSeconds: Double
) {
    val requestedAbsoluteStartDifferenceSeconds: Double
        get() = (faceOnOutput.requestedLocalStartSeconds +
            plan.faceOnTrim.recordingStartedAtSeconds) -
            (dtlOutput.requestedLocalStartSeconds + plan.dtlTrim.recordingStartedAtSeconds)

    val actualAbsoluteStartDifferenceSeconds: Double
        get() = (faceOnOutput.actualLocalStartSeconds +
            plan.faceOnTrim.recordingStartedAtSeconds) -
            (dtlOutput.actualLocalStartSeconds + plan.dtlTrim.recordingStartedAtSeconds)
}
