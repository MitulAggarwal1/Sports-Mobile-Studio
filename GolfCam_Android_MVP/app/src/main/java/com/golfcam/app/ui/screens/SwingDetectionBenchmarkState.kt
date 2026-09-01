package com.golfcam.app.ui.screens

import com.golfcam.app.domain.SwingDetectionResult
import com.golfcam.app.domain.TwoCameraTrimPlan
import com.golfcam.app.domain.TwoCameraTrimResult
import java.util.Locale

data class SwingBenchmarkVideo(
    val id: String,
    val label: String
)

data class SwingDetectionBenchmarkState(
    val videos: List<SwingBenchmarkVideo> = emptyList(),
    val selectedVideoId: String? = null,
    val running: Boolean = false,
    val result: SwingDetectionResult? = null,
    val error: String? = null,
    val selectedCandidateIndex: Int? = null,
    val planningTrim: Boolean = false,
    val trimPlan: TwoCameraTrimPlan? = null,
    val trimming: Boolean = false,
    val trimResult: TwoCameraTrimResult? = null,
    val trimError: String? = null
)

data class SwingDetectionBenchmarkPresentation(
    val backend: String,
    val videoDuration: String,
    val analysisDuration: String,
    val processingRatio: String,
    val framesAnalyzed: String,
    val candidates: List<String>
)

fun formatSwingDetectionBenchmark(
    result: SwingDetectionResult
): SwingDetectionBenchmarkPresentation = SwingDetectionBenchmarkPresentation(
    backend = result.backend,
    videoDuration = formatSeconds(result.sourceDurationSeconds),
    analysisDuration = formatSeconds(result.analysisDurationSeconds),
    processingRatio = String.format(Locale.US, "%.2f×", result.processingRatio),
    framesAnalyzed = result.framesAnalyzed.toString(),
    candidates = result.candidates.map { candidate ->
        String.format(
            Locale.US,
            "%.2f–%.2f s · peak %.2f s · score %.2f",
            candidate.startSeconds,
            candidate.endSeconds,
            candidate.peakMotionSeconds,
            candidate.score
        )
    }
)

fun swingDetectionBenchmarkLog(result: SwingDetectionResult): String = buildString {
    append("swing_benchmark backend=").append(result.backend)
    append(" source_seconds=").append(formatDecimal(result.sourceDurationSeconds))
    append(" analysis_seconds=").append(formatDecimal(result.analysisDurationSeconds))
    append(" frames=").append(result.framesAnalyzed)
    append(" candidates=")
    append(result.candidates.joinToString(prefix = "[", postfix = "]") { candidate ->
        "${formatDecimal(candidate.startSeconds)}-${formatDecimal(candidate.endSeconds)}"
    })
}

data class SwingTrimPlanPresentation(
    val canonicalWindow: String,
    val faceOnWindow: String,
    val dtlWindow: String,
    val synchronizationOffset: String
)

fun formatSwingTrimPlan(plan: TwoCameraTrimPlan): SwingTrimPlanPresentation =
    SwingTrimPlanPresentation(
        canonicalWindow = formatRange(
            plan.canonicalWindow.absoluteStartSeconds,
            plan.canonicalWindow.absoluteEndSeconds
        ),
        faceOnWindow = formatRange(
            plan.faceOnTrim.localStartSeconds,
            plan.faceOnTrim.localEndSeconds
        ),
        dtlWindow = formatRange(plan.dtlTrim.localStartSeconds, plan.dtlTrim.localEndSeconds),
        synchronizationOffset = String.format(
            Locale.US,
            "%+.6f s",
            plan.synchronizationOffsetSeconds
        )
    )

data class SwingTrimResultPresentation(
    val faceOnOutput: String,
    val dtlOutput: String,
    val faceOnDuration: String,
    val dtlDuration: String,
    val processingDuration: String,
    val requestedFaceOnWindow: String,
    val actualFaceOnWindow: String,
    val actualDtlWindow: String,
    val backend: String,
    val requestedStartDifference: String,
    val actualStartDifference: String,
    val faceOnKeyframeDiagnostic: String,
    val dtlKeyframeDiagnostic: String
)

fun formatSwingTrimResult(result: TwoCameraTrimResult): SwingTrimResultPresentation =
    SwingTrimResultPresentation(
        faceOnOutput = java.io.File(result.faceOnOutput.outputPath).name,
        dtlOutput = java.io.File(result.dtlOutput.outputPath).name,
        faceOnDuration = formatSeconds(result.faceOnOutput.outputDurationSeconds),
        dtlDuration = formatSeconds(result.dtlOutput.outputDurationSeconds),
        processingDuration = formatSeconds(result.processingDurationSeconds),
        requestedFaceOnWindow = formatRange(
            result.faceOnOutput.requestedLocalStartSeconds,
            result.faceOnOutput.requestedLocalEndSeconds
        ),
        actualFaceOnWindow = formatRange(
            result.faceOnOutput.actualLocalStartSeconds,
            result.faceOnOutput.actualLocalEndSeconds
        ),
        actualDtlWindow = formatRange(
            result.dtlOutput.actualLocalStartSeconds,
            result.dtlOutput.actualLocalEndSeconds
        ),
        backend = if (result.faceOnOutput.trimBackend == result.dtlOutput.trimBackend) {
            result.faceOnOutput.trimBackend.name
        } else {
            "${result.faceOnOutput.trimBackend.name} / ${result.dtlOutput.trimBackend.name}"
        },
        requestedStartDifference = String.format(
            Locale.US,
            "%+.6f s",
            result.requestedAbsoluteStartDifferenceSeconds
        ),
        actualStartDifference = String.format(
            Locale.US,
            "%+.6f s",
            result.actualAbsoluteStartDifferenceSeconds
        ),
        faceOnKeyframeDiagnostic = formatKeyframeDiagnostic(result.faceOnOutput),
        dtlKeyframeDiagnostic = formatKeyframeDiagnostic(result.dtlOutput)
    )

private fun formatKeyframeDiagnostic(video: com.golfcam.app.domain.TrimmedCameraVideo): String =
    video.precedingKeyframeStartSeconds?.let { keyframe ->
        String.format(
            Locale.US,
            "requested %.3f s; preceding keyframe %.3f s",
            video.requestedLocalStartSeconds,
            keyframe
        )
    } ?: "not available"

private fun formatSeconds(value: Double): String = "${formatDecimal(value)} s"

private fun formatRange(start: Double, end: Double): String =
    String.format(Locale.US, "%.3f–%.3f s", start, end)

private fun formatDecimal(value: Double): String = String.format(Locale.US, "%.3f", value)
