package com.golfcam.app.data

import java.net.URI
import java.net.URLDecoder

data class GolfCamPairing(
    val version: Int,
    val deviceId: String,
    val setupSsid: String,
    val credential: SetupNetworkCredential
)

fun setupSsidForDeviceId(deviceId: String): String {
    require(deviceId.matches(Regex("GC-[A-Z0-9]{4,32}"))) { "Invalid GolfCam device ID." }
    return "GolfCam-Setup-${deviceId.removePrefix("GC-")}"
}

fun deviceIdForSetupSsid(setupSsid: String): String? {
    val suffix = setupSsid.removePrefix("GolfCam-Setup-")
    if (suffix == setupSsid || !suffix.matches(Regex("[A-Z0-9]{4,32}"))) return null
    return "GC-$suffix"
}

object GolfCamPairingQr {
    fun parse(raw: String): GolfCamPairing {
        val invalid = "This is not a valid GolfCam pairing QR code."
        val uri = runCatching { URI(raw.trim()) }.getOrElse { throw IllegalArgumentException(invalid) }
        require(
            uri.scheme == "golfcam" && uri.host == "pair" &&
                uri.path.isNullOrEmpty() && uri.fragment == null && uri.userInfo == null
        ) { invalid }
        val parameters = runCatching {
            val pairs = uri.rawQuery.orEmpty().split('&').filter { it.isNotEmpty() }.map { part ->
                val pieces = part.split('=', limit = 2)
                require(pieces.size == 2)
                URLDecoder.decode(pieces[0], "UTF-8") to
                    URLDecoder.decode(pieces[1], "UTF-8")
            }
            require(pairs.map { it.first }.distinct().size == pairs.size)
            pairs.toMap()
        }.getOrElse { throw IllegalArgumentException(invalid) }
        val version = parameters["v"]?.toIntOrNull()
            ?: throw IllegalArgumentException(invalid)
        require(version == 1) { "This GolfCam pairing QR version is not supported." }
        require(parameters["product"] == "GolfCam") { invalid }
        val deviceId = parameters["id"].orEmpty()
        require(deviceId.matches(Regex("GC-[A-Z0-9]{4,32}"))) { invalid }
        val setupSsid = parameters["ssid"].orEmpty()
        require(setupSsid == setupSsidForDeviceId(deviceId)) { invalid }
        val credential = runCatching {
            SetupNetworkCredential.fromPairingSecret(parameters["secret"].orEmpty())
        }.getOrElse { throw IllegalArgumentException(invalid) }
        return GolfCamPairing(version, deviceId, setupSsid, credential)
    }
}
