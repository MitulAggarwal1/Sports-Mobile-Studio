package com.golfcam.app.data

import com.golfcam.app.data.settings.GolfCamSettings
import com.golfcam.app.domain.CameraRole
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.IOException
import kotlin.io.path.createTempDirectory

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class RestCameraRepositoryTest {
    @Test
    fun bothCamerasHealthyAndReady() = runTest {
        val repository = repository(FakeClient(), FakeClient(role = "dtl"))

        val cameras = repository.discover()

        assertEquals(2, cameras.size)
        assertTrue(cameras.all { it.ready })
    }

    @Test
    fun oneCameraOfflineLeavesRecordDisabled() = runTest {
        val offline = FakeClient(
            healthBlock = { error("Connection refused") },
            role = "dtl"
        )

        val cameras = repository(FakeClient(), offline).discover()

        assertTrue(cameras.first { it.role == CameraRole.FACE }.ready)
        assertFalse(cameras.first { it.role == CameraRole.DTL }.ready)
    }

    @Test
    fun oneRecordRequestRejectedStopsCapture() = runTest {
        val rejected = FakeClient(
            role = "dtl",
            recordBlock = { ApiResult(202, RecordResponse(accepted = false)) }
        )

        val error = runCatching {
            repository(FakeClient(), rejected).startRecording(10)
        }.exceptionOrNull()

        assertNotNull(error)
        assertTrue(error!!.message.orEmpty().contains("rejected"))
    }

    @Test
    fun recordRequestUsesRequiredTenSecondDuration() = runTest {
        val durations = mutableListOf<Long>()
        fun client(role: String) = FakeClient(
            role = role,
            recordBlock = { request ->
                durations += request.durationMs
                ApiResult(202, RecordResponse(accepted = true))
            }
        )

        repository(client("face"), client("dtl")).startRecording(3)

        assertEquals(listOf(10_000L, 10_000L), durations.sorted())
    }

    @Test
    fun cameraBusyAfterPreviewIsRetriedWithSmallBound() = runTest {
        var attempts = 0
        val waits = mutableListOf<Long>()
        val busyThenReady = FakeClient(
            recordBlock = {
                attempts++
                if (attempts < 3) {
                    ApiResult(409, null, "{\"error\":\"camera_busy\"}")
                } else {
                    ApiResult(202, RecordResponse(accepted = true))
                }
            }
        )
        val repository = RestCameraRepository(
            capturesRoot = createTempDirectory("golfcam-preview-release").toFile(),
            settings = GolfCamSettings(),
            clientFactory = FixedFactory(busyThenReady, FakeClient(role = "dtl")),
            pollIntervalMs = 10,
            delayFunction = { waits += it },
            captureIdProvider = { "preview-release" },
            logger = NOOP_LOGGER
        )

        repository.startRecording(10)

        assertEquals(3, attempts)
        assertEquals(listOf(500L, 500L), waits)
    }

    @Test
    fun oneCameraEnteringErrorStopsBeforeDownload() = runTest {
        var downloads = 0
        val failed = FakeClient(
            role = "dtl",
            statusBlock = {
                ApiResult(200, StatusResponse("dtl", "error", error = "encoder failed"))
            },
            downloadBlock = { target, _, _ ->
                downloads++
                videoResult(target)
            }
        )

        val error = runCatching {
            repository(FakeClient(), failed).startRecording(10)
        }.exceptionOrNull()

        assertNotNull(error)
        assertTrue(error!!.message.orEmpty().contains("encoder failed"))
        assertEquals(0, downloads)
    }

    @Test
    fun asynchronousCameraResourceBusyResetsBothAndRetriesDualStartOnce() = runTest {
        var faceStatuses = 0
        var faceRecords = 0
        var dtlRecords = 0
        var faceResets = 0
        var dtlResets = 0
        val waits = mutableListOf<Long>()
        val face = FakeClient(
            statusBlock = {
                faceStatuses++
                if (faceStatuses == 1) {
                    ApiResult(
                        200,
                        StatusResponse(
                            "face",
                            "error",
                            error = "libcamera: Device or resource busy"
                        )
                    )
                } else {
                    ApiResult(200, StatusResponse("face", "ready", latestAvailable = true))
                }
            },
            recordBlock = {
                faceRecords++
                ApiResult(202, RecordResponse(accepted = true))
            },
            resetBlock = {
                faceResets++
                ApiResult(200, Unit)
            }
        )
        val dtl = FakeClient(
            role = "dtl",
            recordBlock = {
                dtlRecords++
                ApiResult(202, RecordResponse(accepted = true))
            },
            resetBlock = {
                dtlResets++
                ApiResult(200, Unit)
            }
        )
        val repository = RestCameraRepository(
            capturesRoot = createTempDirectory("golfcam-async-busy").toFile(),
            settings = GolfCamSettings(),
            clientFactory = FixedFactory(face, dtl),
            pollIntervalMs = 10,
            delayFunction = { waits += it },
            captureIdProvider = { "async-busy-recovered" },
            logger = NOOP_LOGGER
        )

        repository.startRecording(10)

        assertEquals(2, faceRecords)
        assertEquals(2, dtlRecords)
        assertEquals(1, faceResets)
        assertEquals(1, dtlResets)
        assertTrue(waits.contains(1_500L))
    }

    @Test
    fun persistentAsynchronousCameraBusyStopsAfterOneDualRetry() = runTest {
        var faceRecords = 0
        var dtlRecords = 0
        var resets = 0
        val face = FakeClient(
            statusBlock = {
                ApiResult(
                    200,
                    StatusResponse(
                        "face",
                        "error",
                        error = "V4L2: Device or resource busy"
                    )
                )
            },
            recordBlock = {
                faceRecords++
                ApiResult(202, RecordResponse(accepted = true))
            },
            resetBlock = {
                resets++
                ApiResult(200, Unit)
            }
        )
        val dtl = FakeClient(
            role = "dtl",
            recordBlock = {
                dtlRecords++
                ApiResult(202, RecordResponse(accepted = true))
            },
            resetBlock = {
                resets++
                ApiResult(200, Unit)
            }
        )

        val error = runCatching {
            repository(face, dtl).startRecording(10)
        }.exceptionOrNull()

        assertNotNull(error)
        assertTrue(error!!.message.orEmpty().contains("resource busy", ignoreCase = true))
        assertEquals(2, faceRecords)
        assertEquals(2, dtlRecords)
        assertEquals(2, resets)
    }

    @Test
    fun downloadsBothVideosConcurrently() = runTest {
        val starts = mutableMapOf<String, Long>()
        fun client(role: String) = FakeClient(
            role = role,
            downloadBlock = { target, _, _ ->
                starts[role] = testScheduler.currentTime
                delay(100)
                videoResult(target)
            }
        )

        val session = repository(client("face"), client("dtl")).startRecording(10)

        assertEquals(starts["face"], starts["dtl"])
        assertTrue(File(java.net.URI(session.faceVideoUrl)).length() >= 100_000)
        assertTrue(File(java.net.URI(session.dtlVideoUrl)).length() >= 100_000)
    }

    @Test
    fun downloadedCapturePreservesBothRecordingStartedAtValues() = runTest {
        val root = createTempDirectory("golfcam-timed-capture").toFile()
        fun client(role: String, startedAt: Double) = FakeClient(
            role = role,
            statusBlock = {
                ApiResult(
                    200,
                    StatusResponse(
                        role = role,
                        state = "ready",
                        latestAvailable = true,
                        recordingStartedAt = startedAt
                    )
                )
            }
        )

        val session = repository(
            client("face", 1004.3468504),
            client("dtl", 1004.3387105),
            root
        ).startRecording(10)
        val reloaded = LocalCaptureBank(root).listCaptures().single().session

        assertEquals(1004.3468504, session.faceRecordingStartedAtSeconds!!, 0.0)
        assertEquals(1004.3387105, session.dtlRecordingStartedAtSeconds!!, 0.0)
        assertEquals(session.faceRecordingStartedAtSeconds, reloaded.faceRecordingStartedAtSeconds)
        assertEquals(session.dtlRecordingStartedAtSeconds, reloaded.dtlRecordingStartedAtSeconds)
    }

    @Test
    fun undersizedDownloadIsRejectedAndPartialFilesAreDeleted() = runTest {
        val root = createTempDirectory("golfcam-rest-test").toFile()
        var attempts = 0
        val small = FakeClient(
            downloadBlock = { target, _, _ ->
                attempts++
                target.writeBytes(ByteArray(99_999))
                DownloadResult(99_999, 99_999)
            }
        )
        val repository = repository(small, FakeClient(role = "dtl"), root)

        val error = runCatching { repository.startRecording(10) }.exceptionOrNull()

        assertNotNull(error)
        assertEquals(1, attempts)
        assertTrue(root.walkTopDown().none { it.extension == "part" || it.extension == "mp4" })
    }

    @Test
    fun transientDownloadIsRetriedWithExponentialBackoff() = runTest {
        var attempts = 0
        val backoffs = mutableListOf<Long>()
        val flaky = FakeClient(
            downloadBlock = { target, _, _ ->
                attempts++
                if (attempts <= 3) throw IOException("connection reset")
                videoResult(target)
            }
        )
        val repository = RestCameraRepository(
            capturesRoot = createTempDirectory("golfcam-rest-retry").toFile(),
            settings = GolfCamSettings(),
            clientFactory = FixedFactory(flaky, FakeClient(role = "dtl")),
            pollIntervalMs = 10,
            delayFunction = { backoffs += it },
            captureIdProvider = { "retry-capture" },
            logger = NOOP_LOGGER
        )

        val session = repository.startRecording(10)

        assertEquals(4, attempts)
        assertEquals(listOf(1_000L, 2_000L, 4_000L), backoffs)
        assertTrue(File(java.net.URI(session.faceVideoUrl)).isFile)
    }

    @Test
    fun pollingCallsForEachCameraNeverOverlap() = runTest {
        fun pollingClient(role: String): Pair<FakeClient, () -> Int> {
            var active = 0
            var maximum = 0
            var calls = 0
            val client = FakeClient(
                role = role,
                statusBlock = {
                    active++
                    maximum = maxOf(maximum, active)
                    delay(20)
                    active--
                    calls++
                    ApiResult(
                        200,
                        StatusResponse(role, if (calls < 3) "recording" else "ready", calls >= 3)
                    )
                }
            )
            return client to { maximum }
        }
        val (face, faceMaximum) = pollingClient("face")
        val (dtl, dtlMaximum) = pollingClient("dtl")

        repository(face, dtl).startRecording(10)

        assertEquals(1, faceMaximum())
        assertEquals(1, dtlMaximum())
    }

    @Test
    fun duplicateCaptureRequestIsRejected() = runTest {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val face = FakeClient(
            recordBlock = {
                entered.complete(Unit)
                release.await()
                ApiResult(202, RecordResponse(accepted = true))
            }
        )
        val repository = repository(face, FakeClient(role = "dtl"))
        val first = async { repository.startRecording(10) }
        entered.await()

        val duplicateError = runCatching { repository.startRecording(10) }.exceptionOrNull()

        assertEquals("Capture already in progress", duplicateError?.message)
        release.complete(Unit)
        first.await()
    }

    @Test
    fun pollingTimeoutStopsCapture() = runTest {
        val recording = FakeClient(
            statusBlock = { ApiResult(200, StatusResponse("face", "recording")) }
        )
        val recordingDtl = FakeClient(
            role = "dtl",
            statusBlock = { ApiResult(200, StatusResponse("dtl", "recording")) }
        )
        val repository = RestCameraRepository(
            capturesRoot = createTempDirectory("golfcam-rest-timeout").toFile(),
            settings = GolfCamSettings(),
            clientFactory = FixedFactory(recording, recordingDtl),
            pollIntervalMs = 500,
            captureTimeoutMs = 2_000,
            logger = NOOP_LOGGER
        )

        val error = runCatching { repository.startRecording(10) }.exceptionOrNull()

        assertNotNull(error)
        assertTrue(error!!.message.orEmpty().contains("Polling failed"))
    }

    private fun repository(
        face: RestCameraClient,
        dtl: RestCameraClient,
        root: File = createTempDirectory("golfcam-rest-test").toFile()
    ) = RestCameraRepository(
        root,
        GolfCamSettings(),
        FixedFactory(face, dtl),
        pollIntervalMs = 10,
        captureIdProvider = { "test-capture" },
        logger = NOOP_LOGGER
    )

    private class FixedFactory(
        private val face: RestCameraClient,
        private val dtl: RestCameraClient
    ) : RestCameraClientFactory {
        override fun create(baseUrl: String) =
            if (baseUrl.contains("119")) face else dtl
    }

    private class FakeClient(
        private val role: String = "face",
        private val healthBlock: suspend () -> ApiResult<HealthResponse> = {
            ApiResult(200, HealthResponse("1.0", "golfcam1", true, role))
        },
        private val statusBlock: suspend () -> ApiResult<StatusResponse> = {
            ApiResult(200, StatusResponse(role, "ready", latestAvailable = true))
        },
        private val recordBlock: suspend (RecordRequest) -> ApiResult<RecordResponse> = {
            ApiResult(202, RecordResponse(accepted = true))
        },
        private val resetBlock: suspend () -> ApiResult<Unit> = {
            ApiResult(200, Unit)
        },
        private val downloadBlock: suspend (File, CameraRole, Int) -> DownloadResult =
            { target, _, _ -> videoResult(target) }
    ) : RestCameraClient {
        override suspend fun health() = healthBlock()
        override suspend fun status() = statusBlock()
        override suspend fun record(request: RecordRequest) = recordBlock(request)
        override suspend fun latest() = ApiResult(200, LatestResponse(latestAvailable = true))
        override suspend fun downloadLatest(target: File, role: CameraRole, attempt: Int) =
            downloadBlock(target, role, attempt)
        override suspend fun reset() = resetBlock()
    }

    companion object {
        private val NOOP_LOGGER = object : CameraLogger {
            override fun debug(message: String) = Unit
            override fun error(message: String, error: Throwable) = Unit
        }

        private fun videoResult(target: File): DownloadResult {
            target.writeBytes(ByteArray(120_000))
            return DownloadResult(120_000, 120_000)
        }
    }
}
