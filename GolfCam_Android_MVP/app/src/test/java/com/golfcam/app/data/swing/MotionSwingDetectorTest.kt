package com.golfcam.app.data.swing

import org.junit.Assert.assertEquals
import org.junit.Test

class MotionSwingDetectorTest {
    private val parameters = SwingDetectorParameters(
        analysisFps = 10.0,
        smoothingSeconds = 0.0,
        motionThreshold = 0.015,
        minimumRegionSeconds = 0.5,
        maximumRegionSeconds = 4.0,
        mergeGapSeconds = 0.5
    )
    private val detector = MotionSwingDetector(parameters)

    @Test
    fun noMovementProducesNoCandidates() {
        assertEquals(emptyList<Any>(), detector.extractCandidates(samples(emptyList())))
    }

    @Test
    fun oneMovementBurstProducesOneCandidate() {
        val result = detector.extractCandidates(samples(listOf(20..31)))

        assertEquals(1, result.size)
        assertEquals(2.0, result.single().startSeconds, 0.0)
        assertEquals(3.1, result.single().endSeconds, 0.0)
    }

    @Test
    fun multipleSeparatedBurstsProduceMultipleCandidates() {
        val result = detector.extractCandidates(samples(listOf(10..19, 40..51)))

        assertEquals(2, result.size)
    }

    @Test
    fun shortNoiseIsRejected() {
        assertEquals(emptyList<Any>(), detector.extractCandidates(samples(listOf(20..21))))
    }

    @Test
    fun nearbyRegionsAreMerged() {
        val result = detector.extractCandidates(samples(listOf(10..15, 19..25)))

        assertEquals(1, result.size)
        assertEquals(1.0, result.single().startSeconds, 0.0)
        assertEquals(2.5, result.single().endSeconds, 0.0)
    }

    @Test
    fun fixedMotionSequenceIsDeterministic() {
        val sequence = samples(listOf(10..20, 40..50))

        assertEquals(
            detector.extractCandidates(sequence),
            detector.extractCandidates(sequence)
        )
    }

    @Test
    fun candidateTimestampsComeFromSourceMediaTime() {
        val sequence = (0 until 20).map { index ->
            val timestamp = 5.0 + index / 10.0
            val active = index in 3..12
            TimedMotionScore(
                timestamp,
                if (active) 0.08 else 0.0,
                if (active) 0.08 else 0.0
            )
        }

        val result = detector.extractCandidates(sequence).single()

        assertEquals(5.3, result.startSeconds, 0.0)
        assertEquals(6.2, result.endSeconds, 0.0)
    }

    private fun samples(activeRanges: List<IntRange>, count: Int = 80): List<TimedMotionScore> =
        (0 until count).map { index ->
            val active = activeRanges.any { index in it }
            TimedMotionScore(
                mediaTimeSeconds = index / parameters.analysisFps,
                rawScore = if (active) 0.08 else 0.0,
                smoothedScore = if (active) 0.08 else 0.0
            )
        }
}
