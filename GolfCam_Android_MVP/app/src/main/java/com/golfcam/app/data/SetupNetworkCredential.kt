package com.golfcam.app.data

/**
 * Temporary wrapper for the shared development setup credential.
 * Production pairing must construct a credential from a per-device QR/pairing secret instead.
 */
class SetupNetworkCredential private constructor(private val value: String) {
    internal fun passphrase(): String = value

    override fun toString(): String = "SetupNetworkCredential([REDACTED])"

    companion object {
        fun forDevelopmentBuild(enabled: Boolean, configuredValue: String): SetupNetworkCredential? {
            if (!enabled) return null
            require(configuredValue.length in 8..63) {
                "The development setup credential must contain 8 to 63 characters."
            }
            return SetupNetworkCredential(configuredValue)
        }
    }
}
