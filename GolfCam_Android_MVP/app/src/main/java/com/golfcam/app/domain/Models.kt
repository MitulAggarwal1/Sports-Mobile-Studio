package com.golfcam.app.domain

enum class CameraRole(val title: String) { FACE("Face Camera"), DTL("DTL Camera") }

data class CameraUnit(
    val role: CameraRole,
    val displayName: String,
    val host: String,
    val batteryPercent: Int,
    val connected: Boolean,
    val recording: Boolean = false,
    val cameraDetected: Boolean = connected,
    val ready: Boolean = connected,
    val errorMessage: String? = null
)

data class GolfSession(
    val id: String,
    val faceVideoUrl: String,
    val dtlVideoUrl: String,
    val fps: Int = 30,
    val faceRecordingStartedAtSeconds: Double? = null,
    val dtlRecordingStartedAtSeconds: Double? = null
)
