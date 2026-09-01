package com.golfcam.app.ui.screens

import com.golfcam.app.domain.SwingCandidate
import com.golfcam.app.domain.SwingDetectionResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SwingDetectionBenchmarkStateTest {
    private val result = SwingDetectionResult(
        candidates = listOf(SwingCandidate(1.8, 4.0, 2.9, 0.72)),
        sourceDurationSeconds = 9.596,
        analysisDurationSeconds = 1.42,
        backend = "android-mediacodec",
        framesAnalyzed = 96,
        sourceVideoId = "capture-1"
    )

    @Test
    fun debugBenchmarkStateFormatsResultForDisplay() {
        val presentation = formatSwingDetectionBenchmark(result)

        assertEquals("android-mediacodec", presentation.backend)
        assertEquals("9.596 s", presentation.videoDuration)
        assertEquals("1.420 s", presentation.analysisDuration)
        assertEquals("0.15×", presentation.processingRatio)
        assertEquals("96", presentation.framesAnalyzed)
        assertEquals("1.80–4.00 s · peak 2.90 s · score 0.72", presentation.candidates.single())
    }

    @Test
    fun benchmarkLogContainsMetricsButNoVideoPathOrContents() {
        val log = swingDetectionBenchmarkLog(result)

        assertTrue(log.contains("source_seconds=9.596"))
        assertTrue(log.contains("analysis_seconds=1.420"))
        assertTrue(log.contains("frames=96"))
        assertTrue(log.contains("candidates=[1.800-4.000]"))
        assertFalse(log.contains("capture-1"))
        assertFalse(log.contains(".mp4"))
    }
}
