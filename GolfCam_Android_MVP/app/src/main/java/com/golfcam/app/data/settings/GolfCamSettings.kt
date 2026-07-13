package com.golfcam.app.data.settings

enum class OperatingMode { DEMO, REST }

data class CameraEndpoint(val baseUrl: String)

data class GolfCamSettings(
    val operatingMode: OperatingMode = OperatingMode.DEMO,
    val face: CameraEndpoint = CameraEndpoint(DEFAULT_FACE_URL),
    val dtl: CameraEndpoint = CameraEndpoint(DEFAULT_DTL_URL),
    val recordingDurationSeconds: Int = 10
) {
    companion object {
        const val DEFAULT_FACE_URL = "http://192.0.2.11:8080"
        const val DEFAULT_DTL_URL = "http://192.0.2.12:8080"
    }
}
