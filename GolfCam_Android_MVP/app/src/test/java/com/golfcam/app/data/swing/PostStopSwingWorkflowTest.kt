package com.golfcam.app.data.swing

import com.golfcam.app.domain.*
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class PostStopSwingWorkflowTest {
    @Test
    fun detectionRunsOnFaceOnOnlyAndRetainsNoCandidateResult() = runTest {
        val fixture = fixture()
        var analyzedPath: String? = null
        val noCandidates = detection(emptyList())
        val workflow = workflow(
            engine = engine { video -> analyzedPath = video.path; noCandidates },
            trimmer = unusedTrimmer()
        )

        val result = workflow.detectFaceOn(fixture.session, "A001")

        assertEquals(fixture.face.absolutePath, analyzedPath)
        assertNotEquals(fixture.dtl.absolutePath, analyzedPath)
        assertTrue(result.candidates.isEmpty())
        assertEquals("A001", result.sourceCameraId)
    }

    @Test
    fun selectedCandidateInvokesCanonicalFrameAccuratePairTrim() = runTest {
        val fixture = fixture()
        val candidate = SwingCandidate(7.83, 9.53, 9.13, 0.51)
        var receivedPlan: TwoCameraTrimPlan? = null
        val workflow = workflow(
            engine = engine { detection(listOf(candidate)) },
            trimmer = TwoCameraPairTrimmer { _, face, dtl, plan ->
                receivedPlan = plan
                val faceOutput = File(face.parentFile, "face-trim.mp4").apply { writeBytes(byteArrayOf(3)) }
                val dtlOutput = File(dtl.parentFile, "dtl-trim.mp4").apply { writeBytes(byteArrayOf(4)) }
                TwoCameraTrimResult(
                    plan,
                    candidate,
                    output(CameraRole.FACE, faceOutput, plan.faceOnTrim),
                    output(CameraRole.DTL, dtlOutput, plan.dtlTrim),
                    1.2
                )
            }
        )
        val detected = workflow.detectFaceOn(fixture.session)

        val result = workflow.trimCandidate(fixture.session, detected, 0)

        assertEquals(candidate, result.selectedCandidate)
        assertEquals(TrimBackend.FRAME_ACCURATE, result.faceOnOutput.trimBackend)
        assertEquals(7.33, receivedPlan!!.faceOnTrim.localStartSeconds, 1e-9)
        assertEquals(7.3381399, receivedPlan!!.dtlTrim.localStartSeconds, 1e-7)
    }

    @Test
    fun multipleCandidatesPreparePreviewWithoutCreatingTrimmedFiles() = runTest {
        val fixture = fixture()
        val faceBefore = fixture.face.readBytes()
        val dtlBefore = fixture.dtl.readBytes()
        val detected = detection(listOf(
            SwingCandidate(1.0, 2.0, 1.5, 0.7),
            SwingCandidate(5.0, 6.0, 5.5, 0.9)
        ))
        val workflow = workflow(engine { detected }, unusedTrimmer())

        val review = workflow.prepareCandidateReview(fixture.session, detected)

        assertEquals(2, review.items.size)
        assertEquals(fixture.face.absolutePath, review.items[0].faceOn.path)
        assertEquals(fixture.dtl.absolutePath, review.items[1].dtl.path)
        assertNotEquals(review.items[0].stableId, review.items[1].stableId)
        assertArrayEquals(faceBefore, fixture.face.readBytes())
        assertArrayEquals(dtlBefore, fixture.dtl.readBytes())
        assertEquals(2, requireNotNull(fixture.face.parentFile).listFiles()!!.size)
    }

    @Test
    fun noCandidatesDoesNotRequireVideoMetadataOrCreatePreview() = runTest {
        val fixture = fixture()
        val detected = detection(emptyList())
        val workflow = PostStopSwingWorkflow(
            engine { detected },
            Mp4MetadataReader { error("Metadata must not be read") },
            TwoCameraSwingTrimPlanner(),
            unusedTrimmer()
        )

        val review = workflow.prepareCandidateReview(fixture.session, detected)

        assertTrue(review.items.isEmpty())
    }

    @Test
    fun postStopTrimLeavesBothRawFilesUnchanged() = runTest {
        val fixture = fixture()
        val faceBefore = fixture.face.readBytes()
        val dtlBefore = fixture.dtl.readBytes()
        val candidate = SwingCandidate(2.0, 4.0, 3.0, 0.8)
        val workflow = workflow(
            engine = engine { detection(listOf(candidate)) },
            trimmer = TwoCameraPairTrimmer { _, face, dtl, plan ->
                TwoCameraTrimResult(
                    plan,
                    candidate,
                    output(CameraRole.FACE, File(face.parentFile, "face-out.mp4"), plan.faceOnTrim),
                    output(CameraRole.DTL, File(dtl.parentFile, "dtl-out.mp4"), plan.dtlTrim),
                    1.0
                )
            }
        )

        workflow.trimCandidate(fixture.session, detection(listOf(candidate)), 0)

        assertArrayEquals(faceBefore, fixture.face.readBytes())
        assertArrayEquals(dtlBefore, fixture.dtl.readBytes())
    }

    private fun workflow(
        engine: SwingDetectionEngine,
        trimmer: TwoCameraPairTrimmer
    ) = PostStopSwingWorkflow(
        engine,
        Mp4MetadataReader { 12.0 },
        TwoCameraSwingTrimPlanner(),
        trimmer
    )

    private fun engine(block: suspend (LocalVideo) -> SwingDetectionResult) =
        object : SwingDetectionEngine {
            override suspend fun analyze(video: LocalVideo) = block(video)
        }

    private fun unusedTrimmer() = TwoCameraPairTrimmer { _, _, _, _ ->
        error("Trimming should not run")
    }

    private fun detection(candidates: List<SwingCandidate>) = SwingDetectionResult(
        candidates,
        12.0,
        1.0,
        "test",
        120,
        "capture",
        sourceCameraId = "A001"
    )

    private fun output(role: CameraRole, file: File, window: CameraTrimWindow) =
        TrimmedCameraVideo(
            role,
            file.absolutePath,
            window.localStartSeconds,
            window.localEndSeconds,
            window.localStartSeconds,
            window.localEndSeconds,
            window.durationSeconds,
            TrimBackend.FRAME_ACCURATE
        )

    private fun fixture(): Fixture {
        val directory = createTempDirectory("post-stop-swing").toFile()
        val face = File(directory, "face.mp4").apply { writeBytes("raw-face".toByteArray()) }
        val dtl = File(directory, "dtl.mp4").apply { writeBytes("raw-dtl".toByteArray()) }
        return Fixture(
            face,
            dtl,
            GolfSession(
                "capture",
                face.toURI().toString(),
                dtl.toURI().toString(),
                faceRecordingStartedAtSeconds = 1004.3468504,
                dtlRecordingStartedAtSeconds = 1004.3387105
            )
        )
    }

    private data class Fixture(val face: File, val dtl: File, val session: GolfSession)
}
