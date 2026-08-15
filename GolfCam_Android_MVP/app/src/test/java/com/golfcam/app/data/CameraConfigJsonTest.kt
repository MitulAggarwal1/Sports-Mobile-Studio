package com.golfcam.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraConfigJsonTest {
    private val adapter = golfCamMoshi.adapter(CameraConfig::class.java)

    @Test
    fun parsesGetConfigResponse() {
        val config = adapter.fromJson(CONFIG_JSON)!!

        assertEquals(1280, config.recording.width)
        assertEquals(720, config.recording.height)
        assertEquals(30, config.recording.fps)
        assertEquals(12_000_000L, config.recording.bitrate)
        assertEquals("2304:1296:10", config.recording.sensorMode)
        assertNull(config.recording.shutterUs)
        assertEquals("cdn_off", config.recording.denoise)
        assertEquals("auto", config.recording.autofocusMode)
        assertEquals(100_000L, config.recording.minimumValidFileSize)
    }

    @Test
    fun putSerializationContainsCompleteConfiguration() {
        val parsed = adapter.fromJson(CONFIG_JSON)!!

        val serialized = adapter.serializeNulls().toJson(parsed)

        listOf(
            "width",
            "height",
            "fps",
            "bitrate",
            "sensorMode",
            "shutterUs",
            "denoise",
            "autofocusMode",
            "minimumValidFileSize"
        ).forEach { field -> assertTrue(serialized.contains("\"$field\"")) }
        assertEquals(parsed, adapter.fromJson(serialized))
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
