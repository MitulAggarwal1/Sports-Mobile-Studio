package com.golfcam.app.domain

data class LocalVideo(
    val id: String,
    val path: String,
    val recordingStartedAtEpochMillis: Long? = null,
    val sourceCameraId: String? = null
)

data class SwingCandidate(
    val startSeconds: Double,
    val endSeconds: Double,
    val peakMotionSeconds: Double,
    val score: Double
)

data class SwingDetectionResult(
    val candidates: List<SwingCandidate>,
    val sourceDurationSeconds: Double,
    val analysisDurationSeconds: Double,
    val backend: String,
    val framesAnalyzed: Int,
    val sourceVideoId: String,
    val sourceRecordingStartedAtEpochMillis: Long? = null,
    val sourceCameraId: String? = null
) {
    val processingRatio: Double
        get() = if (sourceDurationSeconds > 0.0) {
            analysisDurationSeconds / sourceDurationSeconds
        } else {
            0.0
        }
}

interface SwingDetectionEngine {
    suspend fun analyze(video: LocalVideo): SwingDetectionResult
}

class SwingDetectionException(message: String, cause: Throwable? = null) :
    RuntimeException(message, cause)
