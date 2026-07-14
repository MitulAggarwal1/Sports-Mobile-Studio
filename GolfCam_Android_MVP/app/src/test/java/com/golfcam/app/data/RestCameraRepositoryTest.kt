package com.golfcam.app.data

import com.golfcam.app.data.settings.GolfCamSettings
import com.golfcam.app.domain.CameraRole
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import java.io.File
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
    fun oneCameraEnteringErrorStopsBeforeDownload() = runTest {
        var downloads = 0
        val failed = FakeClient(
            role = "dtl",
            statusBlock = {
                ApiResult(200, StatusResponse("dtl", "error", error = "encoder failed"))
            },
            downloadBlock = {
                downloads++
                videoResult()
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
    fun downloadsBothVideosConcurrently() = runTest {
        val starts = mutableMapOf<String, Long>()
        fun client(role: String) = FakeClient(
            role = role,
            downloadBlock = {
                starts[role] = testScheduler.currentTime
                delay(100)
                videoResult()
            }
        )

        val session = repository(client("face"), client("dtl")).startRecording(10)

        assertEquals(starts["face"], starts["dtl"])
        assertTrue(File(java.net.URI(session.faceVideoUrl)).length() >= 100_000)
        assertTrue(File(java.net.URI(session.dtlVideoUrl)).length() >= 100_000)
    }

    @Test
    fun undersizedDownloadIsRejectedAndPartialFilesAreDeleted() = runTest {
        val root = createTempDirectory("golfcam-rest-test").toFile()
        val small = FakeClient(
            downloadBlock = {
                ApiResult(200, ByteArray(99_999).toResponseBody(VIDEO_TYPE))
            }
        )
        val repository = repository(small, FakeClient(role = "dtl"), root)

        val error = runCatching { repository.startRecording(10) }.exceptionOrNull()

        assertNotNull(error)
        assertTrue(root.walkTopDown().none { it.extension == "part" || it.extension == "mp4" })
    }

    @Test
    fun transientDownloadIsRetriedWithExponentialBackoff() = runTest {
        var attempts = 0
        val backoffs = mutableListOf<Long>()
        val flaky = FakeClient(
            downloadBlock = {
                attempts++
                if (attempts <= 3) error("connection reset")
                videoResult()
            }
        )
        val repository = RestCameraRepository(
            capturesRoot = createTempDirectory("golfcam-rest-retry").toFile(),
            settings = GolfCamSettings(),
            clientFactory = FixedFactory(flaky, FakeClient(role = "dtl")),
            pollIntervalMs = 10,
            delayFunction = { backoffs += it },
            captureIdProvider = { "retry-capture" }
        )

        val session = repository.startRecording(10)

        assertEquals(4, attempts)
        assertEquals(listOf(1_000L, 2_000L, 4_000L), backoffs)
        assertTrue(File(java.net.URI(session.faceVideoUrl)).isFile)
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
            captureTimeoutMs = 2_000
        )

        val error = runCatching { repository.startRecording(10) }.exceptionOrNull()

        assertNotNull(error)
        assertTrue(error is kotlinx.coroutines.TimeoutCancellationException)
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
        captureIdProvider = { "test-capture" }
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
        private val downloadBlock: suspend () -> ApiResult<ResponseBody> = { videoResult() }
    ) : RestCameraClient {
        override suspend fun health() = healthBlock()
        override suspend fun status() = statusBlock()
        override suspend fun record(request: RecordRequest) = recordBlock(request)
        override suspend fun latest() = ApiResult(200, LatestResponse(latestAvailable = true))
        override suspend fun downloadLatest() = downloadBlock()
        override suspend fun reset() = ApiResult<Unit>(200, Unit)
    }

    companion object {
        private val VIDEO_TYPE = "video/mp4".toMediaType()
        private fun videoResult() =
            ApiResult(200, ByteArray(120_000).toResponseBody(VIDEO_TYPE))
    }
}
