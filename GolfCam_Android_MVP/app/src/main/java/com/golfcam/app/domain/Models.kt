package com.golfcam.app.domain

import android.net.Uri
import java.time.Instant

enum class CameraRole(val title: String) { FACE("Face Camera"), DTL("DTL Camera") }

data class CameraDevice(
    val id: String,
    val displayName: String,
    val role: CameraRole,
    val host: String,
    val port: Int = 22,
    val username: String = "golf"
)

sealed interface CameraConnectionState {
    data object Unknown : CameraConnectionState
    data object Checking : CameraConnectionState
    data object Connected : CameraConnectionState
    data class Failed(val message: String) : CameraConnectionState
}

data class CameraStatus(
    val device: CameraDevice,
    val connectionState: CameraConnectionState,
    val hostname: String? = null,
    val cameraDetected: Boolean = false,
    val toolsAvailable: Boolean = false,
    val directoryWritable: Boolean = false,
    val storageAvailableBytes: Long? = null
) {
    val ready: Boolean
        get() = connectionState == CameraConnectionState.Connected &&
            cameraDetected && toolsAvailable && directoryWritable
}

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
    val fps: Int = 30
)

data class DownloadedSwingPair(
    val faceOnUri: Uri,
    val downTheLineUri: Uri,
    val capturedAt: Instant,
    val faceOnSizeBytes: Long,
    val downTheLineSizeBytes: Long
)
