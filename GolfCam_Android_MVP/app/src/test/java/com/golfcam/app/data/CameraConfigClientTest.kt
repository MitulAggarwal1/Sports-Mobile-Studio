package com.golfcam.app.data

import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraConfigClientTest {
    @Test
    fun getConfigUsesCameraEndpointAndParsesResponse() = runTest {
        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(200).setBody(CONFIG_JSON))
        server.start()
        try {
            val client = RetrofitCameraClientFactory().create(server.url("/").toString())

            val result = client.config()

            val request = server.takeRequest()
            assertEquals("GET", request.method)
            assertEquals("/config", request.path)
            assertTrue(result.successful)
            assertEquals(12_000_000L, result.body?.recording?.bitrate)
            assertNull(result.body?.recording?.shutterUs)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun putConfigSendsEveryFieldIncludingNullShutter() = runTest {
        val server = MockWebServer()
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"updated":true,"config":$CONFIG_JSON}"""
            )
        )
        server.start()
        try {
            val client = RetrofitCameraClientFactory().create(server.url("/").toString())
            val config = golfCamMoshi.adapter(CameraConfig::class.java)
                .fromJson(CONFIG_JSON)!!

            val result = client.updateConfig(config)

            val request = server.takeRequest()
            val requestJson = request.body.readUtf8()
            assertEquals("PUT", request.method)
            assertEquals("/config", request.path)
            assertTrue(result.successful)
            assertTrue(requestJson.contains("\"shutterUs\":null"))
            assertTrue(requestJson.contains("\"denoise\":\"cdn_off\""))
            assertTrue(requestJson.contains("\"minimumValidFileSize\":100000"))
        } finally {
            server.shutdown()
        }
    }

    companion object {
        private const val CONFIG_JSON = """
            {
              "recording": {
                "width": 1280,
                "height": 720,
                "fps": 30,
                "bitrate": 12000000,
                "sensorMode": "2304:1296:10",
                "shutterUs": null,
                "denoise": "cdn_off",
                "autofocusMode": "auto",
                "minimumValidFileSize": 100000
              }
            }
        """
    }
}
