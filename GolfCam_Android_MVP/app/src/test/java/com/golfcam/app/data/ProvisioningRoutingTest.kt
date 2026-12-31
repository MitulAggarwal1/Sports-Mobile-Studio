package com.golfcam.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class ProvisioningRoutingTest {
    @Test
    fun provisioningAlwaysUsesSetupNetworkAddressAndPort() {
        assertEquals(
            "http://192.168.4.1:8090/provision/status",
            provisioningRequestUrl("/provision/status")
        )
        assertEquals(
            "http://192.168.4.1:8090/provision/networks",
            provisioningRequestUrl("/provision/networks")
        )
        assertEquals(
            "http://192.168.4.1:8090/provision/wifi",
            provisioningRequestUrl("/provision/wifi")
        )
        assertFalse(provisioningRequestUrl("/provision/status").contains("192.168.1.21"))
    }
}
