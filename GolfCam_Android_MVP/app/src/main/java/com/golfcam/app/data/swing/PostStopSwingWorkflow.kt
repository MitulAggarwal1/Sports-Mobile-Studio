package com.golfcam.app.data.swing

import com.golfcam.app.domain.CameraRecordingTiming
import com.golfcam.app.domain.CameraRole
import com.golfcam.app.domain.GolfSession
import com.golfcam.app.domain.LocalVideo
import com.golfcam.app.domain.SwingDetectionEngine
import com.golfcam.app.domain.SwingDetectionResult
import com.golfcam.app.domain.TwoCameraSwingTrimPlanner
import com.golfcam.app.domain.TwoCameraTrimResult
import java.io.File
import java.net.URI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class PostStopSwingWorkflow(
    private val detectionEngine: SwingDetectionEngine,
    private val metadataReader: Mp4MetadataReader,
    private val trimPlanner: TwoCameraSwingTrimPlanner,
    private val pairTrimmer: TwoCameraPairTrimmer
) {
    suspend fun detectFaceOn(
        session: GolfSession,
        faceCameraId: String? = null
    ): SwingDetectionResult {
        val face = session.faceFile()
        return detectionEngine.analyze(
            LocalVideo(
                id = session.id,
                path = face.absolutePath,
                recordingStartedAtSeconds = session.faceRecordingStartedAtSeconds,
                sourceCameraId = faceCameraId
            )
        )
    }

    suspend fun trimCandidate(
        session: GolfSession,
        detection: SwingDetectionResult,
        candidateIndex: Int
    ): TwoCameraTrimResult {
        val candidate = detection.candidates.getOrNull(candidateIndex)
            ?: throw IllegalArgumentException("Selected swing candidate is unavailable")
        val face = session.faceFile()
        val dtl = session.dtlFile()
        val (faceDuration, dtlDuration) = withContext(Dispatchers.IO) {
            metadataReader.durationSeconds(face) to metadataReader.durationSeconds(dtl)
        }
        val plan = trimPlanner.plan(
            candidate,
            CameraRecordingTiming(
                CameraRole.FACE,
                session.faceRecordingStartedAtSeconds,
                faceDuration
            ),
            CameraRecordingTiming(
                CameraRole.DTL,
                session.dtlRecordingStartedAtSeconds,
                dtlDuration
            )
        )
        return pairTrimmer.createTrimmedPair(session.id, face, dtl, plan)
    }

    suspend fun prepareCandidateReview(
        session: GolfSession,
        detection: SwingDetectionResult
    ): PostStopCandidateReview {
        if (detection.candidates.isEmpty()) return PostStopCandidateReview(session.id, emptyList())
        val face = session.faceFile()
        val dtl = session.dtlFile()
        val (faceDuration, dtlDuration) = withContext(Dispatchers.IO) {
            metadataReader.durationSeconds(face) to metadataReader.durationSeconds(dtl)
        }
        val faceTiming = CameraRecordingTiming(
            CameraRole.FACE, session.faceRecordingStartedAtSeconds, faceDuration
        )
        val dtlTiming = CameraRecordingTiming(
            CameraRole.DTL, session.dtlRecordingStartedAtSeconds, dtlDuration
        )
        return PostStopCandidateReview(
            captureId = session.id,
            items = detection.candidates.mapIndexed { index, candidate ->
                postStopCandidatePreview(
                    session.id,
                    index,
                    face.absolutePath,
                    dtl.absolutePath,
                    trimPlanner.plan(candidate, faceTiming, dtlTiming)
                )
            }
        )
    }

    fun trimmedSession(result: TwoCameraTrimResult): GolfSession = GolfSession(
        id = "${result.plan.canonicalWindow.candidate.startSeconds}-trimmed",
        faceVideoUrl = File(result.faceOnOutput.outputPath).toURI().toString(),
        dtlVideoUrl = File(result.dtlOutput.outputPath).toURI().toString(),
        faceRecordingStartedAtSeconds = result.plan.faceOnTrim.recordingStartedAtSeconds +
            result.faceOnOutput.actualLocalStartSeconds,
        dtlRecordingStartedAtSeconds = result.plan.dtlTrim.recordingStartedAtSeconds +
            result.dtlOutput.actualLocalStartSeconds
    )

    private fun GolfSession.faceFile() = localFile(faceVideoUrl, "Face-On")
    private fun GolfSession.dtlFile() = localFile(dtlVideoUrl, "DTL")

    private fun localFile(url: String, label: String): File {
        val file = runCatching { File(URI(url)) }.getOrNull()
            ?: throw IllegalArgumentException("$label recording path is invalid")
        require(file.isFile) { "$label recording is unavailable" }
        return file
    }
}
