package com.golfcam.app.data.swing

import com.golfcam.app.domain.LocalVideo
import com.golfcam.app.domain.SwingDetectionEngine
import com.golfcam.app.domain.SwingDetectionException
import com.golfcam.app.domain.SwingDetectionResult
import java.io.File
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SwingDetectionEngineTest {
    @Test
    fun abstractionAcceptsReplaceableEngine() = runTest {
        val engine: SwingDetectionEngine = object : SwingDetectionEngine {
            override suspend fun analyze(video: LocalVideo) = SwingDetectionResult(
                    candidates = emptyList(),
                    sourceDurationSeconds = 3.0,
                    analysisDurationSeconds = 0.1,
                    backend = "fake",
                    framesAnalyzed = 30,
                    sourceVideoId = video.id
                )
        }

        assertEquals("fake", engine.analyze(LocalVideo("video-1", "unused")).backend)
    }

    @Test
    fun androidBackendMapsDecoderOutputToDomainResult() = runTest {
        val source = temporaryVideo()
        val frames = alternatingFrames()
        val decoder = AndroidVideoFrameDecoder { _, _ ->
            DecodedAnalysisVideo(frames, 3.0)
        }
        val parameters = SwingDetectorParameters(
            analysisWidth = 8,
            analysisFps = 10.0,
            blurRadius = 0,
            smoothingSeconds = 0.0,
            motionThreshold = 0.1,
            minimumRegionSeconds = 0.5
        )

        val result = AndroidSwingDetectionEngine(decoder, parameters).analyze(
            LocalVideo("capture-1", source.absolutePath, 1_000.123456, "GC-A001")
        )

        assertEquals(AndroidSwingDetectionEngine.BACKEND, result.backend)
        assertEquals(3.0, result.sourceDurationSeconds, 0.0)
        assertEquals(frames.size, result.framesAnalyzed)
        assertEquals("capture-1", result.sourceVideoId)
        assertEquals(1_000.123456, result.sourceRecordingStartedAtSeconds!!, 0.0)
        assertEquals("GC-A001", result.sourceCameraId)
        assertEquals(1, result.candidates.size)
        assertTrue(result.analysisDurationSeconds >= 0.0)
    }

    @Test
    fun malformedVideoFailureIsClean() = runTest {
        val source = temporaryVideo("not video".toByteArray())
        val decoder = AndroidVideoFrameDecoder { _, _ ->
            throw SwingDetectionException("Malformed or unsupported video")
        }
        val engine = AndroidSwingDetectionEngine(decoder)

        val error = runCatching {
            engine.analyze(LocalVideo("bad", source.absolutePath))
        }.exceptionOrNull()

        assertTrue(error is SwingDetectionException)
        assertTrue(error?.message.orEmpty().contains("Malformed"))
    }

    @Test
    fun sourceFileIsNeverModified() = runTest {
        val original = "fixed source bytes".toByteArray()
        val source = temporaryVideo(original)
        val modified = source.lastModified()
        val decoder = AndroidVideoFrameDecoder { _, _ ->
            DecodedAnalysisVideo(emptyList(), 1.0)
        }

        AndroidSwingDetectionEngine(decoder).analyze(LocalVideo("source", source.absolutePath))

        assertArrayEquals(original, source.readBytes())
        assertEquals(modified, source.lastModified())
    }

    private fun alternatingFrames(): List<LumaFrame> = (0 until 30).map { index ->
        val active = index in 10..20
        val value = if (active && index % 2 == 0) 255.toByte() else 0
        LumaFrame(index / 10.0, 8, 8, ByteArray(64) { value })
    }

    private fun temporaryVideo(bytes: ByteArray = byteArrayOf(0)): File =
        kotlin.io.path.createTempFile(suffix = ".mp4").toFile().apply {
            deleteOnExit()
            writeBytes(bytes)
        }
}
