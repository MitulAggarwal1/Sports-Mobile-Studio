package com.golfcam.app.ui.screens

import com.golfcam.app.data.settings.GolfCamSystemMember
import com.golfcam.app.data.settings.GolfCamSystemMembership
import com.golfcam.app.domain.CameraRole

internal data class SavedCameraPresentation(
    val slot: Int,
    val deviceId: String,
    val roleLabel: String,
    val connectionStatus: String?
)

enum class CameraManagementReturnDestination { ADD_GOLFCAM, SETTINGS }

data class ManagedCameraNavigation(
    val deviceId: String,
    val returnDestination: CameraManagementReturnDestination
)

internal enum class ManagedCameraAction(val label: String) {
    CHANGE_WIFI("Change Wi-Fi"),
    REMOVE_FROM_APP("Remove from app"),
    FACTORY_RESET("Factory reset")
}

internal fun savedCameraPresentations(
    membership: GolfCamSystemMembership,
    statuses: Map<CameraRole, String>
): List<SavedCameraPresentation> = membership.members.mapIndexed { index, member ->
    SavedCameraPresentation(
        slot = index + 1,
        deviceId = member.deviceId,
        roleLabel = when (member.role) {
            CameraRole.FACE -> "Face-On"
            CameraRole.DTL -> "Down-the-Line"
            null -> "Camera ${index + 1}"
        },
        connectionStatus = member.role?.let(statuses::get)?.let(::customerConnectionStatus)
    )
}

internal fun managedSavedCamera(
    membership: GolfCamSystemMembership,
    deviceId: String?
): GolfCamSystemMember? = membership.members.firstOrNull { it.deviceId == deviceId }

internal fun openManagedCamera(
    membership: GolfCamSystemMembership,
    deviceId: String,
    returnDestination: CameraManagementReturnDestination
): ManagedCameraNavigation {
    require(managedSavedCamera(membership, deviceId) != null) {
        "The selected GolfCam is not in the saved system."
    }
    return ManagedCameraNavigation(deviceId, returnDestination)
}

internal fun managedCameraRole(member: GolfCamSystemMember): CameraRole =
    requireNotNull(member.role) { "The selected GolfCam does not have an assigned role yet." }

internal fun developerToolsVisible(debugBuild: Boolean): Boolean = debugBuild

internal fun cameraOneResumeMessage(membership: GolfCamSystemMembership): String? =
    membership.camera1?.takeIf { membership.members.size == 1 }?.let {
        "Camera 1 already configured\n${it.deviceId}\n\nNow setting up Camera 2 of 2"
    }

private fun customerConnectionStatus(value: String): String = when {
    value.startsWith("Healthy") -> "Connected"
    value.startsWith("Checking") -> "Checking"
    else -> value
}
