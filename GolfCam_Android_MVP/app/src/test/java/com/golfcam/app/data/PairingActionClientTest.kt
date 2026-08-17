package com.golfcam.app.data

import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PairingActionClientTest {
    @Test
    fun authenticatedEnterSetupUsesHmacProofAndNeverSendsRawSecret() = runTest {
        val server = MockWebServer()
        server.enqueue(MockResponse().setBody(
            """{"version":1,"deviceId":"GC-A001","purpose":"enter-setup","nonce":"nonce-1","expiresAt":9999999999}"""
        ))
        server.enqueue(MockResponse().setResponseCode(202).setBody(
            """{"accepted":true,"deviceId":"GC-A001","action":"enter-setup","state":"transitioning_to_setup"}"""
        ))
        server.start()
        val secret = "abcdefghijklmnopqrstuvwxyzABCDEF"
        val logger = RecordingLogger()
        try {
            val result = PairingActionClient(logger = logger).request(
                server.url("/").toString(),
                "enter-setup",
                "GC-A001",
                SetupNetworkCredential.fromPairingSecret(secret)
            )
            assertTrue(result.accepted)
            assertEquals("/provision/challenge?purpose=enter-setup", server.takeRequest().path)
            val action = server.takeRequest()
            assertEquals("/provision/enter-setup", action.path)
            val body = action.body.readUtf8()
            assertFalse(body.contains(secret))
            assertTrue(body.contains("d285464420d128d933bda6bf2426f049f26471920a242d8bfa75cea3c1607e26"))
            assertFalse(body.contains("3a8479231c4811ea489f86a191e5861ebe39242e30705b738608aeea11e7b7f8"))
            assertFalse(logger.messages.joinToString().contains(secret))
            assertFalse(logger.messages.joinToString().contains("C1CS5TZSk1NB8usq6j9SNgjxoqMKg7H0qJ4DLVOS_7M"))
            assertFalse(logger.messages.joinToString().contains("d285464420d128d933bda6bf2426f049f26471920a242d8bfa75cea3c1607e26"))
        } finally {
            server.shutdown()
        }
    }

    private class RecordingLogger : CameraLogger {
        val messages = mutableListOf<String>()
        override fun debug(message: String) { messages += message }
        override fun error(message: String, error: Throwable) { messages += message }
    }
}
