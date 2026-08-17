package com.golfcam.app.data

/** Redacting wrapper around the shared prototype setup credential. */
class SetupNetworkCredential private constructor(
    private val setupWifiPassword: String
) {
    internal fun passphrase(): String = setupWifiPassword

    override fun toString(): String = "SetupNetworkCredential([REDACTED])"

    companion object {
        fun fromConfiguredValue(configuredValue: String): SetupNetworkCredential {
            require(configuredValue.length in 8..63) {
                "The development setup credential must contain 8 to 63 characters."
            }
            return SetupNetworkCredential(configuredValue)
        }
    }
}
