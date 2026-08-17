package com.golfcam.app.data

import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class RestDiscoveryRecoveryTest {
    private lateinit var server: MockWebServer

    @Before
    fun startServer() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun stopServer() {
        server.shutdown()
    }

    @Test
    fun `stale camera resource busy is reset and status is checked again`() = runTest {
        server.enqueue(json(200, identityJson))
        server.enqueue(json(200, healthJson))
        server.enqueue(
            json(
                200,
                """{"role":"face","state":"error","ready":false,"error":"Device or resource busy"}"""
            )
        )
        server.enqueue(MockResponse().setResponseCode(200))
        server.enqueue(
            json(
                200,
                """{"role":"face","state":"ready","ready":true,"latestAvailable":true}"""
            )
        )
        val probe = OkHttpRestDiscoveryProbe(OkHttpClient(), httpTimeoutMs = 2_000)

        val outcome = probe.checkKnownUrl(server.url("/").toString())

        assertTrue(outcome.camera?.ready == true)
        val identity = server.takeRequest()
        assertEquals("GET", identity.method)
        assertEquals("/device", identity.path)
        assertEquals("GET", server.takeRequest().method)
        assertEquals("GET", server.takeRequest().method)
        val reset = server.takeRequest()
        assertEquals("POST", reset.method)
        assertEquals("/reset", reset.path)
        assertEquals("GET", server.takeRequest().method)
    }

    @Test
    fun `unrelated camera error is not automatically reset`() = runTest {
        server.enqueue(json(200, identityJson))
        server.enqueue(json(200, healthJson))
        server.enqueue(
            json(
                200,
                """{"role":"face","state":"error","ready":false,"error":"sensor disconnected"}"""
            )
        )
        val probe = OkHttpRestDiscoveryProbe(OkHttpClient())

        val outcome = probe.checkKnownUrl(server.url("/").toString())

        assertTrue(outcome.camera?.ready == false)
        assertEquals(3, server.requestCount)
    }

    private fun json(code: Int, body: String) = MockResponse()
        .setResponseCode(code)
        .setHeader("Content-Type", "application/json")
        .setBody(body)

    private companion object {
        const val healthJson =
            """{"apiVersion":"1.0","hostname":"golfcam1","ok":true,"role":"face"}"""
        const val identityJson =
            """{"deviceId":"GC-T001","hardwareRevision":"test","role":"face","setupSsid":"GolfCam-Setup-T001"}"""
    }
}
