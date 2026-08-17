package com.golfcam.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class SetupCredentialDiagnosticTest {
    @Test
    fun fingerprintLogContainsOnlySsidLengthAndSha256() {
        val passphrase = "public-test-fixture-only-xxxxxxxxxxxxxxxxxx"

        val message = setupCredentialFingerprintLog("GolfCam-Setup-A001", passphrase)

        assertEquals(
            "GolfCam setup credential: ssid=GolfCam-Setup-A001 length=43 " +
                "sha256=e75833ddf83d2b89d119482290bd1696ca226cce3d6e2b15277d8878573964a2",
            message
        )
        assertFalse(message.contains(passphrase))
    }
}
