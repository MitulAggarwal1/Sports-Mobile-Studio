package com.golfcam.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HealthResponseJsonTest {
    private val adapter = golfCamMoshi.adapter(HealthResponse::class.java)

    @Test
    fun parsesActualFaceCameraHealthJson() {
        val response = adapter.fromJson(
            """{"apiVersion":"1.0","hostname":"golfcam1","ok":true,"role":"face"}"""
        )!!

        assertEquals("1.0", response.apiVersion)
        assertEquals("golfcam1", response.hostname)
        assertTrue(response.ok)
        assertEquals("face", response.role)
    }

    @Test
    fun parsesActualDtlCameraHealthJson() {
        val response = adapter.fromJson(
            """{"apiVersion":"1.0","hostname":"golfcam2","ok":true,"role":"dtl"}"""
        )!!

        assertEquals("1.0", response.apiVersion)
        assertEquals("golfcam2", response.hostname)
        assertTrue(response.ok)
        assertEquals("dtl", response.role)
    }
}
