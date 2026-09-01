package com.golfcam.app.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SwingTrimPlannerTest {
    private val candidate = SwingCandidate(1.93, 3.93, 2.93, 0.65)
    private val planner = TwoCameraSwingTrimPlanner()

    @Test
    fun identicalRecordingStartsProduceIdenticalLocalWindows() {
        val plan = planner.plan(candidate, face(1004.0), dtl(1004.0))

        assertEquals(1.43, plan.faceOnTrim.localStartSeconds, 1e-9)
        assertEquals(4.73, plan.faceOnTrim.localEndSeconds, 1e-9)
        assertEquals(plan.faceOnTrim.localStartSeconds, plan.dtlTrim.localStartSeconds, 0.0)
        assertEquals(plan.faceOnTrim.localEndSeconds, plan.dtlTrim.localEndSeconds, 0.0)
    }

    @Test
    fun faceOnStartingLaterMovesDtlWindowLaterByStartOffset() {
        val plan = planner.plan(candidate, face(1004.3468504), dtl(1004.3387105))

        assertEquals(1.43, plan.faceOnTrim.localStartSeconds, 1e-9)
        assertEquals(1.4381399, plan.dtlTrim.localStartSeconds, 1e-7)
        assertEquals(0.0081399, plan.synchronizationOffsetSeconds, 1e-7)
    }

    @Test
    fun dtlStartingLaterMovesDtlWindowEarlierByStartOffset() {
        val plan = planner.plan(candidate, face(1004.3387105), dtl(1004.3468504))

        assertEquals(1.43, plan.faceOnTrim.localStartSeconds, 1e-9)
        assertEquals(1.4218601, plan.dtlTrim.localStartSeconds, 1e-7)
        assertEquals(-0.0081399, plan.synchronizationOffsetSeconds, 1e-7)
    }

    @Test
    fun canonicalAbsoluteWindowIncludesMarginsWithoutChangingCandidate() {
        val plan = planner.plan(candidate, face(1004.3468504), dtl(1004.3387105))

        assertEquals(1005.7768504, plan.canonicalWindow.absoluteStartSeconds, 1e-7)
        assertEquals(1009.0768504, plan.canonicalWindow.absoluteEndSeconds, 1e-7)
        assertEquals(0.5, plan.canonicalWindow.preRollSeconds, 0.0)
        assertEquals(0.8, plan.canonicalWindow.postRollSeconds, 0.0)
        assertEquals(candidate, plan.canonicalWindow.candidate)
    }

    @Test
    fun windowsClampAtBeginningAndEndOfEachVideo() {
        val edgeCandidate = SwingCandidate(0.1, 9.8, 2.0, 0.5)
        val plan = planner.plan(edgeCandidate, face(100.0, 10.0), dtl(100.2, 9.7))

        assertEquals(0.0, plan.faceOnTrim.localStartSeconds, 0.0)
        assertEquals(10.0, plan.faceOnTrim.localEndSeconds, 0.0)
        assertTrue(plan.faceOnTrim.clampedAtStart)
        assertTrue(plan.faceOnTrim.clampedAtEnd)
        assertEquals(0.0, plan.dtlTrim.localStartSeconds, 0.0)
        assertEquals(9.7, plan.dtlTrim.localEndSeconds, 0.0)
        assertTrue(plan.dtlTrim.clampedAtStart)
        assertTrue(plan.dtlTrim.clampedAtEnd)
    }

    @Test
    fun missingRecordingStartedAtFailsClearly() {
        val error = assertThrows(SwingTrimPlanningException::class.java) {
            planner.plan(candidate, face(null), dtl(1004.0))
        }

        assertTrue(error.message.orEmpty().contains("Face-On recordingStartedAt is missing"))
    }

    @Test
    fun trimPlanCalculationIsDeterministic() {
        val first = planner.plan(candidate, face(1004.3468504), dtl(1004.3387105))
        val second = planner.plan(candidate, face(1004.3468504), dtl(1004.3387105))

        assertEquals(first, second)
        assertFalse(first.faceOnTrim.clampedAtStart)
    }

    @Test
    fun requestedStartAfterLongGopRejectsBeginningAndAcceptsNextFrame() {
        assertFalse(isFrameAccurateStart(7.33, 0.0, 30.0))
        assertTrue(isFrameAccurateStart(7.33, 7.333333, 30.0))
        assertFalse(isFrameAccurateStart(7.33, 7.37, 30.0))
    }

    @Test
    fun actualCameraStartsRemainCanonicallyAlignedWithinOneFrame() {
        val plan = planner.plan(candidate, face(1004.3468504), dtl(1004.3387105))
        val result = TwoCameraTrimResult(
            plan = plan,
            selectedCandidate = candidate,
            faceOnOutput = trimmed(plan.faceOnTrim, 0.004),
            dtlOutput = trimmed(plan.dtlTrim, 0.006),
            processingDurationSeconds = 1.0
        )

        assertEquals(0.0, result.requestedAbsoluteStartDifferenceSeconds, 1e-9)
        assertEquals(-0.002, result.actualAbsoluteStartDifferenceSeconds, 1e-7)
        assertTrue(isFrameAccurateStart(0.0, result.actualAbsoluteStartDifferenceSeconds, 30.0))
    }

    private fun face(start: Double?, duration: Double = 9.596) =
        CameraRecordingTiming(CameraRole.FACE, start, duration)

    private fun dtl(start: Double?, duration: Double = 9.596) =
        CameraRecordingTiming(CameraRole.DTL, start, duration)

    private fun trimmed(window: CameraTrimWindow, frameOffset: Double) = TrimmedCameraVideo(
        camera = window.camera,
        outputPath = "${window.camera.name}.mp4",
        requestedLocalStartSeconds = window.localStartSeconds,
        requestedLocalEndSeconds = window.localEndSeconds,
        actualLocalStartSeconds = window.localStartSeconds + frameOffset,
        actualLocalEndSeconds = window.localEndSeconds + frameOffset,
        outputDurationSeconds = window.durationSeconds,
        trimBackend = TrimBackend.FRAME_ACCURATE,
        precedingKeyframeStartSeconds = 0.0
    )
}
