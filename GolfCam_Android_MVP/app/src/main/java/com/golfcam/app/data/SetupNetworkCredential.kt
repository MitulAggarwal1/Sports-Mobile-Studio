package com.golfcam.app.data

/**
 * Temporary wrapper for the shared development setup credential.
 * Production pairing must construct a credential from a per-device QR/pairing secret instead.
 */
class SetupNetworkCredential private constructor(private val value: String) {
    internal fun passphrase(): String = value

    internal fun pairingProof(purpose: String, deviceId: String, nonce: String): String {
        val message = "golfcam:v1:$purpose:$deviceId:$nonce"
        val mac = javax.crypto.Mac.getInstance("HmacSHA256")
        mac.init(javax.crypto.spec.SecretKeySpec(value.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        return mac.doFinal(message.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    override fun toString(): String = "SetupNetworkCredential([REDACTED])"

    companion object {
        fun fromPairingSecret(value: String): SetupNetworkCredential {
            require(value.matches(Regex("[A-Za-z0-9_-]{32,63}"))) {
                "The GolfCam pairing code is invalid."
            }
            return SetupNetworkCredential(value)
        }

        fun forDevelopmentBuild(enabled: Boolean, configuredValue: String): SetupNetworkCredential? {
            if (!enabled) return null
            require(configuredValue.length in 8..63) {
                "The development setup credential must contain 8 to 63 characters."
            }
            return SetupNetworkCredential(configuredValue)
        }
    }
}
