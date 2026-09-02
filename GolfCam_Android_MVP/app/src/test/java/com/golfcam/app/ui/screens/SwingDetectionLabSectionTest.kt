package com.golfcam.app.ui.screens

import com.golfcam.app.data.swing.SwingLabSavedCapture
import com.golfcam.app.data.swing.SwingLabDeveloperLabel
import com.golfcam.app.domain.SwingCandidate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SwingDetectionLabSectionTest {
    @Test
    fun candidatePresentationIncludesAllDetectorFields() {
        val text = swingLabCandidatePresentation(SwingCandidate(1.25, 3.75, 2.5, 0.91))

        assertTrue(text.contains("1.25–3.75"))
        assertTrue(text.contains("peak 2.50"))
        assertTrue(text.contains("score 0.91"))
    }

    @Test
    fun labUsesExistingDebugOnlyDeveloperToolsGate() {
        assertTrue(developerToolsVisible(true))
        assertFalse(developerToolsVisible(false))
    }

    @Test
    fun pairedAndFaceOnlyCaptureSummariesAreClear() {
        fun capture(face: Boolean, dtl: Boolean) = SwingLabSavedCapture(
            "capture", 1L, null, null, face, dtl, 10, 20
        )

        assertEquals("Face-On + DTL", swingLabCaptureAvailability(capture(true, true)))
        assertEquals(
            "Face-On only · DTL unavailable",
            swingLabCaptureAvailability(capture(true, false))
        )
        assertEquals("Face-On unavailable", swingLabCaptureAvailability(capture(false, true)))
    }

    @Test
    fun reviewHasFiveOneTapLabelsAndNoSaveAction() {
        assertEquals(
            listOf(
                SwingLabDeveloperLabel.REAL_SWING,
                SwingLabDeveloperLabel.PRACTICE_SWING,
                SwingLabDeveloperLabel.PARTIAL_SWING,
                SwingLabDeveloperLabel.NOT_A_SWING,
                SwingLabDeveloperLabel.BAD_DETECTION
            ),
            swingLabCandidateLabels()
        )
        assertTrue(swingLabCandidateLabels().none { it.displayName.contains("save", true) })
    }
}
