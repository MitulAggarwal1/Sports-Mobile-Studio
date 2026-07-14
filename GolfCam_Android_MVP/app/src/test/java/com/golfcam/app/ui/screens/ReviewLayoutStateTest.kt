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
}
