package com.golfcam.app.ui.screens

import org.junit.Assert.assertEquals
import org.junit.Test

class RecordingScreenTest {
    @Test
    fun elapsedTimerContinuesPastFormerTenSecondLimit() {
        assertEquals("00:17", formatElapsedRecordingTime(17))
        assertEquals("01:05", formatElapsedRecordingTime(65))
    }
}
