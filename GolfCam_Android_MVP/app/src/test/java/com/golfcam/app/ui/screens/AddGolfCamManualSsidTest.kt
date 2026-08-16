package com.golfcam.app.ui.screens

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class AddGolfCamManualSsidTest {
    @Test
    fun manualWpa2SsidCanBeUsedWhenCachedScanIsEmpty() {
        val network = manualProvisioningNetwork("  Hidden Clubhouse  ", open = false)
        assertEquals("Hidden Clubhouse", network.ssid)
        assertEquals("WPA2", network.security)
        assertEquals(0, network.signal)
    }

    @Test
    fun manualOpenNetworkDoesNotRequestAPassword() {
        assertEquals("Open", manualProvisioningNetwork("Guest", open = true).security)
    }

    @Test
    fun manualSsidUsesWifiByteLimit() {
        assertThrows(IllegalArgumentException::class.java) {
            manualProvisioningNetwork("x".repeat(33), open = false)
        }
    }
}
