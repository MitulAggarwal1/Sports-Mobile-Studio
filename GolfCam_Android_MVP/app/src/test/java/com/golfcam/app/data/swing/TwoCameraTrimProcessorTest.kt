package com.golfcam.app.data.swing

import com.golfcam.app.domain.CameraRecordingTiming
import com.golfcam.app.domain.CameraRole
import com.golfcam.app.domain.SwingCandidate
import com.golfcam.app.domain.TwoCameraSwingTrimPlanner
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TwoCameraTrimProcessorTest {
    private val candidate = SwingCandidate(1.93, 3.93, 2.93, 0.65)
    private val plan = TwoCameraSwingTrimPlanner().plan(
        candidate,
        CameraRecordingTiming(CameraRole.FACE, 1004.3468504, 9.596),
        CameraRecordingTiming(CameraRole.DTL, 1004.3387105, 9.596)
    )

    @Test
    fun bothOutputsAreCreatedSourcesStayUnchangedAndMetadataIsReasonable() = runTest {
        val directory = createTempDirectory("golfcam-trim-pair").toFile()
        val faceBytes = "raw face source".toByteArray()
        val dtlBytes = "raw dtl source".toByteArray()
        val face = File(directory, "face.mp4").apply { writeBytes(faceBytes) }
        val dtl = File(directory, "dtl.mp4").apply { writeBytes(dtlBytes) }
        val sourceTimestamp = 1_700_000_000_000L
        assertTrue(face.setLastModified(sourceTimestamp))
        assertTrue(dtl.setLastModified(sourceTimestamp))
        val trimmer = Mp4ClipTrimmer { _, output, start, end ->
            output.writeBytes("playable-test-mp4".toByteArray())
            Mp4TrimmedClip(start - 0.2, end - 0.02, end - start + 0.18)
        }
        val processor = TwoCameraTrimProcessor(trimmer, { "fixed" }, nanoTime = sequenceClock())

        val result = processor.createTrimmedPair("capture-1", face, dtl, plan)

        assertTrue(File(result.faceOnOutput.outputPath).isFile)
        assertTrue(File(result.dtlOutput.outputPath).isFile)
        assertTrue(result.faceOnOutput.outputPath.contains("processed"))
        assertTrue(result.faceOnOutput.outputDurationSeconds in 3.0..4.0)
        assertTrue(result.dtlOutput.outputDurationSeconds in 3.0..4.0)
        assertEquals(candidate, result.selectedCandidate)
        assertEquals(0.25, result.processingDurationSeconds, 0.0)
        assertArrayEquals(faceBytes, face.readBytes())
        assertArrayEquals(dtlBytes, dtl.readBytes())
        assertEquals(sourceTimestamp, face.lastModified())
        assertEquals(sourceTimestamp, dtl.lastModified())
    }

    @Test
    fun failedSecondTrimRemovesNewPartialPairAndKeepsExistingProcessedFile() = runTest {
        val directory = createTempDirectory("golfcam-trim-failure").toFile()
        val face = File(directory, "face.mp4").apply { writeBytes(byteArrayOf(1)) }
        val dtl = File(directory, "dtl.mp4").apply { writeBytes(byteArrayOf(2)) }
        val processed = File(directory, "processed").apply { mkdirs() }
        val existing = File(processed, "existing-good.mp4").apply { writeBytes(byteArrayOf(9)) }
        var calls = 0
        val trimmer = Mp4ClipTrimmer { _, output, start, end ->
            calls++
            output.writeBytes(byteArrayOf(3))
            if (calls == 2) error("simulated muxer failure")
            Mp4TrimmedClip(start, end, end - start)
        }

        val error = runCatching {
            TwoCameraTrimProcessor(trimmer, { "failure" })
                .createTrimmedPair("capture-1", face, dtl, plan)
        }.exceptionOrNull()

        assertTrue(error?.message.orEmpty().contains("DTL trimming failed"))
        assertEquals(2, calls)
        assertArrayEquals(byteArrayOf(9), existing.readBytes())
        assertEquals(listOf("existing-good.mp4"), processed.listFiles().orEmpty().map { it.name })
        assertFalse(processed.listFiles().orEmpty().any { it.name.endsWith(".part") })
    }

    private fun sequenceClock(): () -> Long {
        val values = ArrayDeque(listOf(1_000_000_000L, 1_250_000_000L))
        return { values.removeFirst() }
    }
}
