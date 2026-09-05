package com.golfcam.app.data.swing

import com.golfcam.app.domain.CameraRecordingTiming
import com.golfcam.app.domain.CameraRole
import com.golfcam.app.domain.SwingCandidate
import com.golfcam.app.domain.TwoCameraSwingTrimPlanner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PostStopCandidateReviewTest {
    private val planner = TwoCameraSwingTrimPlanner()

    @Test
    fun canonicalPreviewMapsFaceCandidateOntoDtl() {
        val item = preview(candidate(2.0, 4.0), faceStartedAt = 100.0, dtlStartedAt = 99.75)

        assertEquals(1.5, item.faceOn.startSeconds, 1e-9)
        assertEquals(4.8, item.faceOn.endSeconds, 1e-9)
        assertEquals(1.75, item.dtl.startSeconds, 1e-9)
        assertEquals(5.05, item.dtl.endSeconds, 1e-9)
        assertEquals(101.5, item.canonicalStartSeconds, 1e-9)
        assertEquals(104.8, item.canonicalEndSeconds, 1e-9)
    }

    @Test
    fun navigationChangesStablePlayerBindingForSameCaptureAndSources() {
        val first = preview(candidate(2.0, 3.0), index = 0)
        val second = preview(candidate(6.0, 7.0), index = 1)
        val review = PostStopCandidateReview("capture", listOf(first, second))

        val next = review.next()
        val previous = next.previous()

        assertEquals(first.faceOn.path, second.faceOn.path)
        assertEquals(first.dtl.path, second.dtl.path)
        assertNotEquals(first.faceOn.startSeconds, second.faceOn.startSeconds, 0.0)
        assertNotEquals(review.current!!.stableId, next.current!!.stableId)
        assertEquals(second, next.current)
        assertEquals(first, previous.current)
        assertFalse(review.hasPrevious)
        assertTrue(review.hasNext)
    }

    @Test
    fun synchronizedPlaybackDetectsDriftOnCanonicalTimeline() {
        val item = preview(candidate(2.0, 4.0), faceStartedAt = 100.0, dtlStartedAt = 99.75)
        val facePositionMs = 2_000L
        val expectedDtlMs = 2_250L

        val synchronized = synchronizedPreviewPlaybackState(item, facePositionMs, expectedDtlMs)
        val drifted = synchronizedPreviewPlaybackState(item, facePositionMs, expectedDtlMs + 120L)

        assertEquals(102.0, synchronized.canonicalPositionSeconds, 1e-9)
        assertFalse(synchronized.shouldCorrectDrift)
        assertTrue(drifted.shouldCorrectDrift)
        assertEquals(expectedDtlMs, drifted.dtlExpectedPositionMillis)
    }

    @Test
    fun cameraBeginningEarlierUsesDifferentLocalStartForSameAbsoluteWindow() {
        val item = preview(candidate(2.0, 4.0), faceStartedAt = 100.0, dtlStartedAt = 98.5)

        assertEquals(1.5, item.faceOn.startSeconds, 1e-9)
        assertEquals(3.0, item.dtl.startSeconds, 1e-9)
        assertEquals(
            item.faceOn.recordingStartedAtSeconds + item.faceOn.startSeconds,
            item.dtl.recordingStartedAtSeconds + item.dtl.startSeconds,
            1e-9
        )
    }

    @Test
    fun previewClampsToCommonAvailableRangeNearVideoStart() {
        val item = preview(
            candidate(0.1, 0.4),
            faceStartedAt = 100.0,
            dtlStartedAt = 99.8
        )

        assertEquals(0.0, item.faceOn.startSeconds, 1e-9)
        assertEquals(0.2, item.dtl.startSeconds, 1e-9)
        assertEquals(100.0, item.canonicalStartSeconds, 1e-9)
        assertEquals(101.2, item.canonicalEndSeconds, 1e-9)
    }

    @Test
    fun previewClampsToCommonAvailableRangeNearVideoEnd() {
        val item = preview(
            candidate(11.5, 11.9),
            faceStartedAt = 100.0,
            dtlStartedAt = 100.2
        )

        assertEquals(11.0, item.faceOn.startSeconds, 1e-9)
        assertEquals(10.8, item.dtl.startSeconds, 1e-9)
        assertEquals(12.0, item.faceOn.endSeconds, 1e-9)
        assertEquals(11.8, item.dtl.endSeconds, 1e-9)
        assertEquals(112.0, item.canonicalEndSeconds, 1e-9)
    }

    @Test
    fun singleCandidateStillCreatesReviewAndPracticeAssessmentCannotBlockSelection() {
        val item = preview(candidate(2.0, 4.0)).copy(
            ballAssessment = BallShotClassification.PRACTICE_SWING
        )
        val review = PostStopCandidateReview("capture", listOf(item))

        assertEquals(1, review.items.size)
        assertEquals(item, review.current)
        assertFalse(review.hasPrevious)
        assertFalse(review.hasNext)
        assertTrue(item.canUseThisSwing)
    }

    private fun preview(
        candidate: SwingCandidate,
        index: Int = 0,
        faceStartedAt: Double = 100.0,
        dtlStartedAt: Double = 99.75
    ): PostStopCandidatePreview {
        val plan = planner.plan(
            candidate,
            CameraRecordingTiming(CameraRole.FACE, faceStartedAt, 12.0),
            CameraRecordingTiming(CameraRole.DTL, dtlStartedAt, 12.0)
        )
        return postStopCandidatePreview("capture", index, "/capture/face.mp4", "/capture/dtl.mp4", plan)
    }

    private fun candidate(start: Double, end: Double) =
        SwingCandidate(start, end, (start + end) / 2.0, 0.8)
}
