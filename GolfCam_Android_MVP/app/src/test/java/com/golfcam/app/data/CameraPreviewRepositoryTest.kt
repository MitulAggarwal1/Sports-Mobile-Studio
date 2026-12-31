package com.golfcam.app.data

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayInputStream

class CameraPreviewRepositoryTest {
    @Test
    fun `control URL converts IP to RTSP preview URL`() {
        assertEquals(
            "rtsp://192.168.1.21:8554/preview",
            controlUrlToRtspPreviewUrl("http://192.168.1.21:8080")
        )
    }

    @Test
    fun `conversion preserves hostname`() {
        assertEquals(
            "rtsp://golfcam1.local:8554/preview",
            controlUrlToRtspPreviewUrl("http://golfcam1.local:8080/")
        )
    }

    @Test
    fun `conversion replaces port path query and fragment`() {
        assertEquals(
            "rtsp://10.42.0.8:8554/preview",
            controlUrlToRtspPreviewUrl("https://10.42.0.8:8080/old/path?token=secret#section")
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun `conversion rejects non HTTP control URL`() {
        controlUrlToRtspPreviewUrl("ssh://192.168.1.21:22")
    }

    @Test
    fun `MediaMTX blank SDP session name is normalized without changing length`() {
        val original = "RTSP/1.0 200 OK\r\nContent-Length: 20\r\n\r\nv=0\r\ns= \r\nt=0 0\r\n"
            .toByteArray()

        val normalized = MediaMtxSdpInputStream(ByteArrayInputStream(original)).readBytes()

        assertEquals(original.size, normalized.size)
        assertEquals(
            String(original).replace("s= \r\n", "s=x\r\n"),
            String(normalized)
        )
    }

    @Test
    fun `SDP normalization occurs only once and leaves later RTP-like bytes untouched`() {
        val original = "s= \r\nvideo\u0000s= \r\n".toByteArray()

        val normalized = MediaMtxSdpInputStream(ByteArrayInputStream(original)).readBytes()

        assertEquals("s=x\r\nvideo\u0000s= \r\n", String(normalized))
    }
}
