package com.golfcam.app.data

import com.golfcam.app.data.settings.GolfCamSystemMember

enum class ChangeWifiRoute {
    AUTHENTICATED_TRANSITION,
    ALREADY_IN_SETUP
}

sealed interface ChangeWifiPreparation {
    data class Ready(val route: ChangeWifiRoute) : ChangeWifiPreparation
    data class PairingRequired(val message: String) : ChangeWifiPreparation
    data class Waiting(val message: String) : ChangeWifiPreparation
}

class ChangeWifiCoordinator(
    private val pairingActions: PairingActionGateway,
    private val setupWifiConnector: SetupWifiConnector,
    private val logger: CameraLogger = GolfCamLogger
) {
    suspend fun prepare(
        member: GolfCamSystemMember,
        rawPairingCode: String? = null,
        automaticSetupCredentialAvailable: Boolean = false
    ): ChangeWifiPreparation {
        val expectedSetupSsid = setupSsidForDeviceId(member.deviceId)
        val pairing = rawPairingCode?.let(GolfCamPairingQr::parse)
        logger.debug(
            "Change Wi-Fi preparing: deviceId=${member.deviceId} setupSsid=$expectedSetupSsid"
        )
        if (pairing != null) {
            check(member.deviceId == pairing.deviceId && expectedSetupSsid == pairing.setupSsid) {
                "The scanned QR does not belong to the selected system camera."
            }
        }

        logger.debug("Change Wi-Fi checking setup SSIDs first")
        val visibleSetupSsids = runCatching { setupWifiConnector.setupSsids() }
            .getOrDefault(emptyList())
        logger.debug(
            "Change Wi-Fi visible setup SSIDs: " +
                visibleSetupSsids.filter { it.startsWith("GolfCam-Setup-") }
        )
        if (expectedSetupSsid in visibleSetupSsids) {
            return if (pairing != null || automaticSetupCredentialAvailable) {
                logger.debug("Change Wi-Fi route: ALREADY_IN_SETUP")
                ChangeWifiPreparation.Ready(ChangeWifiRoute.ALREADY_IN_SETUP)
            } else {
                logger.debug("Change Wi-Fi route: PAIRING_REQUIRED")
                ChangeWifiPreparation.PairingRequired(
                    "${member.deviceId} is in setup mode. Scan its QR to connect securely."
                )
            }
        }

        logger.debug("Change Wi-Fi setup SSID absent; checking normal endpoint")
        val challenge = try {
            pairingActions.challenge(member.baseUrl, ENTER_SETUP)
        } catch (_: PairingEndpointUnavailableException) {
            logger.debug("Change Wi-Fi route: WAITING")
            return ChangeWifiPreparation.Waiting(
                "GolfCam isn't reachable yet. Make sure the camera is powered on and wait for " +
                    "$expectedSetupSsid to appear, then retry."
            )
        }

        check(
            challenge.version == 1 &&
                challenge.purpose == ENTER_SETUP &&
                challenge.deviceId == member.deviceId
        ) {
            "The reachable camera does not match the scanned GolfCam."
        }
        if (pairing == null) {
            logger.debug("Change Wi-Fi route: PAIRING_REQUIRED")
            return ChangeWifiPreparation.PairingRequired(
                "Preparing ${member.deviceId} for Wi-Fi setup requires its QR."
            )
        }
        val response = pairingActions.submit(
            member.baseUrl,
            ENTER_SETUP,
            pairing.deviceId,
            pairing.credential,
            challenge
        )
        check(response.accepted) { response.message ?: "The camera rejected Change Wi-Fi." }
        logger.debug("Change Wi-Fi route: AUTHENTICATED_TRANSITION")
        return ChangeWifiPreparation.Ready(ChangeWifiRoute.AUTHENTICATED_TRANSITION)
    }

    private companion object {
        const val ENTER_SETUP = "enter-setup"
    }
}
