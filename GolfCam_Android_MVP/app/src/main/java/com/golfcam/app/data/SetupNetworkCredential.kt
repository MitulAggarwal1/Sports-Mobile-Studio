package com.golfcam.app.data

/** Redacting wrapper around the per-camera setup credential. */
class SetupNetworkCredential private constructor(
    private val setupWifiPassword: String
) {
    internal fun passphrase(): String = setupWifiPassword

    override fun toString(): String = "SetupNetworkCredential([REDACTED])"

    companion object {
        fun isValid(value: String): Boolean = value.length in 8..63 && value.all { it.code in 32..126 }

        fun fromConfiguredValue(configuredValue: String): SetupNetworkCredential {
            require(isValid(configuredValue)) {
                "The camera setup credential must contain 8 to 63 printable ASCII characters."
            }
            return SetupNetworkCredential(configuredValue)
        }
    }
}
