package com.golfcam.app.ui.screens

import com.golfcam.app.domain.CameraRole
import com.golfcam.app.domain.GolfSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReviewLayoutStateTest {
    @Test
    fun landscapeSplitPlacesBothVideosSideBySide() {
        assertEquals(
            ReviewArrangement.SIDE_BY_SIDE,
            reviewArrangement(ReviewLayoutMode.SPLIT, isPortrait = false)
        )
        assertEquals(
            listOf(CameraRole.FACE, CameraRole.DTL),
            visibleReviewRoles(ReviewLayoutMode.SPLIT)
        )
    }

    @Test
    fun portraitSplitStacksBothVideos() {
        assertEquals(
            ReviewArrangement.STACKED,
            reviewArrangement(ReviewLayoutMode.SPLIT, isPortrait = true)
        )
    }

    @Test
    fun advancedControlsAreCollapsedByDefaultAndCanExpand() {
        val initial = ReviewUiState()

        assertFalse(initial.advancedExpanded)
        assertTrue(initial.showAdvanced().advancedExpanded)
        assertFalse(initial.showAdvanced().hideAdvanced().advancedExpanded)
    }

    @Test
    fun scrubbingIsLinkedByDefaultAndCanBeSeparated() {
        val initial = ReviewUiState()

        assertTrue(initial.linkedScrubbing)
        assertFalse(initial.toggleLinkedScrubbing().linkedScrubbing)
    }

    @Test
    fun linkedFaceSliderMovesDtlByTheSyncOffset() {
        val targets = reviewSeekTargets(
            movedRole = CameraRole.FACE,
            requestedMs = 2_000L,
            currentFaceMs = 500L,
            currentDtlMs = 800L,
            linked = true,
            syncOffsetMs = 250L
        )

        assertEquals(ReviewSeekTargets(2_000L, 2_250L), targets)
    }

    @Test
    fun linkedDtlSliderMovesFaceByTheSyncOffset() {
        val targets = reviewSeekTargets(
            movedRole = CameraRole.DTL,
            requestedMs = 2_250L,
            currentFaceMs = 500L,
            currentDtlMs = 800L,
            linked = true,
            syncOffsetMs = 250L
        )

        assertEquals(ReviewSeekTargets(2_000L, 2_250L), targets)
    }

    @Test
    fun separatedSliderLeavesTheOtherVideoUnchanged() {
        val targets = reviewSeekTargets(
            movedRole = CameraRole.FACE,
            requestedMs = 2_000L,
            currentFaceMs = 500L,
            currentDtlMs = 800L,
            linked = false,
            syncOffsetMs = 250L
        )

        assertEquals(ReviewSeekTargets(2_000L, 800L), targets)
    }

    @Test
    fun faceCanBeMaximisedAndRestored() {
        val maximised = ReviewUiState().maximise(CameraRole.FACE)

        assertEquals(ReviewLayoutMode.FACE_FULLSCREEN, maximised.layoutMode)
        assertEquals(listOf(CameraRole.FACE), visibleReviewRoles(maximised.layoutMode))
        assertEquals(ReviewLayoutMode.SPLIT, maximised.restoreSplit().layoutMode)
    }

    @Test
    fun dtlCanBeMaximisedAndRestored() {
        val maximised = ReviewUiState().maximise(CameraRole.DTL)

        assertEquals(ReviewLayoutMode.DTL_FULLSCREEN, maximised.layoutMode)
        assertEquals(listOf(CameraRole.DTL), visibleReviewRoles(maximised.layoutMode))
        assertEquals(ReviewLayoutMode.SPLIT, maximised.restoreSplit().layoutMode)
    }

    @Test
    fun layoutChangesDoNotAlterFaceOrDtlMediaBindings() {
        val session = GolfSession(
            id = "real-local-capture",
            faceVideoUrl = "file:///captures/real/face.mp4",
            dtlVideoUrl = "file:///captures/real/dtl.mp4"
        )
        val bindings = ReviewMediaBindings.from(session)

        ReviewUiState().maximise(CameraRole.FACE).restoreSplit()
        ReviewUiState().maximise(CameraRole.DTL).restoreSplit()

        assertEquals(session.faceVideoUrl, bindings.faceUri)
        assertEquals(session.dtlVideoUrl, bindings.dtlUri)
    }

    @Test
    fun demoAndLocalFileUrisRemainSupported() {
        val demo = ReviewMediaBindings.from(
            GolfSession("demo", "https://example.test/face.mp4", "https://example.test/dtl.mp4")
        )
        val real = ReviewMediaBindings.from(
            GolfSession("real", "file:///data/face.mp4", "file:///data/dtl.mp4")
        )

        assertTrue(demo.faceUri.startsWith("https://"))
        assertTrue(demo.dtlUri.startsWith("https://"))
        assertTrue(real.faceUri.startsWith("file://"))
        assertTrue(real.dtlUri.startsWith("file://"))
    }

    @Test
    fun clockwiseRotationFitsLandscapeSurfaceInsideLandscapePanel() {
        val scales = rotatedSurfaceFitScales(
            containerWidth = 500,
            containerHeight = 300,
            surfaceWidth = 500,
            surfaceHeight = 300
        )

        assertEquals(0.6f, scales.scaleX, 0.0001f)
        assertEquals(0.5625f, scales.scaleY, 0.0001f)
    }

    @Test
    fun rotatedFitScalePreservesZoomMultiplier() {
        val normal = rotatedSurfaceFitScales(500, 300, 500, 300, zoom = 1f)
        val zoomed = rotatedSurfaceFitScales(500, 300, 500, 300, zoom = 2f)

        assertEquals(normal.scaleX * 2f, zoomed.scaleX, 0.0001f)
        assertEquals(normal.scaleY * 2f, zoomed.scaleY, 0.0001f)
    }

    @Test
    fun rotatedFitScaleHandlesFullscreenAndUnmeasuredSurface() {
        assertEquals(
            RotatedSurfaceScales(1f, 1f),
            rotatedSurfaceFitScales(0, 0, 0, 0)
        )
        val fullscreen = rotatedSurfaceFitScales(1080, 1452, 1080, 1452)
        assertEquals(1.3444444f, fullscreen.scaleX, 0.0001f)
        assertEquals(0.5625f, fullscreen.scaleY, 0.0001f)
    }

    @Test
    fun uprightVideoBoundsPreservePortraitVideoAspect() {
        val bounds = uprightVideoContentBounds(500f, 300f)

        assertEquals(168.75f, bounds.width, 0.0001f)
        assertEquals(300f, bounds.height, 0.0001f)
        assertEquals(165.625f, bounds.left, 0.0001f)
        assertEquals(0f, bounds.top, 0.0001f)
    }

    @Test
    fun zoomedViewportPanIsBoundedToVisibleVideo() {
        val pixels = viewportPixels(
            VideoViewport(zoom = 2f, panXFraction = 1f, panYFraction = -1f),
            containerWidth = 300f,
            containerHeight = 500f
        )

        assertEquals(131.25f, pixels.panX, 0.0001f)
        assertEquals(-250f, pixels.panY, 0.0001f)
    }

    @Test
    fun pinchZoomKeepsGestureFocusAndCanReset() {
        val zoomed = transformedViewport(
            current = VideoViewport(),
            gestureZoom = 2f,
            gesturePanX = 0f,
            gesturePanY = 0f,
            centroidX = 150f,
            centroidY = 100f,
            containerWidth = 300f,
            containerHeight = 500f
        )

        assertEquals(2f, zoomed.zoom, 0.0001f)
        assertEquals(0f, zoomed.panXFraction, 0.0001f)
        assertEquals(0.6f, zoomed.panYFraction, 0.0001f)
        assertEquals(VideoViewport(), zoomed.withZoom(1f))
    }

    @Test
    fun excessivePanIsClamped() {
        val moved = transformedViewport(
            current = VideoViewport(zoom = 3f),
            gestureZoom = 1f,
            gesturePanX = 10_000f,
            gesturePanY = -10_000f,
            centroidX = 150f,
            centroidY = 250f,
            containerWidth = 300f,
            containerHeight = 500f
        )

        assertEquals(1f, moved.panXFraction, 0.0001f)
        assertEquals(-1f, moved.panYFraction, 0.0001f)
    }
}
