package com.golfcam.app.data

import com.golfcam.app.domain.CameraRole
import com.golfcam.app.domain.CameraUnit
import com.golfcam.app.domain.GolfSession
import kotlinx.coroutines.delay

interface CameraRepository {
    suspend fun discover(): List<CameraUnit>
    suspend fun startRecording(durationSeconds: Int): GolfSession
}

class DemoCameraRepository : CameraRepository {
    override suspend fun discover(): List<CameraUnit> {
        delay(700)
        return listOf(
            CameraUnit(CameraRole.FACE, "GolfCam Face", "golfcam1.local", 86, true),
            CameraUnit(CameraRole.DTL, "GolfCam DTL", "golfcam2.local", 78, true)
        )
    }

    override suspend fun startRecording(durationSeconds: Int): GolfSession {
        delay(durationSeconds * 1_000L)
        // Public sample files keep the review UI testable before Pi REST endpoints exist.
        return GolfSession(
            id = "demo-session",
            faceVideoUrl = "https://storage.googleapis.com/exoplayer-test-media-0/BigBuckBunny_320x180.mp4",
            dtlVideoUrl = "https://storage.googleapis.com/exoplayer-test-media-0/BigBuckBunny_320x180.mp4"
        )
    }
}
