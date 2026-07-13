package com.golfcam.app.data

import com.golfcam.app.data.settings.GolfCamSettings
import com.golfcam.app.data.settings.normalizeBaseUrl
import com.golfcam.app.domain.*
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import okhttp3.ResponseBody
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory
import java.io.File
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit

fun interface RestCameraClientFactory {
    fun create(baseUrl: String): RestCameraClient
}

class RetrofitCameraClientFactory(
    private val okHttpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .build()
) : RestCameraClientFactory {
    override fun create(baseUrl: String): RestCameraClient {
        val retrofit = Retrofit.Builder()
            .baseUrl(normalizeBaseUrl(baseUrl) + "/")
            .client(okHttpClient)
            .addConverterFactory(MoshiConverterFactory.create())
            .build()
        return RetrofitCameraClient(retrofit.create(CameraApi::class.java))
    }
}

class RestCameraRepository(
    private val capturesRoot: File,
    private val settings: GolfCamSettings,
    clientFactory: RestCameraClientFactory,
    private val pollIntervalMs: Long = 750,
    private val captureTimeoutMs: Long = 45_000,
    private val delayFunction: suspend (Long) -> Unit = { delay(it) },
    private val captureIdProvider: () -> String = {
        DateTimeFormatter.ISO_INSTANT.format(Instant.now()).replace(":", "-")
    }
) : CameraRepository {
    private val faceClient = clientFactory.create(settings.face.baseUrl)
    private val dtlClient = clientFactory.create(settings.dtl.baseUrl)

    override suspend fun discover(): List<CameraUnit> = coroutineScope {
        listOf(
            async { readiness(CameraRole.FACE, settings.face.baseUrl, faceClient) },
            async { readiness(CameraRole.DTL, settings.dtl.baseUrl, dtlClient) }
        ).map { it.await() }
    }

    private suspend fun readiness(
        role: CameraRole,
        baseUrl: String,
        client: RestCameraClient
    ): CameraUnit {
        val displayName = if (role == CameraRole.FACE) "GolfCam Face-On" else "GolfCam Down-the-Line"
        return runCatching {
            val health = client.health()
            check(health.successful && health.body.isHealthy()) {
                "Health check failed (HTTP ${health.code})"
            }
            val status = client.status()
            check(status.successful && status.body != null) {
                "Status check failed (HTTP ${status.code})"
            }
            val expectedRole = if (role == CameraRole.FACE) "face" else "dtl"
            check(status.body.role.equals(expectedRole, ignoreCase = true)) {
                "Expected role $expectedRole but camera returned ${status.body.role}"
            }
            check(!status.body.state.equals("error", ignoreCase = true)) {
                status.body.error ?: status.body.message ?: "Camera reports an error"
            }
            CameraUnit(
                role, displayName, baseUrl, -1, connected = true,
                cameraDetected = true, ready = true
            )
        }.getOrElse { error ->
            CameraUnit(
                role, displayName, baseUrl, -1, connected = false,
                cameraDetected = false, ready = false,
                errorMessage = error.message ?: "Camera offline"
            )
        }
    }

    override suspend fun startRecording(
        durationSeconds: Int,
        onProgress: (CaptureProgress) -> Unit
    ): GolfSession = coroutineScope {
        onProgress(CaptureProgress.PREPARING)
        // The Pi API contract currently records a fixed ten-second swing.
        val request = RecordRequest(RECORD_DURATION_MS)
        val recordResponses = listOf(
            async { CameraRole.FACE to faceClient.record(request) },
            async { CameraRole.DTL to dtlClient.record(request) }
        ).map { it.await() }
        recordResponses.forEach { (role, response) ->
            check(response.code == 202 && response.body?.accepted == true) {
                "${role.title} rejected recording (HTTP ${response.code}): " +
                    (response.body?.error ?: response.errorBody ?: "accepted=false")
            }
        }

        onProgress(CaptureProgress.RECORDING)
        withTimeout(captureTimeoutMs) {
            while (true) {
                val statuses = listOf(
                    async { CameraRole.FACE to faceClient.status() },
                    async { CameraRole.DTL to dtlClient.status() }
                ).map { it.await() }
                statuses.forEach { (role, response) ->
                    check(response.successful && response.body != null) {
                        "${role.title} status failed (HTTP ${response.code})"
                    }
                    if (response.body.state.equals("error", ignoreCase = true)) {
                        error(
                            "${role.title}: " +
                                (response.body.error ?: response.body.message ?: "camera entered error state")
                        )
                    }
                }
                val bodies = statuses.map { it.second.body!! }
                if (bodies.all {
                        it.state.equals("ready", ignoreCase = true) && it.latestAvailable
                    }) break
                if (bodies.any { it.state.equals("processing", ignoreCase = true) }) {
                    onProgress(CaptureProgress.PROCESSING)
                } else {
                    onProgress(CaptureProgress.RECORDING)
                }
                delayFunction(pollIntervalMs)
            }
        }

        onProgress(CaptureProgress.DOWNLOADING)
        val captureId = captureIdProvider()
        val directory = File(capturesRoot, captureId).apply { mkdirs() }
        val facePart = File(directory, "face.mp4.part")
        val dtlPart = File(directory, "dtl.mp4.part")
        try {
            val downloads = listOf(
                async { downloadWithRetries(faceClient, facePart, CameraRole.FACE) },
                async { downloadWithRetries(dtlClient, dtlPart, CameraRole.DTL) }
            )
            downloads.forEach { it.await() }
            val face = finalizePart(facePart)
            val dtl = finalizePart(dtlPart)
            GolfSession(
                id = captureId,
                faceVideoUrl = face.toURI().toString(),
                dtlVideoUrl = dtl.toURI().toString(),
                fps = 30
            )
        } catch (error: Throwable) {
            directory.listFiles()?.forEach { it.delete() }
            directory.delete()
            throw error
        }
    }

    private suspend fun downloadWithRetries(
        client: RestCameraClient,
        part: File,
        role: CameraRole
    ) {
        var lastError: Throwable? = null
        repeat(MAX_DOWNLOAD_ATTEMPTS) { attempt ->
            part.delete()
            try {
                val response = client.downloadLatest()
                check(response.successful && response.body != null) {
                    "${role.title} download failed (HTTP ${response.code})"
                }
                response.body.use { body ->
                    validateContentLength(body, role)
                    body.byteStream().use { input ->
                        part.outputStream().buffered().use { output -> input.copyTo(output) }
                    }
                }
                check(part.length() >= MINIMUM_MP4_BYTES) {
                    "${role.title} download is too small (${part.length()} bytes)"
                }
                return
            } catch (error: Throwable) {
                part.delete()
                lastError = error
                if (attempt < DOWNLOAD_BACKOFF_MS.lastIndex + 1) {
                    delayFunction(DOWNLOAD_BACKOFF_MS[attempt])
                }
            }
        }
        throw lastError ?: error("${role.title} download failed")
    }

    private fun validateContentLength(body: ResponseBody, role: CameraRole) {
        val length = body.contentLength()
        check(length < 0 || length >= MINIMUM_MP4_BYTES) {
            "${role.title} Content-Length is too small ($length bytes)"
        }
    }

    private fun finalizePart(part: File): File {
        check(part.isFile && part.length() >= MINIMUM_MP4_BYTES)
        val final = File(part.parentFile, part.name.removeSuffix(".part"))
        check(part.renameTo(final)) { "Could not finalize ${final.name}" }
        return final
    }

    private fun HealthResponse?.isHealthy(): Boolean {
        if (this == null) return true
        return healthy ?: ok ?: status?.lowercase().let {
            it == null || it == "ok" || it == "healthy" || it == "ready"
        }
    }

    private companion object {
        const val MINIMUM_MP4_BYTES = 100_000L
        const val RECORD_DURATION_MS = 10_000L
        const val MAX_DOWNLOAD_ATTEMPTS = 4
        val DOWNLOAD_BACKOFF_MS = longArrayOf(1_000, 2_000, 4_000)
    }
}
