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
