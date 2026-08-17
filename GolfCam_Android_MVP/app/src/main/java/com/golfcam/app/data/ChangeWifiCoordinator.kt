package com.golfcam.app.data

import com.golfcam.app.data.settings.GolfCamSystemMember

enum class ChangeWifiRoute {
    AUTHENTICATED_TRANSITION,
    ALREADY_IN_SETUP
}

sealed interface ChangeWifiPreparation {
    data class Ready(val route: ChangeWifiRoute) : ChangeWifiPreparation
    data class Waiting(val message: String) : ChangeWifiPreparation
}

class ChangeWifiCoordinator(
    private val pairingActions: PairingActionGateway,
    private val setupWifiConnector: SetupWifiConnector
) {
    suspend fun prepare(
        member: GolfCamSystemMember,
        rawPairingCode: String
    ): ChangeWifiPreparation {
        val pairing = GolfCamPairingQr.parse(rawPairingCode)
        check(member.deviceId == pairing.deviceId) {
            "The scanned QR does not belong to the selected system camera."
        }

        val challenge = try {
            pairingActions.challenge(member.baseUrl, ENTER_SETUP)
        } catch (_: PairingEndpointUnavailableException) {
            val visibleSetupSsids = runCatching { setupWifiConnector.setupSsids() }.getOrDefault(emptyList())
            return if (pairing.setupSsid in visibleSetupSsids) {
                ChangeWifiPreparation.Ready(ChangeWifiRoute.ALREADY_IN_SETUP)
            } else {
                ChangeWifiPreparation.Waiting(
                    "GolfCam isn't reachable yet. Make sure the camera is powered on and wait for " +
                        "${pairing.setupSsid} to appear. Scan the QR again to retry."
                )
            }
        }

        check(
            challenge.version == 1 &&
                challenge.purpose == ENTER_SETUP &&
                challenge.deviceId == pairing.deviceId
        ) {
            "The reachable camera does not match the scanned GolfCam."
        }
        val response = pairingActions.submit(
            member.baseUrl,
            ENTER_SETUP,
            pairing.deviceId,
            pairing.credential,
            challenge
        )
        check(response.accepted) { response.message ?: "The camera rejected Change Wi-Fi." }
        return ChangeWifiPreparation.Ready(ChangeWifiRoute.AUTHENTICATED_TRANSITION)
    }

    private companion object {
        const val ENTER_SETUP = "enter-setup"
    }
}
