package com.golfcam.app.data.swing

import com.golfcam.app.domain.LocalVideo
import com.golfcam.app.domain.SwingCandidate
import com.golfcam.app.domain.SwingDetectionEngine
import com.golfcam.app.domain.SwingDetectionException
import com.golfcam.app.domain.SwingDetectionResult
import com.squareup.moshi.JsonClass

@JsonClass(generateAdapter = false)
data class CloudSwingAnalysisRequest(
    val sourceVideoId: String,
    val uploadReference: String,
    val recordingStartedAtEpochMillis: Long? = null
)

@JsonClass(generateAdapter = false)
data class CloudSwingCandidate(
    val startSeconds: Double,
    val endSeconds: Double,
    val peakMotionSeconds: Double,
    val score: Double
)

@JsonClass(generateAdapter = false)
data class CloudSwingAnalysisResult(
    val candidates: List<CloudSwingCandidate>,
    val sourceDurationSeconds: Double,
    val analysisDurationSeconds: Double? = null,
    val backend: String? = null,
    val framesAnalyzed: Int? = null
)

@JsonClass(generateAdapter = false)
data class CloudSwingAnalysisResponse(
    val jobId: String,
    val status: String,
    val result: CloudSwingAnalysisResult? = null,
    val error: String? = null
)

/**
 * Future networking/upload boundary. A production implementation may upload the local file or
 * exchange it for an object reference, but credentials and HTTP behavior do not belong here.
 */
fun interface CloudSwingAnalysisTransport {
    suspend fun submit(video: LocalVideo): CloudSwingAnalysisResponse
}

class CloudSwingDetectionEngine(
    private val transport: CloudSwingAnalysisTransport
) : SwingDetectionEngine {
    override suspend fun analyze(video: LocalVideo): SwingDetectionResult {
        val response = transport.submit(video)
        if (response.status != "completed" || response.result == null) {
            throw SwingDetectionException(
                response.error ?: "Cloud swing-analysis job ${response.jobId} is ${response.status}"
            )
        }
        val result = response.result
        return SwingDetectionResult(
            candidates = result.candidates.map { candidate ->
                SwingCandidate(
                    candidate.startSeconds,
                    candidate.endSeconds,
                    candidate.peakMotionSeconds,
                    candidate.score
                )
            },
            sourceDurationSeconds = result.sourceDurationSeconds,
            analysisDurationSeconds = result.analysisDurationSeconds ?: 0.0,
            backend = result.backend ?: "cloud",
            framesAnalyzed = result.framesAnalyzed ?: 0,
            sourceVideoId = video.id,
            sourceRecordingStartedAtEpochMillis = video.recordingStartedAtEpochMillis,
            sourceCameraId = video.sourceCameraId
        )
    }
}
