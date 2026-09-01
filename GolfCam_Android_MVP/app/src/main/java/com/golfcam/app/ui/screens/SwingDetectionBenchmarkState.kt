package com.golfcam.app.ui.screens

import com.golfcam.app.domain.SwingDetectionResult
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
    val error: String? = null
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

private fun formatSeconds(value: Double): String = "${formatDecimal(value)} s"

private fun formatDecimal(value: Double): String = String.format(Locale.US, "%.3f", value)
