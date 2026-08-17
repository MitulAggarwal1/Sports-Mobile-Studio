package com.golfcam.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PairingQrTest {
    private val secret = "abcdefghijklmnopqrstuvwxyzABCDEF"
    private val valid = "golfcam://pair?v=1&product=GolfCam&id=GC-A001&ssid=GolfCam-Setup-A001&secret=$secret"

    @Test
    fun validQrParsesWithoutExposingSecretInStringRepresentations() {
        val pairing = GolfCamPairingQr.parse(valid)
        assertEquals(1, pairing.version)
        assertEquals("GC-A001", pairing.deviceId)
        assertEquals("GolfCam-Setup-A001", pairing.setupSsid)
        assertFalse(pairing.toString().contains(secret))
        assertFalse(pairing.credential.toString().contains(secret))
        assertEquals(
            "C1CS5TZSk1NB8usq6j9SNgjxoqMKg7H0qJ4DLVOS_7M",
            pairing.credential.passphrase()
        )
        assertFalse(pairing.credential.passphrase().contains(secret))
    }

    @Test
    fun domainSeparatedKeysMatchPiVectorsAndMeetWpa2Requirements() {
        val first = PairingKeyDerivation.derive(secret)
        val second = PairingKeyDerivation.derive(secret)
        val maintenanceHex = first.maintenanceKey.toHex()

        assertEquals(first.setupWifiPassword, second.setupWifiPassword)
        assertTrue(first.maintenanceKey.contentEquals(second.maintenanceKey))
        assertEquals("C1CS5TZSk1NB8usq6j9SNgjxoqMKg7H0qJ4DLVOS_7M", first.setupWifiPassword)
        assertEquals(
            "dcbbdf29405e66beb8e5b18cd1920c21a6798e0aad2b2de8be171e4b6b7c6e33",
            maintenanceHex
        )
        assertFalse(
            java.util.Base64.getUrlDecoder().decode(first.setupWifiPassword)
                .contentEquals(first.maintenanceKey)
        )
        assertTrue(first.setupWifiPassword.length in 8..63)
        assertTrue(first.setupWifiPassword.all { it.code in 32..126 })
        assertTrue(first.setupWifiPassword.matches(Regex("[A-Za-z0-9_-]+")))
        assertFalse(first.toString().contains(secret))
    }

    @Test
    fun malformedWrongProductAndUnsupportedVersionAreRejectedWithoutSecret() {
        val failures = listOf(
            "not a URI",
            valid.replace("product=GolfCam", "product=Other"),
            valid.replace("v=1", "v=2")
        ).map { raw -> runCatching { GolfCamPairingQr.parse(raw) }.exceptionOrNull()!! }
        assertTrue(failures.all { it is IllegalArgumentException })
        assertTrue(failures.any { it.message.orEmpty().contains("version") })
        assertTrue(failures.none { it.message.orEmpty().contains(secret) })
    }

    @Test
    fun deviceAndSsidMustDescribeTheSamePhysicalCamera() {
        val mismatch = valid.replace("GolfCam-Setup-A001", "GolfCam-Setup-A002")
        val error = runCatching { GolfCamPairingQr.parse(mismatch) }.exceptionOrNull()!!
        assertFalse(error.message.orEmpty().contains(secret))
    }
}

private fun ByteArray.toHex() = joinToString("") { "%02x".format(it.toInt() and 0xff) }
