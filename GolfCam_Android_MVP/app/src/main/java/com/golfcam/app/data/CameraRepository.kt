package com.golfcam.app.data

import com.golfcam.app.domain.CameraRole
import com.golfcam.app.domain.CameraUnit
import com.golfcam.app.domain.GolfSession
import kotlinx.coroutines.delay

enum class CaptureProgress { PREPARING, RECORDING, FINALIZING, PROCESSING, DOWNLOADING }

interface CameraRepository {
    suspend fun discover(): List<CameraUnit>
    suspend fun startRecording(onProgress: (CaptureProgress) -> Unit = {})
    suspend fun stopRecording(onProgress: (CaptureProgress) -> Unit = {}): GolfSession
}

class DemoCameraRepository : CameraRepository {
    private var recording = false
    override suspend fun discover(): List<CameraUnit> {
        delay(700)
        return listOf(
            CameraUnit(CameraRole.FACE, "GolfCam Face", "Demo camera", 86, true),
            CameraUnit(CameraRole.DTL, "GolfCam DTL", "Demo camera", 78, true)
        )
    }

    override suspend fun startRecording(onProgress: (CaptureProgress) -> Unit) {
        check(!recording) { "Capture already in progress" }
        onProgress(CaptureProgress.PREPARING)
        delay(300)
        onProgress(CaptureProgress.RECORDING)
        recording = true
    }

    override suspend fun stopRecording(
        onProgress: (CaptureProgress) -> Unit
    ): GolfSession {
        check(recording) { "No recording is active" }
        recording = false
        onProgress(CaptureProgress.FINALIZING)
        delay(300)
        return GolfSession(
            id = "demo-session",
            faceVideoUrl = "https://storage.googleapis.com/exoplayer-test-media-0/BigBuckBunny_320x180.mp4",
            dtlVideoUrl = "https://storage.googleapis.com/exoplayer-test-media-0/BigBuckBunny_320x180.mp4"
        )
    }
}
