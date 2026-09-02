package com.golfcam.app.ui.screens

import com.golfcam.app.domain.SwingCandidate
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
}
