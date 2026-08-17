package com.golfcam.app.data.settings

import com.golfcam.app.data.CameraUrls
import com.golfcam.app.data.DiscoveredRestCamera
import com.golfcam.app.domain.CameraRole

data class GolfCamSystemMember(
    val deviceId: String,
    val role: CameraRole? = null,
    val baseUrl: String
)

data class GolfCamSystemMembership(
    val camera1: GolfCamSystemMember? = null,
    val camera2: GolfCamSystemMember? = null
) {
    val members: List<GolfCamSystemMember>
        get() = listOfNotNull(camera1, camera2)

    val hasValidPair: Boolean
        get() = members.size == 2 && members.map { it.deviceId }.distinct().size == 2

    val hasValidRoles: Boolean
        get() = hasValidPair && members.mapNotNull { it.role }.toSet() == CameraRole.entries.toSet()

    fun add(camera: DiscoveredRestCamera): GolfCamSystemMembership {
        require(camera.deviceId !in members.map { it.deviceId }) {
            "${camera.deviceId} is already part of this GolfCam system."
        }
        val member = GolfCamSystemMember(camera.deviceId, camera.role, camera.baseUrl)
        return when {
            camera1 == null -> copy(camera1 = member)
            camera2 == null -> copy(camera2 = member)
            else -> error("This GolfCam system already has two cameras.")
        }
    }

    fun assign(faceDeviceId: String): GolfCamSystemMembership {
        require(hasValidPair && members.any { it.deviceId == faceDeviceId }) {
            "Choose one system camera as Face-On."
        }
        return copy(
            camera1 = camera1?.copy(
                role = if (camera1.deviceId == faceDeviceId) CameraRole.FACE else CameraRole.DTL
            ),
            camera2 = camera2?.copy(
                role = if (camera2.deviceId == faceDeviceId) CameraRole.FACE else CameraRole.DTL
            )
        )
    }

    fun refreshAddresses(discovered: Map<String, DiscoveredRestCamera>) = copy(
        camera1 = camera1?.refresh(discovered),
        camera2 = camera2?.refresh(discovered)
    )

    fun remove(deviceId: String): GolfCamSystemMembership {
        val remaining = members.filterNot { it.deviceId == deviceId }
        return GolfCamSystemMembership(
            camera1 = remaining.getOrNull(0),
            camera2 = remaining.getOrNull(1)
        )
    }

    fun roleUrls(): CameraUrls = CameraUrls(
        face = members.firstOrNull { it.role == CameraRole.FACE }?.baseUrl,
        dtl = members.firstOrNull { it.role == CameraRole.DTL }?.baseUrl
    )
}

private fun GolfCamSystemMember.refresh(
    discovered: Map<String, DiscoveredRestCamera>
): GolfCamSystemMember = discovered[deviceId]?.let { copy(baseUrl = it.baseUrl) } ?: this
