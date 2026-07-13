package com.golfcam.app.data.settings

import com.golfcam.app.domain.CameraDevice
import com.golfcam.app.domain.CameraRole

enum class OperatingMode { DEMO, SSH }

data class CameraEndpoint(
    val host: String,
    val port: Int = 22,
    val username: String = "golf",
    val manualHost: String = ""
) {
    val effectiveHost: String get() = manualHost.ifBlank { host }
}

data class GolfCamSettings(
    val operatingMode: OperatingMode = OperatingMode.DEMO,
    val face: CameraEndpoint = CameraEndpoint(""),
    val dtl: CameraEndpoint = CameraEndpoint(""),
    val recordingDurationSeconds: Int = 10
) {
    fun devices() = listOf(
        CameraDevice("face", "GolfCam Face-On", CameraRole.FACE, face.effectiveHost, face.port, face.username),
        CameraDevice("dtl", "GolfCam Down-the-Line", CameraRole.DTL, dtl.effectiveHost, dtl.port, dtl.username)
    )
}
