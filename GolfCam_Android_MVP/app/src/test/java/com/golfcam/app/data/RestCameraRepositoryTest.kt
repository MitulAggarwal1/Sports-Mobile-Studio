package com.golfcam.app.data

import com.golfcam.app.data.settings.GolfCamSettings
import java.io.File
import java.io.IOException
import kotlin.io.path.createTempDirectory
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class RestCameraRepositoryTest {
    @Test
    fun bothCamerasHealthyAndReady() = runTest {
        val cameras = repository(FakeClient(), FakeClient("dtl")).discover()
        assertEquals(2, cameras.size)
        assertTrue(cameras.all { it.ready })
    }

    @Test
    fun manualStartUsesBothStartEndpointsAndNeverLegacyTenSecondRecord() = runTest {
        var faceStarts = 0
        var dtlStarts = 0
        var legacyCalls = 0
        val face = FakeClient(
            startBlock = { faceStarts++; accepted() },
            legacyRecordBlock = { legacyCalls++; accepted() }
        )
        val dtl = FakeClient(
            "dtl",
            startBlock = { dtlStarts++; accepted() },
            legacyRecordBlock = { legacyCalls++; accepted() }
        )

        repository(face, dtl).startRecording()

        assertEquals(1, faceStarts)
        assertEquals(1, dtlStarts)
        assertEquals(0, legacyCalls)
    }

    @Test
    fun directCameraBusyDuringStartIsRetriedWithSmallBound() = runTest {
        var attempts = 0
        val waits = mutableListOf<Long>()
        val face = FakeClient(startBlock = {
            attempts++
            if (attempts < 3) ApiResult(409, null, "camera_busy") else accepted()
        })
        val repository = repository(face, FakeClient("dtl"), delays = waits)

        repository.startRecording()

        assertEquals(3, attempts)
        assertEquals(listOf(500L, 500L), waits)
    }

    @Test
    fun oneCameraStartFailureStopsTheCameraThatStarted() = runTest {
        var faceStops = 0
        val face = FakeClient(stopBlock = { faceStops++; accepted() })
        val dtl = FakeClient("dtl", startBlock = {
            ApiResult(409, RecordResponse(false, message = "already recording"))
        })

        val error = runCatching { repository(face, dtl).startRecording() }.exceptionOrNull()

        assertTrue(error?.message.orEmpty().contains("rejected"))
        assertEquals(1, faceStops)
    }

    @Test
    fun stopRequestsBothCamerasAndSurfacesPartialFailureAfterRetries() = runTest {
        var faceStops = 0
        var dtlStops = 0
        val face = FakeClient(stopBlock = { faceStops++; accepted() })
        val dtl = FakeClient("dtl", stopBlock = {
            dtlStops++
            ApiResult(500, RecordResponse(false, message = "encoder unresponsive"))
        })
        val repository = repository(face, dtl)
        repository.startRecording()

        val error = runCatching { repository.stopRecording() }.exceptionOrNull()

        assertEquals(1, faceStops)
        assertEquals(3, dtlStops)
        assertTrue(error?.message.orEmpty().contains("partial stop"))
        assertTrue(error?.message.orEmpty().contains("DTL"))
    }

    @Test
    fun stopTransportFailureCannotCancelOtherCameraStop() = runTest {
        var faceStops = 0
        var dtlStops = 0
        val face = FakeClient(stopBlock = {
            faceStops++
            throw IOException("connection lost")
        })
        val dtl = FakeClient("dtl", stopBlock = { dtlStops++; accepted() })
        val repository = repository(face, dtl)
        repository.startRecording()

        val error = runCatching { repository.stopRecording() }.exceptionOrNull()

        assertEquals(3, faceStops)
        assertEquals(1, dtlStops)
        assertTrue(error?.message.orEmpty().contains("partial stop"))
        assertTrue(error?.message.orEmpty().contains("connection lost"))
    }

    @Test
    fun downloadBeginsOnlyAfterStopAndRunsForBothCamerasConcurrently() = runTest {
        val downloadTimes = mutableMapOf<String, Long>()
        var stopCompleted = false
        fun client(role: String) = FakeClient(
            role,
            stopBlock = { stopCompleted = true; accepted() },
            downloadBlock = { target, _, _ ->
                assertTrue(stopCompleted)
                downloadTimes[role] = testScheduler.currentTime
                delay(100)
                videoResult(target)
            }
        )
        val repository = repository(client("face"), client("dtl"))

        repository.startRecording()
        val session = repository.stopRecording()

        assertEquals(downloadTimes["face"], downloadTimes["dtl"])
        assertTrue(File(java.net.URI(session.faceVideoUrl)).isFile)
        assertTrue(File(java.net.URI(session.dtlVideoUrl)).isFile)
    }

    @Test
    fun completedCapturePersistsPreciseRecordingStartTimestamps() = runTest {
        val root = createTempDirectory("golfcam-manual-timing").toFile()
        val face = FakeClient(startedAt = 1004.3468504)
        val dtl = FakeClient("dtl", startedAt = 1004.3387105)
        val repository = repository(face, dtl, root)

        repository.startRecording()
        val session = repository.stopRecording()
        val reloaded = LocalCaptureBank(root).listCaptures().single().session

        assertEquals(1004.3468504, session.faceRecordingStartedAtSeconds!!, 0.0)
        assertEquals(1004.3387105, session.dtlRecordingStartedAtSeconds!!, 0.0)
        assertEquals(session.faceRecordingStartedAtSeconds, reloaded.faceRecordingStartedAtSeconds)
        assertEquals(session.dtlRecordingStartedAtSeconds, reloaded.dtlRecordingStartedAtSeconds)
    }

    @Test
    fun undersizedPostStopDownloadIsRejectedAndPartialsAreDeleted() = runTest {
        val root = createTempDirectory("golfcam-small-download").toFile()
        var downloads = 0
        val face = FakeClient(downloadBlock = { target, _, _ ->
            downloads++
            target.writeBytes(ByteArray(99_999))
            DownloadResult(99_999, 99_999)
        })
        val repository = repository(face, FakeClient("dtl"), root)
        repository.startRecording()

        val error = runCatching { repository.stopRecording() }.exceptionOrNull()

        assertNotNull(error)
        assertEquals(1, downloads)
        assertTrue(root.walkTopDown().none { it.extension == "part" || it.extension == "mp4" })
    }

    @Test
    fun transientPostStopDownloadUsesExistingRetryBackoff() = runTest {
        var attempts = 0
        val waits = mutableListOf<Long>()
        val face = FakeClient(downloadBlock = { target, _, _ ->
            attempts++
            if (attempts <= 3) throw IOException("connection reset")
            videoResult(target)
        })
        val repository = repository(face, FakeClient("dtl"), delays = waits)
        repository.startRecording()

        val session = repository.stopRecording()

        assertEquals(4, attempts)
        assertTrue(waits.containsAll(listOf(1_000L, 2_000L, 4_000L)))
        assertTrue(File(java.net.URI(session.faceVideoUrl)).isFile)
    }

    @Test
    fun duplicateManualStartIsRejectedUntilStopCompletes() = runTest {
        val repository = repository(FakeClient(), FakeClient("dtl"))
        repository.startRecording()

        val duplicate = runCatching { repository.startRecording() }.exceptionOrNull()

        assertEquals("Capture already in progress", duplicate?.message)
        repository.stopRecording()
        repository.startRecording()
    }

    @Test
    fun cancellationDuringStartRunsBestEffortDualStopCleanup() = runTest {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var stops = 0
        val face = FakeClient(
            startBlock = { entered.complete(Unit); release.await(); accepted() },
            stopBlock = { stops++; accepted() }
        )
        val dtl = FakeClient("dtl", stopBlock = { stops++; accepted() })
        val repository = repository(face, dtl)
        val start = async { repository.startRecording() }
        entered.await()

        start.cancel()
        release.complete(Unit)
        runCatching { start.await() }

        assertEquals(2, stops)
    }

    private fun repository(
        face: RestCameraClient,
        dtl: RestCameraClient,
        root: File = createTempDirectory("golfcam-rest-test").toFile(),
        delays: MutableList<Long>? = null
    ) = RestCameraRepository(
        root,
        GolfCamSettings(),
        FixedFactory(face, dtl),
        pollIntervalMs = 10,
        captureTimeoutMs = 2_000,
        delayFunction = { value -> delays?.add(value) ?: delay(value) },
        captureIdProvider = { "test-capture" },
        logger = NOOP_LOGGER
    )

    private class FixedFactory(
        private val face: RestCameraClient,
        private val dtl: RestCameraClient
    ) : RestCameraClientFactory {
        override fun create(baseUrl: String) = when (baseUrl) {
            GolfCamSettings.DEFAULT_FACE_URL -> face
            GolfCamSettings.DEFAULT_DTL_URL -> dtl
            else -> error("Unexpected test camera endpoint")
        }
    }

    private class FakeClient(
        private val role: String = "face",
        private val startedAt: Double = if (role == "face") 1000.01 else 1000.0,
        private val startBlock: suspend () -> ApiResult<RecordResponse> = { accepted() },
        private val stopBlock: suspend () -> ApiResult<RecordResponse> = { accepted() },
        private val legacyRecordBlock: suspend () -> ApiResult<RecordResponse> = { accepted() },
        private val downloadBlock: suspend (File, com.golfcam.app.domain.CameraRole, Int) -> DownloadResult =
            { target, _, _ -> videoResult(target) }
    ) : RestCameraClient {
        private var state = "ready"

        override suspend fun health() = ApiResult(200, HealthResponse("1.0", "golfcam", true, role))
        override suspend fun status() = ApiResult(
            200,
            StatusResponse(
                role = role,
                state = state,
                latestAvailable = state == "ready",
                recordingStartedAt = startedAt,
                recordingFinishedAt = if (state == "ready") 1020.0 else null
            )
        )
        override suspend fun recordStart(): ApiResult<RecordResponse> =
            startBlock().also { if (it.code == 202 && it.body?.accepted == true) state = "recording" }
        override suspend fun recordStop(): ApiResult<RecordResponse> =
            stopBlock().also { if (it.successful && it.body?.accepted == true) state = "ready" }
        override suspend fun record(request: RecordRequest) = legacyRecordBlock()
        override suspend fun latest() = ApiResult(200, LatestResponse(true))
        override suspend fun downloadLatest(
            target: File,
            role: com.golfcam.app.domain.CameraRole,
            attempt: Int
        ) = downloadBlock(target, role, attempt)
        override suspend fun reset() = ApiResult(200, Unit)
    }

    companion object {
        private val NOOP_LOGGER = object : CameraLogger {
            override fun debug(message: String) = Unit
            override fun error(message: String, error: Throwable) = Unit
        }

        private fun accepted() = ApiResult(202, RecordResponse(accepted = true))

        private fun videoResult(target: File): DownloadResult {
            target.writeBytes(ByteArray(120_000))
            return DownloadResult(120_000, 120_000)
        }
    }
}
