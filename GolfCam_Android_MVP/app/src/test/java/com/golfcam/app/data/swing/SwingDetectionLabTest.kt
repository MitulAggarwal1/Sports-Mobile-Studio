package com.golfcam.app.data.swing

import com.golfcam.app.domain.LocalVideo
import com.golfcam.app.domain.SwingCandidate
import com.golfcam.app.domain.SwingDetectionEngine
import com.golfcam.app.domain.SwingDetectionException
import com.golfcam.app.domain.SwingDetectionResult
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SwingDetectionLabTest {
    @Test
    fun videoPickerStateOpensAndCancellationClosesIt() = runTest {
        val controller = controller()

        controller.beginVideoSelection()
        assertTrue(controller.state.value.pickerOpen)

        controller.acceptVideo(null)
        assertFalse(controller.state.value.pickerOpen)
    }

    @Test
    fun arbitraryVideoOutsideCaptureBankIsAccepted() = runTest {
        val video = testVideo(displayName = "old-phone-swing.mov", mimeType = "video/quicktime")
        val controller = controller(importer = SwingLabVideoImporter { video })

        controller.beginVideoSelection()
        controller.acceptVideo("content://documents/old-video")

        assertEquals(video, controller.state.value.selectedVideo)
        assertFalse(controller.state.value.importing)
    }

    @Test
    fun savedCapturesAreNewestFirstAndRetainPairedFilesAndTiming() = runTest {
        val directory = createTempDirectory("swing-lab-pair").toFile()
        val face = File(directory, "face.mp4").apply { writeBytes("face-original".toByteArray()) }
        val dtl = File(directory, "dtl.mp4").apply { writeBytes("dtl-original".toByteArray()) }
        val faceBefore = face.readBytes()
        val dtlBefore = dtl.readBytes()
        var importerCalls = 0
        var analyzed: LocalVideo? = null
        val controller = controller(
            importer = SwingLabVideoImporter { importerCalls++; testVideo() },
            engine = engine { video -> analyzed = video; result().copy(sourceVideoId = video.id) }
        )
        val older = savedCapture("older", 100L, face, dtl)
        val newer = savedCapture("newer", 200L, face, dtl)

        controller.setSavedCaptures(listOf(older, newer))
        controller.selectSavedCapture("newer")
        controller.analyze()

        assertEquals(listOf("newer", "older"), controller.state.value.savedCaptures.map { it.captureId })
        assertEquals(face.absolutePath, analyzed?.path)
        assertEquals(0, importerCalls)
        val association = controller.state.value.selectedVideo?.savedCapture
        assertEquals("newer", association?.captureId)
        assertEquals(dtl.absolutePath, association?.dtlPath)
        assertEquals(1000.125, association?.faceRecordingStartedAtSeconds!!, 0.0)
        assertEquals(1000.1, association.dtlRecordingStartedAtSeconds!!, 0.0)
        assertEquals(1000.125, controller.state.value.result?.sourceRecordingStartedAtSeconds!!, 0.0)
        assertArrayEquals(faceBefore, face.readBytes())
        assertArrayEquals(dtlBefore, dtl.readBytes())
    }

    @Test
    fun savedCaptureWithoutFaceOnIsRejectedClearly() = runTest {
        var detectorCalls = 0
        val controller = controller(engine = engine { detectorCalls++; result() })
        val missing = SwingLabSavedCapture(
            captureId = "missing-face",
            capturedAtMillis = 10L,
            facePath = "/missing/face.mp4",
            dtlPath = "/available/dtl.mp4",
            faceAvailable = false,
            dtlAvailable = true,
            faceBytes = 0,
            dtlBytes = 10
        )

        controller.setSavedCaptures(listOf(missing))
        controller.selectSavedCapture("missing-face")
        controller.analyze()

        assertNull(controller.state.value.selectedVideo)
        assertTrue(controller.state.value.error.orEmpty().contains("Face-On"))
        assertEquals(0, detectorCalls)
    }

    @Test
    fun detectorReceivesImportedVideoWithoutTimestampOrSecondCamera() = runTest {
        val video = testVideo()
        var analyzed: LocalVideo? = null
        val controller = controller(
            importer = SwingLabVideoImporter { video },
            engine = engine { input -> analyzed = input; result() }
        )
        controller.acceptVideo("content://video")

        controller.analyze()

        assertEquals(video.localPath, analyzed?.path)
        assertEquals(video.id, analyzed?.id)
        assertNull(analyzed?.recordingStartedAtSeconds)
        assertNull(analyzed?.sourceCameraId)
        assertEquals(1, controller.state.value.result?.candidates?.size)
    }

    @Test
    fun candidatePreviewAddsMargins() {
        val bounds = swingLabPreviewBounds(SwingCandidate(2.0, 4.0, 3.0, 0.8), 10.0)

        assertEquals(1.5, bounds.first, 0.0)
        assertEquals(4.8, bounds.second, 0.0)
    }

    @Test
    fun candidatePreviewClampsAtBeginningAndEnd() {
        val beginning = swingLabPreviewBounds(SwingCandidate(0.2, 1.0, 0.5, 0.8), 10.0)
        val end = swingLabPreviewBounds(SwingCandidate(8.5, 9.8, 9.0, 0.8), 10.0)

        assertEquals(0.0, beginning.first, 0.0)
        assertEquals(1.8, beginning.second, 0.0)
        assertEquals(8.0, end.first, 0.0)
        assertEquals(10.0, end.second, 0.0)
    }

    @Test
    fun labelsStoreCandidateMetadataAndUndetectedSwingMarker() = runTest {
        val records = mutableListOf<SwingLabLabelRecord>()
        val controller = controller(store = SwingLabLabelStore { records += it })
        controller.acceptVideo("content://video")
        controller.analyze()

        controller.labelCandidate(0, SwingLabDeveloperLabel.REAL_SWING)
        controller.labelUndetectedSwing()

        assertEquals(2, records.size)
        assertEquals("video-hash", records[0].videoId)
        assertEquals(2.0, records[0].candidateStartSeconds!!, 0.0)
        assertEquals("REAL_SWING", records[0].label)
        assertEquals(SWING_LAB_DETECTOR_VERSION, records[0].detectorVersion)
        assertTrue(records[0].detectorConfiguration.contains("width=320"))
        assertNull(records[1].candidateStartSeconds)
        assertEquals("CONTAINS_UNDETECTED_SWING", records[1].label)
        assertEquals(SwingLabDeveloperLabel.REAL_SWING, controller.state.value.labels[0])
        assertTrue(controller.state.value.containsUndetectedSwing)
    }

    @Test
    fun importedSourceBytesRemainUnchangedAndOnlyOneCacheCopyIsKept() {
        val directory = createTempDirectory("swing-lab-import").toFile()
        val source = File(directory.parentFile, "source-${System.nanoTime()}.mp4")
            .apply { writeBytes("original video bytes".toByteArray()) }
        val before = source.readBytes()
        val cache = SwingLabImportCache(directory)

        val first = cache.import("swing.mp4", "video/mp4", source.inputStream())
        val second = cache.import("practice.mov", "video/quicktime", "second".byteInputStream())

        assertArrayEquals(before, source.readBytes())
        assertTrue(File(second.localPath).isFile)
        assertFalse(File(first.localPath).exists())
        assertEquals(1, directory.listFiles()?.size)
    }

    @Test
    fun unsupportedImportAndMalformedVideoProduceClearErrors() = runTest {
        val directory = createTempDirectory("swing-lab-bad").toFile()
        val unsupported = runCatching {
            SwingLabImportCache(directory).import(
                "notes.txt",
                "text/plain",
                "not video".byteInputStream()
            )
        }.exceptionOrNull()
        assertTrue(unsupported?.message.orEmpty().contains("Unsupported video"))

        val controller = controller(engine = engine { throw SwingDetectionException("Malformed or unsupported video") })
        controller.acceptVideo("content://bad-video")
        controller.analyze()

        assertTrue(controller.state.value.error.orEmpty().contains("Malformed or unsupported"))
        assertNull(controller.state.value.result)
    }

    private fun controller(
        importer: SwingLabVideoImporter = SwingLabVideoImporter { testVideo() },
        engine: SwingDetectionEngine = engine { result() },
        store: SwingLabLabelStore = SwingLabLabelStore { }
    ) = SwingDetectionLabController(importer, engine, store) { "2026-09-02T12:00:00Z" }

    private fun engine(block: suspend (LocalVideo) -> SwingDetectionResult) =
        object : SwingDetectionEngine {
            override suspend fun analyze(video: LocalVideo) = block(video)
        }

    private fun testVideo(
        displayName: String = "existing-swing.mp4",
        mimeType: String = "video/mp4"
    ): SwingLabVideo {
        val file = File(createTempDirectory("swing-lab-video").toFile(), displayName)
            .apply { writeBytes(byteArrayOf(1, 2, 3)) }
        return SwingLabVideo("video-hash", displayName, file.absolutePath, file.length(), mimeType)
    }

    private fun result() = SwingDetectionResult(
        candidates = listOf(SwingCandidate(2.0, 4.0, 3.0, 0.84)),
        sourceDurationSeconds = 10.0,
        analysisDurationSeconds = 1.0,
        backend = "android-mediacodec",
        framesAnalyzed = 100,
        sourceVideoId = "video-hash"
    )

    private fun savedCapture(
        id: String,
        capturedAtMillis: Long,
        face: File,
        dtl: File
    ) = SwingLabSavedCapture(
        captureId = id,
        capturedAtMillis = capturedAtMillis,
        facePath = face.absolutePath,
        dtlPath = dtl.absolutePath,
        faceAvailable = true,
        dtlAvailable = true,
        faceBytes = face.length(),
        dtlBytes = dtl.length(),
        faceDurationSeconds = 12.0,
        faceRecordingStartedAtSeconds = 1000.125,
        dtlRecordingStartedAtSeconds = 1000.1
    )
}
