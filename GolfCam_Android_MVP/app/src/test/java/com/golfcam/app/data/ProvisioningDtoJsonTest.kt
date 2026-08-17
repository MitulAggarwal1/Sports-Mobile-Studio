package com.golfcam.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProvisioningDtoJsonTest {
    @Test
    fun parsesStatusAndVisibleNetworks() {
        val status = golfCamMoshi.adapter(ProvisioningStatus::class.java).fromJson(
            """{"deviceId":"GC-A001","hardwareRevision":"prototype-pizero-w","role":null,"setupSsid":"GolfCam-Setup-A001","state":"setup","setupActive":true}"""
        )!!
        val networks = golfCamMoshi.adapter(ProvisioningNetworksResponse::class.java).fromJson(
            """{"scanMode":"pre_ap_cache","manualSsidSupported":true,"networks":[{"ssid":"Clubhouse","signal":82,"security":"WPA2","inUse":false}]}"""
        )!!

        assertEquals("GC-A001", status.deviceId)
        assertTrue(status.setupActive)
        assertEquals("setup", status.state)
        assertEquals("Clubhouse", networks.networks.single().ssid)
        assertEquals(82, networks.networks.single().signal)
        assertEquals("pre_ap_cache", networks.scanMode)
        assertTrue(networks.manualSsidSupported)
    }

    @Test
    fun responseDtoNeverContainsSubmittedPassword() {
        val requestJson = golfCamMoshi.adapter(ProvisionWifiRequest::class.java)
            .toJson(ProvisionWifiRequest("Home", "customer-secret"))
        val response = golfCamMoshi.adapter(ProvisionWifiResponse::class.java).fromJson(
            """{"accepted":true,"deviceId":"GC-A7F2","ssid":"Home","state":"credentials_received"}"""
        )!!
        val responseJson = golfCamMoshi.adapter(ProvisionWifiResponse::class.java).toJson(response)

        assertTrue(requestJson.contains("customer-secret"))
        assertFalse(responseJson.contains("customer-secret"))
        assertEquals("Home", response.ssid)
    }
}
