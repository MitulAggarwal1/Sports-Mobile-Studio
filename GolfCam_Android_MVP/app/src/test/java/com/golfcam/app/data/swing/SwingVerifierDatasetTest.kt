package com.golfcam.app.data.swing

import com.golfcam.app.domain.SwingCandidate
import java.io.File
import kotlin.io.path.createTempDirectory
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SwingVerifierDatasetTest {
    @Test
    fun detailedLabelsMapToBinaryV1WithoutLosingOriginalLabel() {
        assertEquals(
            SwingVerifierBinaryTarget.SWING,
            swingVerifierTrainingMapping(SwingLabDeveloperLabel.REAL_SWING).binaryTarget
        )
        assertEquals(
            SwingVerifierBinaryTarget.SWING,
            swingVerifierTrainingMapping(SwingLabDeveloperLabel.PRACTICE_SWING).binaryTarget
        )
        assertEquals(
            SwingVerifierBinaryTarget.NOT_SWING,
            swingVerifierTrainingMapping(SwingLabDeveloperLabel.NOT_A_SWING).binaryTarget
        )
        val manifest = buildSwingVerifierDatasetManifest(
            listOf(item(SwingLabDeveloperLabel.PRACTICE_SWING)), "now"
        )
        assertEquals("PRACTICE_SWING", manifest.samples.single().humanLabel)
        assertEquals("SWING", manifest.samples.single().binaryTarget)
    }

    @Test
    fun partialAndBadDetectionRemainInMetadataButAreExcluded() {
        val manifest = buildSwingVerifierDatasetManifest(
            listOf(
                item(SwingLabDeveloperLabel.PARTIAL_SWING, index = 0),
                item(SwingLabDeveloperLabel.BAD_DETECTION, index = 1)
            ),
            "now"
        )

        assertEquals(2, manifest.samples.size)
        assertEquals(0, manifest.includedSampleCount)
        assertTrue(manifest.samples.all { !it.includedInBinaryV1 })
        assertTrue(manifest.samples.all { it.binaryTarget == null })
    }

    @Test
    fun optionalNotSwingSubtypeAndCaptureGroupAreExported() {
        val sample = buildSwingVerifierDatasetManifest(
            listOf(item(
                SwingLabDeveloperLabel.NOT_A_SWING,
                subtype = SwingLabNotSwingSubtype.WAGGLE
            )),
            "now"
        ).samples.single()

        assertEquals("WAGGLE", sample.notSwingSubtype)
        assertEquals("NOT_SWING", sample.binaryTarget)
        assertEquals("capture-a", sample.captureGroupId)
        assertEquals("capture-a", sample.captureId)
    }

    @Test
    fun candidateIdIsStableAndChangesWithCandidateIdentity() {
        val first = item(SwingLabDeveloperLabel.REAL_SWING, index = 0)
        val same = first.copy()
        val second = first.copy(candidateIndex = 1)

        assertEquals(stableSwingVerifierCandidateId(first), stableSwingVerifierCandidateId(same))
        assertNotEquals(stableSwingVerifierCandidateId(first), stableSwingVerifierCandidateId(second))
        assertTrue(stableSwingVerifierCandidateId(first).startsWith("candidate-"))
    }

    @Test
    fun manifestContainsCompactDefinitionsAndDeterministicFrameTimes() {
        val sample = buildSwingVerifierDatasetManifest(
            listOf(item(SwingLabDeveloperLabel.REAL_SWING)), "2026-09-05T12:00:00Z"
        ).samples.single()
        val times = deterministicSwingVerifierFrameTimes(sample, 10)

        assertEquals(1.7, sample.paddedStartSeconds, 1e-9)
        assertEquals(4.5, sample.paddedEndSeconds, 1e-9)
        assertEquals("/captures/face.mp4", sample.faceOnPath)
        assertEquals("/captures/dtl.mp4", sample.dtlPath)
        assertEquals("face-hash", sample.sourceIdentity)
        assertEquals(10, times.size)
        assertEquals(sample.paddedStartSeconds, times.first(), 1e-9)
        assertEquals(sample.paddedEndSeconds, times.last(), 1e-9)
        assertTrue(sample.frameFiles.isEmpty())
    }

    @Test
    fun buildingExportManifestNeverModifiesSourceVideos() {
        val root = createTempDirectory("verifier-source").toFile()
        val face = File(root, "face.mp4").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val dtl = File(root, "dtl.mp4").apply { writeBytes(byteArrayOf(4, 5, 6)) }
        val faceBefore = face.readBytes()
        val dtlBefore = dtl.readBytes()

        buildSwingVerifierDatasetManifest(
            listOf(item(
                SwingLabDeveloperLabel.REAL_SWING,
                facePath = face.absolutePath,
                dtlPath = dtl.absolutePath
            )),
            "now"
        )

        assertArrayEquals(faceBefore, face.readBytes())
        assertArrayEquals(dtlBefore, dtl.readBytes())
    }

    @Test
    fun evaluationReportsConfusionMetricsAndNotSwingSubtypeErrors() {
        val samples = buildSwingVerifierDatasetManifest(
            listOf(
                item(SwingLabDeveloperLabel.REAL_SWING, index = 0),
                item(
                    SwingLabDeveloperLabel.NOT_A_SWING,
                    index = 1,
                    subtype = SwingLabNotSwingSubtype.SETUP
                )
            ),
            "now"
        ).samples
        val report = evaluateSwingVerifier(samples, samples.associate {
            it.candidateId to SwingVerifierBinaryTarget.SWING
        })

        assertEquals(1, report.truePositive)
        assertEquals(1, report.falsePositive)
        assertEquals(0, report.falseNegative)
        assertEquals(0.5, report.precision, 0.0)
        assertEquals(1.0, report.recall, 0.0)
        assertEquals(1, report.notSwingSubtypeErrors["SETUP"])
    }

    @Test
    fun reviewLayoutKeepsNormalLoopFixedAndAdvancedCollapsed() {
        assertFalse(SWING_LAB_REVIEW_LAYOUT_POLICY.normalLoopScrollable)
        assertTrue(SWING_LAB_REVIEW_LAYOUT_POLICY.labelsAlwaysVisible)
        assertTrue(SWING_LAB_REVIEW_LAYOUT_POLICY.advancedDebugCollapsedByDefault)
    }

    private fun item(
        label: SwingLabDeveloperLabel,
        index: Int = 0,
        subtype: SwingLabNotSwingSubtype? = null,
        facePath: String = "/captures/face.mp4",
        dtlPath: String? = "/captures/dtl.mp4"
    ) = SwingLabReviewItem(
        captureId = "capture-a",
        capturedAtMillis = 1L,
        candidateIndex = index,
        candidate = SwingCandidate(2.0, 4.0, 3.0, 0.82),
        faceVideoIdentity = "face-hash",
        facePath = facePath,
        dtlPath = dtlPath,
        faceRecordingStartedAtSeconds = 100.0,
        dtlRecordingStartedAtSeconds = 99.9,
        detectorVersion = "detector-v1",
        detectorConfiguration = "config-v1",
        sourceDurationSeconds = 10.0,
        label = label,
        dtlDurationSeconds = 10.0,
        dtlVideoIdentity = "dtl-hash",
        notSwingSubtype = subtype
    )
}
