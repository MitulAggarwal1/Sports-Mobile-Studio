package com.golfcam.app.ui.screens

import com.golfcam.app.domain.SwingCandidate
import com.golfcam.app.domain.SwingDetectionResult
import com.golfcam.app.domain.CameraRecordingTiming
import com.golfcam.app.domain.CameraRole
import com.golfcam.app.domain.TrimmedCameraVideo
import com.golfcam.app.domain.TrimBackend
import com.golfcam.app.domain.TwoCameraSwingTrimPlanner
import com.golfcam.app.domain.TwoCameraTrimResult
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

    @Test
    fun debugTrimPlanFormatsCanonicalAndCameraLocalWindows() {
        val plan = TwoCameraSwingTrimPlanner().plan(
            result.candidates.single(),
            CameraRecordingTiming(CameraRole.FACE, 1004.3468504, 9.596),
            CameraRecordingTiming(CameraRole.DTL, 1004.3387105, 9.596)
        )

        val presentation = formatSwingTrimPlan(plan)

        assertEquals("1.300\u20134.800 s", presentation.faceOnWindow)
        assertEquals("1.308\u20134.808 s", presentation.dtlWindow)
        assertEquals("+0.008140 s", presentation.synchronizationOffset)
    }

    @Test
    fun debugTrimResultShowsOutputsDurationsAndActualSyncDifference() {
        val plan = TwoCameraSwingTrimPlanner().plan(
            result.candidates.single(),
            CameraRecordingTiming(CameraRole.FACE, 1004.3468504, 9.596),
            CameraRecordingTiming(CameraRole.DTL, 1004.3387105, 9.596)
        )
        val trimResult = TwoCameraTrimResult(
            plan,
            result.candidates.single(),
            TrimmedCameraVideo(
                CameraRole.FACE, "/processed/face.mp4", 1.3, 4.8, 1.31, 4.81, 3.5,
                TrimBackend.FRAME_ACCURATE, 0.0
            ),
            TrimmedCameraVideo(
                CameraRole.DTL, "/processed/dtl.mp4", 1.308, 4.808, 1.318, 4.818, 3.5,
                TrimBackend.FRAME_ACCURATE, 0.0
            ),
            0.42
        )

        val presentation = formatSwingTrimResult(trimResult)

        assertEquals("face.mp4", presentation.faceOnOutput)
        assertEquals("dtl.mp4", presentation.dtlOutput)
        assertEquals("3.500 s", presentation.faceOnDuration)
        assertEquals("0.420 s", presentation.processingDuration)
        assertEquals("FRAME_ACCURATE", presentation.backend)
        assertEquals("1.300\u20134.800 s", presentation.requestedFaceOnWindow)
        assertEquals("1.310\u20134.810 s", presentation.actualFaceOnWindow)
        assertTrue(presentation.faceOnKeyframeDiagnostic.contains("preceding keyframe 0.000 s"))
        assertTrue(presentation.actualStartDifference.endsWith(" s"))
    }
}
