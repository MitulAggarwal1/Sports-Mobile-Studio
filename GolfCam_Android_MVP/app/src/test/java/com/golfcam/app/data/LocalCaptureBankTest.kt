package com.golfcam.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class LocalCaptureBankTest {
    @get:Rule val temporaryFolder = TemporaryFolder()

    @Test
    fun listsCompleteCapturePairsNewestFirst() {
        val root = temporaryFolder.newFolder("captures")
        createCapture(root, "older", modifiedAt = 1_000L)
        createCapture(root, "newer", modifiedAt = 2_000L)

        val captures = LocalCaptureBank(root).listCaptures()

        assertEquals(listOf("newer", "older"), captures.map { it.id })
    }

    @Test
    fun ignoresIncompleteCaptureDirectoriesAndPartFiles() {
        val root = temporaryFolder.newFolder("captures")
        File(root, "face-only").apply { mkdirs() }
            .resolve("face.mp4").writeBytes(byteArrayOf(1))
        File(root, "partial").apply { mkdirs() }
            .resolve("dtl.mp4.part").writeBytes(byteArrayOf(1))

        assertTrue(LocalCaptureBank(root).listCaptures().isEmpty())
    }

    @Test
    fun mapsBothLocalFilesIntoExistingReviewSession() {
        val root = temporaryFolder.newFolder("captures")
        createCapture(root, "swing-1", modifiedAt = 1_000L)

        val capture = LocalCaptureBank(root).listCaptures().single()

        assertEquals("swing-1", capture.session.id)
        assertTrue(capture.session.faceVideoUrl.endsWith("/swing-1/face.mp4"))
        assertTrue(capture.session.dtlVideoUrl.endsWith("/swing-1/dtl.mp4"))
        assertEquals(7L, capture.faceBytes)
        assertEquals(5L, capture.dtlBytes)
    }

    @Test
    fun preservesPrecisePerCameraRecordingStartTimestamps() {
        val root = temporaryFolder.newFolder("captures")
        createCapture(root, "timed", modifiedAt = 1_000L)
        saveCaptureTimingMetadata(
            File(root, "timed"),
            CaptureTimingMetadata(1004.3468504, 1004.3387105)
        )

        val session = LocalCaptureBank(root).listCaptures().single().session

        assertEquals(1004.3468504, session.faceRecordingStartedAtSeconds!!, 0.0)
        assertEquals(1004.3387105, session.dtlRecordingStartedAtSeconds!!, 0.0)
    }

    private fun createCapture(root: File, id: String, modifiedAt: Long) {
        val directory = File(root, id).apply { mkdirs() }
        File(directory, "face.mp4").apply {
            writeBytes(ByteArray(7))
            setLastModified(modifiedAt)
        }
        File(directory, "dtl.mp4").apply {
            writeBytes(ByteArray(5))
            setLastModified(modifiedAt)
        }
        directory.setLastModified(modifiedAt)
    }
}
