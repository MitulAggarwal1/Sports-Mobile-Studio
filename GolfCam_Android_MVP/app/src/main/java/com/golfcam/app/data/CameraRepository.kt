package com.golfcam.app.data

import com.golfcam.app.domain.CameraRole
import com.golfcam.app.domain.CameraStatus
import com.golfcam.app.domain.CameraUnit
import com.golfcam.app.domain.GolfSession
import kotlinx.coroutines.delay

enum class CaptureProgress { PREPARING, RECORDING, PROCESSING, DOWNLOADING }

interface CameraRepository {
    suspend fun discover(): List<CameraUnit>
    suspend fun cameraStatuses(): List<CameraStatus> = emptyList()
    suspend fun startRecording(
        durationSeconds: Int,
        onProgress: (CaptureProgress) -> Unit = {}
    ): GolfSession
}

class DemoCameraRepository : CameraRepository {
    override suspend fun discover(): List<CameraUnit> {
        delay(700)
        return listOf(
            CameraUnit(CameraRole.FACE, "GolfCam Face", "Demo camera", 86, true),
            CameraUnit(CameraRole.DTL, "GolfCam DTL", "Demo camera", 78, true)
        )
    }

    override suspend fun startRecording(
        durationSeconds: Int,
        onProgress: (CaptureProgress) -> Unit
    ): GolfSession {
        onProgress(CaptureProgress.PREPARING)
        delay(300)
        onProgress(CaptureProgress.RECORDING)
        delay(durationSeconds * 1_000L)
        onProgress(CaptureProgress.PROCESSING)
        delay(300)
        return GolfSession(
            id = "demo-session",
            faceVideoUrl = "https://storage.googleapis.com/exoplayer-test-media-0/BigBuckBunny_320x180.mp4",
            dtlVideoUrl = "https://storage.googleapis.com/exoplayer-test-media-0/BigBuckBunny_320x180.mp4"
        )
    }
}
