package com.golfcam.app.data

import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceIdentityClientTest {
    @Test
    fun identityAndRoleUpdateUseCanonicalDeviceEndpoints() = runTest {
        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(200).setBody(IDENTITY_JSON))
        server.enqueue(
            MockResponse().setResponseCode(200)
                .setBody("""{"updated":true,"device":$IDENTITY_FACE_JSON}""")
        )
        server.start()
        try {
            val client = RetrofitCameraClientFactory().create(server.url("/").toString())

            val identity = client.device()
            val update = client.updateRole("face")

            assertEquals("GC-X101", identity.body?.deviceId)
            assertEquals("GET", server.takeRequest().method)
            val request = server.takeRequest()
            assertEquals("PUT", request.method)
            assertEquals("/device/role", request.path)
            assertEquals("{\"role\":\"face\"}", request.body.readUtf8())
            assertTrue(update.successful)
            assertTrue(update.body?.updated == true)
            assertEquals("face", update.body?.device?.role)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun rejectedRoleUpdateRemainsAnApiFailure() = runTest {
        val server = MockWebServer()
        server.enqueue(
            MockResponse().setResponseCode(409)
                .setBody("""{"updated":false,"message":"camera busy"}""")
        )
        server.start()
        try {
            val result = RetrofitCameraClientFactory()
                .create(server.url("/").toString()).updateRole("dtl")

            assertFalse(result.successful)
            assertEquals(409, result.code)
        } finally {
            server.shutdown()
        }
    }

    private companion object {
        const val IDENTITY_JSON =
            """{"deviceId":"GC-X101","hardwareRevision":"test","role":null,"setupSsid":"GolfCam-Setup-X101"}"""
        const val IDENTITY_FACE_JSON =
            """{"deviceId":"GC-X101","hardwareRevision":"test","role":"face","setupSsid":"GolfCam-Setup-X101"}"""
    }
}
