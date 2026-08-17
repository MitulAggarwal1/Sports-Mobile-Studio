package com.golfcam.app.data

import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** Redacting wrapper around either a debug password or domain-separated per-device keys. */
class SetupNetworkCredential private constructor(
    private val setupWifiPassword: String,
    private val maintenanceKey: ByteArray?
) {
    internal fun passphrase(): String = setupWifiPassword

    internal fun pairingProof(purpose: String, deviceId: String, nonce: String): String {
        val message = "golfcam:v1:$purpose:$deviceId:$nonce"
        val key = checkNotNull(maintenanceKey) {
            "Per-device pairing is required for maintenance authentication."
        }
        return hmacSha256(key, message.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    override fun toString(): String = "SetupNetworkCredential([REDACTED])"

    companion object {
        fun fromPairingSecret(value: String): SetupNetworkCredential {
            require(value.matches(Regex("[A-Za-z0-9_-]{32,63}"))) {
                "The GolfCam pairing code is invalid."
            }
            val keys = PairingKeyDerivation.derive(value)
            return SetupNetworkCredential(keys.setupWifiPassword, keys.maintenanceKey)
        }

        fun forDevelopmentBuild(enabled: Boolean, configuredValue: String): SetupNetworkCredential? {
            if (!enabled) return null
            require(configuredValue.length in 8..63) {
                "The development setup credential must contain 8 to 63 characters."
            }
            return SetupNetworkCredential(configuredValue, null)
        }
    }
}

internal class DerivedPairingKeys(
    val setupWifiPassword: String,
    val maintenanceKey: ByteArray
) {
    override fun toString(): String = "DerivedPairingKeys([REDACTED])"
}

internal object PairingKeyDerivation {
    private const val SETUP_WIFI_LABEL = "golfcam:v1:key:setup-wifi"
    private const val MAINTENANCE_LABEL = "golfcam:v1:key:maintenance"

    fun derive(masterSecret: String): DerivedPairingKeys {
        val master = masterSecret.toByteArray(Charsets.UTF_8)
        val wifiKey = hmacSha256(master, SETUP_WIFI_LABEL.toByteArray(Charsets.UTF_8))
        val maintenanceKey = hmacSha256(
            master, MAINTENANCE_LABEL.toByteArray(Charsets.UTF_8)
        )
        return DerivedPairingKeys(
            Base64.getUrlEncoder().withoutPadding().encodeToString(wifiKey),
            maintenanceKey
        )
    }
}

private fun hmacSha256(key: ByteArray, message: ByteArray): ByteArray {
    val mac = Mac.getInstance("HmacSHA256")
    mac.init(SecretKeySpec(key, "HmacSHA256"))
    return mac.doFinal(message)
}
