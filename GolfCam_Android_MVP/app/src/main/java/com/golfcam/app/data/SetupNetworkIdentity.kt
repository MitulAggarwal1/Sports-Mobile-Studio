package com.golfcam.app.data

fun setupSsidForDeviceId(deviceId: String): String {
    require(deviceId.matches(Regex("GC-[A-Z0-9]{4,32}"))) { "Invalid GolfCam device ID." }
    return "GolfCam-Setup-${deviceId.removePrefix("GC-")}"
}

fun deviceIdForSetupSsid(setupSsid: String): String? {
    val suffix = setupSsid.removePrefix("GolfCam-Setup-")
    if (suffix == setupSsid || !suffix.matches(Regex("[A-Z0-9]{4,32}"))) return null
    return "GC-$suffix"
}
