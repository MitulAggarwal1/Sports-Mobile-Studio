package com.golfcam.app.data.swing

import com.golfcam.app.domain.LocalVideo
import com.golfcam.app.domain.SwingCandidate
import com.golfcam.app.domain.SwingDetectionEngine
import com.golfcam.app.domain.SwingDetectionException
import com.golfcam.app.domain.SwingDetectionResult
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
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

    @Test
    fun analyzeAllRunsNewestFirstSequentiallyAndBuildsOneItemPerCandidate() = runTest {
        val order = mutableListOf<String>()
        var active = 0
        var maximumActive = 0
        val store = RecordingBatchStore()
        val controller = controller(
            engine = engine { video ->
                active++
                maximumActive = maxOf(maximumActive, active)
                order += video.id
                active--
                result().copy(
                    candidates = if (video.id == "newer") listOf(
                        SwingCandidate(1.0, 2.0, 1.5, 0.7),
                        SwingCandidate(3.0, 4.0, 3.5, 0.8)
                    ) else listOf(SwingCandidate(5.0, 6.0, 5.5, 0.9)),
                    sourceVideoId = video.id
                )
            },
            batchStore = store
        )
        controller.setSavedCaptures(listOf(
            savedCapture("older", 100L),
            savedCapture("newer", 200L)
        ))

        controller.analyzeAllSavedCaptures()
        controller.startReview(unlabeledOnly = false)

        assertEquals(listOf("newer", "older"), order)
        assertEquals(1, maximumActive)
        assertEquals(2, controller.state.value.progressCounts.analyzedCaptures)
        assertEquals(3, controller.state.value.progressCounts.detectedCandidates)
        assertEquals(3, controller.state.value.reviewSession?.items?.size)
        assertEquals(listOf(0, 1), controller.state.value.reviewSession?.items
            ?.filter { it.captureId == "newer" }?.map { it.candidateIndex })
        assertEquals("/videos/newer-dtl.mp4", store.dataset.analyses
            .first { it.captureId == "newer" }.dtlPath)
    }

    @Test
    fun completedAnalysisIsCachedButStaleDetectorMetadataForcesReanalysis() = runTest {
        var calls = 0
        val store = RecordingBatchStore()
        val controller = controller(
            engine = engine { video -> calls++; result().copy(sourceVideoId = video.id) },
            batchStore = store
        )
        val capture = savedCapture("capture", 100L)
        controller.setSavedCaptures(listOf(capture))

        controller.analyzeAllSavedCaptures()
        controller.analyzeAllSavedCaptures()
        controller.startReview(unlabeledOnly = false)
        controller.labelCurrentReviewItem(SwingLabDeveloperLabel.REAL_SWING)

        assertEquals(1, calls)
        assertEquals(1, store.dataset.analyses.size)

        val staleStore = RecordingBatchStore(
            store.dataset.copy(
                analyses = store.dataset.analyses.map { it.copy(detectorVersion = "old-version") },
                decisions = store.dataset.decisions.map { it.copy(detectorVersion = "old-version") }
            )
        )
        val staleController = controller(
            engine = engine { video -> calls++; result().copy(sourceVideoId = video.id) },
            batchStore = staleStore
        )
        staleController.setSavedCaptures(listOf(capture))
        staleController.analyzeAllSavedCaptures()
        staleController.startReview(unlabeledOnly = false)

        assertEquals(2, calls)
        assertEquals(SWING_LAB_DETECTOR_VERSION, staleStore.dataset.analyses.single().detectorVersion)
        assertNull(staleController.state.value.reviewSession?.current?.label)
        assertEquals(0, staleController.state.value.progressCounts.reviewed)
    }

    @Test
    fun batchCancellationStopsBeforeNextCaptureAndKeepsProgress() = runTest {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var calls = 0
        val controller = controller(
            engine = engine {
                calls++
                entered.complete(Unit)
                release.await()
                result()
            },
            batchStore = RecordingBatchStore()
        )
        controller.setSavedCaptures(listOf(
            savedCapture("newer", 200L),
            savedCapture("older", 100L)
        ))
        val job = async { controller.analyzeAllSavedCaptures() }
        entered.await()

        job.cancel()
        runCatching { job.await() }

        assertEquals(1, calls)
        assertFalse(controller.state.value.batchRunning)
        assertTrue(controller.state.value.batchProgress?.cancelled == true)
    }

    @Test
    fun labelTapAutoSavesAdvancesAndPreviousAllowsRelabeling() = runTest {
        val store = RecordingBatchStore()
        val controller = controller(
            engine = engine {
                result().copy(candidates = listOf(
                    SwingCandidate(1.0, 2.0, 1.5, 0.7),
                    SwingCandidate(3.0, 4.0, 3.5, 0.8),
                    SwingCandidate(5.0, 6.0, 5.5, 0.9)
                ))
            },
            batchStore = store
        )
        controller.setSavedCaptures(listOf(savedCapture("capture", 100L)))
        controller.analyzeAllSavedCaptures()
        controller.startReview(unlabeledOnly = false)
        val savesBeforeLabel = store.saveCount

        controller.labelCurrentReviewItem(SwingLabDeveloperLabel.REAL_SWING)

        assertEquals(savesBeforeLabel + 1, store.saveCount)
        assertEquals(1, controller.state.value.reviewSession?.currentIndex)
        assertEquals(1, controller.state.value.progressCounts.reviewed)

        controller.previousReviewItem()
        assertEquals(SwingLabDeveloperLabel.REAL_SWING,
            controller.state.value.reviewSession?.current?.label)
        controller.labelCurrentReviewItem(SwingLabDeveloperLabel.PRACTICE_SWING)

        assertEquals(1, store.dataset.decisions.size)
        assertEquals("PRACTICE_SWING", store.dataset.decisions.single().label)
        assertEquals(1, controller.state.value.reviewSession?.currentIndex)
        controller.skipReviewItem()
        assertEquals(2, controller.state.value.reviewSession?.currentIndex)
    }

    @Test
    fun optionalNotSwingSubtypeAutoSavesAndDatasetExportUsesPersistedDecision() = runTest {
        val store = RecordingBatchStore()
        var exported: SwingVerifierDatasetManifest? = null
        val exporter = SwingVerifierDatasetExporter { manifest ->
            exported = manifest
            SwingVerifierExportResult("/export", "/export/metadata.json", 1, 0, 10)
        }
        val controller = controller(batchStore = store, verifierExporter = exporter)
        controller.setSavedCaptures(listOf(savedCapture("capture", 100L)))
        controller.analyzeAllSavedCaptures()
        controller.startReview(unlabeledOnly = false)

        controller.labelCurrentReviewItem(
            SwingLabDeveloperLabel.NOT_A_SWING,
            SwingLabNotSwingSubtype.WALKING
        )
        controller.exportSwingVerifierTrainingSet()

        assertEquals("WALKING", store.dataset.decisions.single().notSwingSubtype)
        assertEquals("WALKING", exported!!.samples.single().notSwingSubtype)
        assertEquals("NOT_SWING", exported!!.samples.single().binaryTarget)
        assertEquals(10, controller.state.value.verifierExportResult!!.framesWritten)
    }

    @Test
    fun continueReviewResumesFirstUnlabeledAndProgressCountsRemainAccurate() = runTest {
        val store = RecordingBatchStore()
        val controller = controller(batchStore = store)
        controller.setSavedCaptures(listOf(savedCapture("capture", 100L)))
        controller.analyzeAllSavedCaptures()
        controller.startReview(unlabeledOnly = false)
        controller.labelCurrentReviewItem(SwingLabDeveloperLabel.BAD_DETECTION)
        controller.closeReview()

        controller.continueReview()

        assertEquals(1, controller.state.value.progressCounts.detectedCandidates)
        assertEquals(1, controller.state.value.progressCounts.reviewed)
        assertEquals(0, controller.state.value.progressCounts.remaining)
        assertTrue(controller.state.value.reviewSession?.active == true)
        assertTrue(controller.state.value.reviewSession?.complete == true)
    }

    @Test
    fun reviewAllLabelsThreeCandidatesAtomicallyAndRemainsActiveAtCompletion() = runTest {
        val logs = mutableListOf<String>()
        val controller = controller(
            engine = engine {
                result().copy(candidates = listOf(
                    SwingCandidate(1.0, 2.0, 1.5, 0.7),
                    SwingCandidate(3.0, 4.0, 3.5, 0.8),
                    SwingCandidate(5.0, 6.0, 5.5, 0.9)
                ))
            },
            batchStore = RecordingBatchStore(),
            reviewLog = logs::add
        )
        controller.setSavedCaptures(listOf(savedCapture("capture", 100L)))
        controller.analyzeAllSavedCaptures()

        controller.startReview(unlabeledOnly = false)
        assertTrue(controller.state.value.reviewSession?.active == true)
        assertEquals(0, controller.state.value.reviewSession?.currentIndex)

        controller.labelCurrentReviewItem(SwingLabDeveloperLabel.REAL_SWING)
        assertTrue(controller.state.value.reviewSession?.active == true)
        assertEquals(1, controller.state.value.reviewSession?.currentIndex)
        assertEquals(1, controller.state.value.reviewSession?.current?.candidateIndex)

        controller.labelCurrentReviewItem(SwingLabDeveloperLabel.NOT_A_SWING)
        assertTrue(controller.state.value.reviewSession?.active == true)
        assertEquals(2, controller.state.value.reviewSession?.currentIndex)
        assertEquals(2, controller.state.value.reviewSession?.current?.candidateIndex)

        controller.labelCurrentReviewItem(SwingLabDeveloperLabel.PRACTICE_SWING)
        val complete = requireNotNull(controller.state.value.reviewSession)
        assertTrue(complete.active)
        assertTrue(complete.complete)
        assertEquals(3, complete.items.count { it.label != null })
        assertTrue(logs.any { it.startsWith("REVIEW_OPEN") })
        assertTrue(logs.any { it == "ADVANCE from=2 to=complete reason=label" })
        assertFalse(logs.any { it.startsWith("REVIEW_CLOSE") })
    }

    @Test
    fun reviewAllAdvancesThroughAlreadyLabeledQueueInsteadOfClosing() = runTest {
        val controller = controller(
            engine = engine {
                result().copy(candidates = listOf(
                    SwingCandidate(1.0, 2.0, 1.5, 0.7),
                    SwingCandidate(3.0, 4.0, 3.5, 0.8)
                ))
            },
            batchStore = RecordingBatchStore()
        )
        controller.setSavedCaptures(listOf(savedCapture("capture", 100L)))
        controller.analyzeAllSavedCaptures()
        controller.startReview(unlabeledOnly = false)
        controller.labelCurrentReviewItem(SwingLabDeveloperLabel.REAL_SWING)
        controller.labelCurrentReviewItem(SwingLabDeveloperLabel.PRACTICE_SWING)

        controller.startReview(unlabeledOnly = false)
        controller.labelCurrentReviewItem(SwingLabDeveloperLabel.NOT_A_SWING)

        val review = requireNotNull(controller.state.value.reviewSession)
        assertTrue(review.active)
        assertFalse(review.complete)
        assertEquals(1, review.currentIndex)
        assertEquals(1, review.current?.candidateIndex)
    }

    @Test
    fun appRestartResumesAtFirstPersistedUnlabeledCandidate() = runTest {
        val store = RecordingBatchStore()
        val detector = engine {
            result().copy(candidates = listOf(
                SwingCandidate(1.0, 2.0, 1.5, 0.7),
                SwingCandidate(3.0, 4.0, 3.5, 0.8)
            ))
        }
        val firstController = controller(engine = detector, batchStore = store)
        firstController.setSavedCaptures(listOf(savedCapture("capture", 100L)))
        firstController.analyzeAllSavedCaptures()
        firstController.startReview(unlabeledOnly = false)
        firstController.labelCurrentReviewItem(SwingLabDeveloperLabel.REAL_SWING)

        val restartedController = controller(engine = detector, batchStore = store)
        restartedController.setSavedCaptures(listOf(savedCapture("capture", 100L)))
        restartedController.continueReview()

        assertEquals(1, restartedController.state.value.reviewSession!!.current!!.candidateIndex)
        assertEquals(1, restartedController.state.value.progressCounts.reviewed)
        assertEquals(1, restartedController.state.value.progressCounts.remaining)
    }

    @Test
    fun persistenceFailureDoesNotAdvanceReview() = runTest {
        val store = RecordingBatchStore()
        val controller = controller(batchStore = store)
        controller.setSavedCaptures(listOf(savedCapture("capture", 100L)))
        controller.analyzeAllSavedCaptures()
        controller.startReview(unlabeledOnly = false)
        store.failSaves = true

        controller.labelCurrentReviewItem(SwingLabDeveloperLabel.NOT_A_SWING)

        assertEquals(0, controller.state.value.reviewSession?.currentIndex)
        assertTrue(controller.state.value.reviewSession?.active == true)
        assertFalse(controller.state.value.reviewLabelSaving)
        assertEquals(0, controller.state.value.progressCounts.reviewed)
        assertTrue(controller.state.value.persistenceError.orEmpty().contains("disk full"))
    }

    @Test
    fun missedSwingFlagPersistsAtVideoLevel() = runTest {
        val store = RecordingBatchStore()
        val controller = controller(batchStore = store)
        controller.setSavedCaptures(listOf(savedCapture("capture", 100L)))
        controller.analyzeAllSavedCaptures()

        controller.markMissedSwing("capture")

        assertEquals(1, store.dataset.missedSwings.size)
        assertTrue(store.dataset.missedSwings.single().missedSwing)
        assertEquals("capture", store.dataset.missedSwings.single().captureId)
        assertTrue("capture" in controller.state.value.missedSwingCaptureIds)
    }

    @Test
    fun nextAndPreviousChangePlaybackSourceAndStableIdentity() = runTest {
        val controller = twoCaptureReviewController()
        controller.startReview(unlabeledOnly = false)

        val firstItem = controller.state.value.reviewSession!!.current!!
        val first = swingLabReviewPreview(firstItem) { true }
        val firstPlayerId = swingLabReviewPlayerIdentity(
            firstItem, first, SwingLabReviewPreviewMode.FACE_ON, SwingLabReviewCameraRole.FACE_ON
        )
        controller.skipReviewItem()
        val secondItem = controller.state.value.reviewSession!!.current!!
        val second = swingLabReviewPreview(secondItem) { true }
        val secondPlayerId = swingLabReviewPlayerIdentity(
            secondItem, second, SwingLabReviewPreviewMode.FACE_ON, SwingLabReviewCameraRole.FACE_ON
        )
        controller.previousReviewItem()
        val previousItem = controller.state.value.reviewSession!!.current!!
        val previous = swingLabReviewPreview(previousItem) { true }
        val previousPlayerId = swingLabReviewPlayerIdentity(
            previousItem, previous, SwingLabReviewPreviewMode.FACE_ON, SwingLabReviewCameraRole.FACE_ON
        )

        assertEquals("/videos/A-face.mp4", first.localPath)
        assertEquals("/videos/B-face.mp4", second.localPath)
        assertTrue(first.stableId != second.stableId)
        assertTrue(firstPlayerId != secondPlayerId)
        assertEquals(firstPlayerId, previousPlayerId)
        assertEquals(first.stableId, previous.stableId)
        assertEquals(first.localPath, previous.localPath)
    }

    @Test
    fun labelAutoAdvanceLoadsNextCapturePlayback() = runTest {
        val controller = twoCaptureReviewController()
        controller.startReview(unlabeledOnly = false)
        val firstItem = controller.state.value.reviewSession!!.current!!
        val firstPreview = swingLabReviewPreview(firstItem) { true }
        val firstId = swingLabReviewPlayerIdentity(
            firstItem, firstPreview, SwingLabReviewPreviewMode.FACE_ON, SwingLabReviewCameraRole.FACE_ON
        )

        controller.labelCurrentReviewItem(SwingLabDeveloperLabel.REAL_SWING)

        val current = controller.state.value.reviewSession!!.current!!
        assertEquals("B", current.captureId)
        val currentPreview = swingLabReviewPreview(current) { true }
        assertEquals("/videos/B-face.mp4", currentPreview.localPath)
        assertTrue(firstId != swingLabReviewPlayerIdentity(
            current, currentPreview, SwingLabReviewPreviewMode.FACE_ON, SwingLabReviewCameraRole.FACE_ON
        ))
    }

    @Test
    fun candidatesInSameCaptureHaveDistinctRangesAndPlayerKeys() = runTest {
        val controller = controller(
            engine = engine {
                result().copy(candidates = listOf(
                    SwingCandidate(0.2, 1.0, 0.5, 0.7),
                    SwingCandidate(8.5, 9.8, 9.0, 0.8)
                ))
            },
            batchStore = RecordingBatchStore()
        )
        controller.setSavedCaptures(listOf(savedCapture("A", 200L)))
        controller.analyzeAllSavedCaptures()
        controller.startReview(unlabeledOnly = false)
        val first = swingLabReviewPreview(controller.state.value.reviewSession!!.current!!) { true }
        val firstItem = controller.state.value.reviewSession!!.current!!
        val firstPlayerId = swingLabReviewPlayerIdentity(
            firstItem, first, SwingLabReviewPreviewMode.FACE_ON, SwingLabReviewCameraRole.FACE_ON
        )
        controller.skipReviewItem()
        val secondItem = controller.state.value.reviewSession!!.current!!
        val second = swingLabReviewPreview(secondItem) { true }
        val secondPlayerId = swingLabReviewPlayerIdentity(
            secondItem, second, SwingLabReviewPreviewMode.FACE_ON, SwingLabReviewCameraRole.FACE_ON
        )

        assertEquals(0.0, first.startSeconds, 0.0)
        assertEquals(1.8, first.endSeconds, 0.0)
        assertEquals(8.0, second.startSeconds, 0.0)
        assertEquals(10.0, second.endSeconds, 0.0)
        assertTrue(first.stableId != second.stableId)
        assertTrue(firstPlayerId != secondPlayerId)
    }

    @Test
    fun playerIdentityIncludesCameraModeRoleSourceAndRange() = runTest {
        val controller = twoCaptureReviewController()
        controller.startReview(unlabeledOnly = false)
        val item = controller.state.value.reviewSession!!.current!!.copy(
            dtlDurationSeconds = 12.0,
            dtlVideoIdentity = "A-dtl-identity"
        )
        val face = swingLabReviewPreview(item) { true }
        val dtl = requireNotNull(swingLabDtlReviewPreview(item) { true })

        val faceOnly = swingLabReviewPlayerIdentity(
            item, face, SwingLabReviewPreviewMode.FACE_ON, SwingLabReviewCameraRole.FACE_ON
        )
        val dtlOnly = swingLabReviewPlayerIdentity(
            item, dtl, SwingLabReviewPreviewMode.DTL, SwingLabReviewCameraRole.DTL
        )
        val bothFace = swingLabReviewPlayerIdentity(
            item, face, SwingLabReviewPreviewMode.BOTH, SwingLabReviewCameraRole.FACE_ON
        )
        val bothDtl = swingLabReviewPlayerIdentity(
            item, dtl, SwingLabReviewPreviewMode.BOTH, SwingLabReviewCameraRole.DTL
        )
        val changedPath = swingLabReviewPlayerIdentity(
            item,
            face.copy(localPath = "/different/source.mp4"),
            SwingLabReviewPreviewMode.FACE_ON,
            SwingLabReviewCameraRole.FACE_ON
        )

        assertEquals(4, setOf(faceOnly, dtlOnly, bothFace, bothDtl).size)
        assertTrue(faceOnly != changedPath)
        assertTrue(faceOnly.contains(item.faceVideoIdentity))
        assertTrue(dtlOnly.contains(requireNotNull(item.dtlVideoIdentity)))
        assertTrue(faceOnly.contains(face.startSeconds.toString()))
        assertTrue(faceOnly.contains(face.endSeconds.toString()))
    }

    @Test
    fun missingDtlLeavesFaceOnPreviewUsable() = runTest {
        val controller = twoCaptureReviewController()
        controller.startReview(unlabeledOnly = false)
        val item = controller.state.value.reviewSession!!.current!!.copy(
            dtlPath = null,
            dtlDurationSeconds = null,
            dtlVideoIdentity = null
        )

        assertTrue(swingLabReviewPreview(item) { true }.available)
        assertNull(swingLabDtlReviewPreview(item) { true })
    }

    @Test
    fun onlyExplicitCloseDeactivatesSessionAndLogsReason() = runTest {
        val logs = mutableListOf<String>()
        val controller = controller(reviewLog = logs::add)
        controller.setSavedCaptures(listOf(savedCapture("capture", 100L)))
        controller.analyzeAllSavedCaptures()
        controller.startReview(unlabeledOnly = false)

        controller.closeReview("user_back")

        assertFalse(requireNotNull(controller.state.value.reviewSession).active)
        assertTrue(logs.any { it.startsWith("REVIEW_CLOSE reason=user_back") })
    }

    @Test
    fun missingCurrentSourceIsUnavailableAndNeverFallsBackToPriorVideo() = runTest {
        val controller = twoCaptureReviewController()
        controller.startReview(unlabeledOnly = false)
        val first = swingLabReviewPreview(controller.state.value.reviewSession!!.current!!) { true }
        controller.skipReviewItem()
        val second = swingLabReviewPreview(controller.state.value.reviewSession!!.current!!) {
            it != "/videos/B-face.mp4"
        }

        assertTrue(first.available)
        assertFalse(second.available)
        assertEquals("/videos/B-face.mp4", second.localPath)
        assertTrue(second.localPath != first.localPath)
    }

    @Test
    fun continueAndReviewFiltersOpenPlaybackForCorrectUnlabeledSource() = runTest {
        val controller = twoCaptureReviewController()
        controller.startReview(unlabeledOnly = false)
        controller.labelCurrentReviewItem(SwingLabDeveloperLabel.NOT_A_SWING)
        controller.closeReview()

        controller.continueReview()
        val continued = controller.state.value.reviewSession!!.current!!
        assertEquals("B", continued.captureId)
        assertEquals("/videos/B-face.mp4", swingLabReviewPreview(continued) { true }.localPath)

        controller.startReview(unlabeledOnly = false)
        assertEquals("A", controller.state.value.reviewSession!!.current!!.captureId)
        controller.startReview(unlabeledOnly = true)
        assertEquals("B", controller.state.value.reviewSession!!.current!!.captureId)
    }

    private fun controller(
        importer: SwingLabVideoImporter = SwingLabVideoImporter { testVideo() },
        engine: SwingDetectionEngine = engine { result() },
        store: SwingLabLabelStore = SwingLabLabelStore { },
        batchStore: SwingLabBatchStore = InMemorySwingLabBatchStore(),
        verifierExporter: SwingVerifierDatasetExporter? = null,
        reviewLog: (String) -> Unit = {}
    ) = SwingDetectionLabController(
        importer = importer,
        detectionEngine = engine,
        labelStore = store,
        batchStore = batchStore,
        verifierExporter = verifierExporter,
        reviewLog = reviewLog,
        now = { "2026-09-02T12:00:00Z" }
    )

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

    private fun savedCapture(id: String, capturedAtMillis: Long) = SwingLabSavedCapture(
        captureId = id,
        capturedAtMillis = capturedAtMillis,
        facePath = "/videos/$id-face.mp4",
        dtlPath = "/videos/$id-dtl.mp4",
        faceAvailable = true,
        dtlAvailable = true,
        faceBytes = 100,
        dtlBytes = 110,
        faceDurationSeconds = 12.0,
        faceRecordingStartedAtSeconds = 1000.125,
        dtlRecordingStartedAtSeconds = 1000.1,
        faceVideoIdentity = "$id-face-identity",
        dtlVideoIdentity = "$id-dtl-identity"
    )

    private suspend fun twoCaptureReviewController(): SwingDetectionLabController {
        val controller = controller(
            engine = engine { video ->
                result().copy(
                    candidates = listOf(SwingCandidate(2.0, 4.0, 3.0, 0.8)),
                    sourceVideoId = video.id
                )
            },
            batchStore = RecordingBatchStore()
        )
        controller.setSavedCaptures(listOf(
            savedCapture("B", 100L),
            savedCapture("A", 200L)
        ))
        controller.analyzeAllSavedCaptures()
        return controller
    }

    private class RecordingBatchStore(
        initial: SwingLabBatchDataset = SwingLabBatchDataset()
    ) : SwingLabBatchStore {
        var dataset = initial
        var saveCount = 0
        var failSaves = false
        override suspend fun load() = dataset
        override suspend fun save(dataset: SwingLabBatchDataset) {
            if (failSaves) error("disk full")
            this.dataset = dataset
            saveCount++
        }
    }
}
