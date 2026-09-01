package com.golfcam.app.data

import com.golfcam.app.data.settings.GolfCamSettings
import com.golfcam.app.data.settings.normalizeBaseUrl
import com.golfcam.app.domain.*
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

fun interface RestCameraClientFactory {
    fun create(baseUrl: String): RestCameraClient
}

class RetrofitCameraClientFactory(
    internal val okHttpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .build()
) : RestCameraClientFactory {
    override fun create(baseUrl: String): RestCameraClient {
        val retrofit = Retrofit.Builder()
            .baseUrl(normalizeBaseUrl(baseUrl) + "/")
            .client(okHttpClient)
            .addConverterFactory(
                MoshiConverterFactory.create(golfCamMoshi).withNullSerialization()
            )
            .build()
        return RetrofitCameraClient(
            retrofit.create(CameraApi::class.java),
            okHttpClient,
            baseUrl
        )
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
    },
    private val logger: CameraLogger = GolfCamLogger
) : CameraRepository {
    private val faceClient = clientFactory.create(settings.face.baseUrl)
    private val dtlClient = clientFactory.create(settings.dtl.baseUrl)
    private val captureActive = AtomicBoolean(false)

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

    override suspend fun startRecording(onProgress: (CaptureProgress) -> Unit) {
        check(captureActive.compareAndSet(false, true)) { "Capture already in progress" }
        try {
            logger.debug("Workflow stage: preparing manual recording")
            onProgress(CaptureProgress.PREPARING)
            submitStartToBoth()
            confirmBothRecording()
            logger.debug("Workflow stage: recording")
            onProgress(CaptureProgress.RECORDING)
        } catch (error: CancellationException) {
            withContext(NonCancellable) { stopBothBestEffort() }
            captureActive.set(false)
            logger.error("Workflow cancelled", error)
            throw error
        } catch (error: Throwable) {
            stopBothBestEffort()
            captureActive.set(false)
            logger.error("Workflow failed: ${error.message}", error)
            throw error
        }
    }

    override suspend fun stopRecording(
        onProgress: (CaptureProgress) -> Unit
    ): GolfSession {
        check(captureActive.get()) { "No recording is active" }
        return try {
            logger.debug("Workflow stage: finalizing")
            onProgress(CaptureProgress.FINALIZING)
            submitStopToBoth()
            val completedStatuses = pollUntilReady(onProgress)
            downloadBoth(onProgress, completedStatuses)
        } catch (error: CancellationException) {
            logger.error("Stop workflow cancelled", error)
            throw error
        } catch (error: Throwable) {
            logger.error("Stop workflow failed: ${error.message}", error)
            throw error
        } finally {
            captureActive.set(false)
        }
    }

    private suspend fun submitStartToBoth() = coroutineScope {
        val recordResponses = listOf(
            async {
                CameraRole.FACE to startWithBusyRetry(CameraRole.FACE, faceClient)
            },
            async {
                CameraRole.DTL to startWithBusyRetry(CameraRole.DTL, dtlClient)
            }
        ).map { it.await() }
        val rejected = recordResponses.filter { (_, response) ->
            val body = response.body
            response.code != 202 || body?.accepted != true
        }
        if (rejected.isNotEmpty()) {
            val detail = rejected.joinToString("; ") { (role, response) ->
                "${role.title} rejected (HTTP ${response.code}): " +
                    (response.body?.error ?: response.body?.message ?:
                    response.errorBody ?: "accepted=false")
            }
            throw workflowError("Preparing", null, detail)
        }
    }

    private suspend fun submitStopToBoth() = supervisorScope {
        val outcomes = listOf(
            async { stopOutcome(CameraRole.FACE, faceClient) },
            async { stopOutcome(CameraRole.DTL, dtlClient) }
        ).map { it.await() }
        val failed = outcomes.filter { (_, outcome) ->
            outcome.fold(
                onSuccess = { response -> !isAcceptedStop(response) },
                onFailure = { true }
            )
        }
        if (failed.isNotEmpty()) {
            val stopped = outcomes.map { it.first }.minus(failed.map { it.first }.toSet())
            val detail = "partial stop; stopped=${stopped.joinToString { it.title }}; failed=" +
                failed.joinToString { (role, outcome) ->
                    outcome.fold(
                        onSuccess = { response ->
                            "${role.title} HTTP ${response.code} " +
                                (response.body?.message ?: response.errorBody.orEmpty())
                        },
                        onFailure = { error -> "${role.title} ${error.message.orEmpty()}" }
                    )
                }
            throw workflowError("Stopping", null, detail)
        }
    }

    private suspend fun stopOutcome(
        role: CameraRole,
        client: RestCameraClient
    ): Pair<CameraRole, Result<ApiResult<RecordResponse>>> = try {
        role to Result.success(stopWithRetries(role, client))
    } catch (error: CancellationException) {
        throw error
    } catch (error: Throwable) {
        role to Result.failure(error)
    }

    private fun isAcceptedStop(response: ApiResult<RecordResponse>): Boolean =
        response.successful &&
            (response.body?.accepted == true ||
                response.body?.state.equals("ready", ignoreCase = true) ||
                response.body?.state.equals("processing", ignoreCase = true))

    private suspend fun stopBothBestEffort() = supervisorScope {
        listOf(faceClient, dtlClient).map { client ->
            async { runCatching { client.recordStop() } }
        }.forEach { it.await() }
    }

    private suspend fun startWithBusyRetry(
        role: CameraRole,
        client: RestCameraClient
    ): ApiResult<RecordResponse> {
        var last: ApiResult<RecordResponse>? = null
        repeat(MAX_RECORD_ATTEMPTS) { attempt ->
            val response = client.recordStart()
            last = response
            if (response.code == 202 && response.body?.accepted == true) return response
            val errorText = listOfNotNull(response.body?.error, response.errorBody)
                .joinToString(" ")
            val previewBusy = response.code == 409 &&
                (errorText.contains("camera_busy", ignoreCase = true) ||
                    errorText.contains("busy", ignoreCase = true))
            if (!previewBusy || attempt == MAX_RECORD_ATTEMPTS - 1) return response
            val waitMs = RECORD_BUSY_RETRY_MS
            logger.debug(
                "Preparing ${role.title}: camera busy after preview; retry " +
                    "${attempt + 2}/$MAX_RECORD_ATTEMPTS in ${waitMs}ms"
            )
            delayFunction(waitMs)
        }
        return checkNotNull(last)
    }

    private suspend fun stopWithRetries(
        role: CameraRole,
        client: RestCameraClient
    ): ApiResult<RecordResponse> {
        var last: ApiResult<RecordResponse>? = null
        var lastError: Throwable? = null
        repeat(MAX_STOP_ATTEMPTS) { attempt ->
            val response = try {
                client.recordStop()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                lastError = error
                if (attempt == MAX_STOP_ATTEMPTS - 1) return@repeat
                logger.debug(
                    "Stopping ${role.title}: transport retry ${attempt + 2}/$MAX_STOP_ATTEMPTS"
                )
                delayFunction(STOP_RETRY_MS)
                return@repeat
            }
            last = response
            if (isAcceptedStop(response) || attempt == MAX_STOP_ATTEMPTS - 1) return response
            logger.debug(
                "Stopping ${role.title}: retry ${attempt + 2}/$MAX_STOP_ATTEMPTS"
            )
            delayFunction(STOP_RETRY_MS)
        }
        return last ?: throw checkNotNull(lastError)
    }

    private suspend fun confirmBothRecording() {
        try {
            withTimeout(START_CONFIRMATION_TIMEOUT_MS) {
                while (currentCoroutineContext().isActive) {
                    val statuses = coroutineScope {
                        listOf(
                            async { CameraRole.FACE to faceClient.status() },
                            async { CameraRole.DTL to dtlClient.status() }
                        ).map { it.await() }
                    }
                    statuses.forEach { (role, response) ->
                        val body = response.body
                        if (!response.successful || body == null) {
                            throw workflowError(
                                "Starting", role, "status failed (HTTP ${response.code})"
                            )
                        }
                        if (body.state.equals("error", ignoreCase = true)) {
                            throw workflowError(
                                "Starting",
                                role,
                                body.error ?: body.message ?: "camera entered error state"
                            )
                        }
                    }
                    if (statuses.all { (_, response) ->
                            response.body?.state.equals("recording", ignoreCase = true) &&
                                response.body?.recordingStartedAt != null
                        }) return@withTimeout
                    delayFunction(pollIntervalMs)
                }
            }
        } catch (error: TimeoutCancellationException) {
            throw workflowError(
                "Starting",
                null,
                "cameras did not both enter recording state",
                error
            )
        }
    }

    private suspend fun pollUntilReady(
        onProgress: (CaptureProgress) -> Unit
    ): Map<CameraRole, StatusResponse> =
        try {
            withTimeout(captureTimeoutMs) {
                var iteration = 0
                while (currentCoroutineContext().isActive) {
                    iteration++
                    logger.debug("Polling iteration=$iteration")
                    val statuses = coroutineScope {
                        listOf(
                            async { CameraRole.FACE to faceClient.status() },
                            async { CameraRole.DTL to dtlClient.status() }
                        ).map { it.await() }
                    }
                    statuses.forEach { (role, response) ->
                        val body = response.body
                        if (!response.successful || body == null) {
                            throw workflowError(
                                "Polling", role, "status failed (HTTP ${response.code})"
                            )
                        }
                        if (body.state.equals("error", ignoreCase = true)) {
                            val detail = body.error ?: body.message ?: "camera entered error state"
                            throw workflowError("Polling", role, detail)
                        }
                    }
                    val bodies = statuses.map { it.second.body!! }
                    if (bodies.all {
                            it.state.equals("ready", ignoreCase = true) && it.latestAvailable
                        }) {
                        logger.debug("Polling complete: both cameras ready iteration=$iteration")
                        return@withTimeout statuses.associate { (role, response) ->
                            role to checkNotNull(response.body)
                        }
                    }
                    if (bodies.any { it.state.equals("processing", ignoreCase = true) }) {
                        logger.debug("Workflow stage: processing")
                        onProgress(CaptureProgress.PROCESSING)
                    } else {
                        onProgress(CaptureProgress.RECORDING)
                    }
                    delayFunction(pollIntervalMs)
                }
                error("Polling ended before both cameras became ready")
            }
        } catch (error: TimeoutCancellationException) {
            throw workflowError("Polling", null, "timed out after ${captureTimeoutMs}ms", error)
        }

    private suspend fun downloadBoth(
        onProgress: (CaptureProgress) -> Unit,
        completedStatuses: Map<CameraRole, StatusResponse>
    ): GolfSession = coroutineScope {
        logger.debug("Workflow stage: downloading")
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
            val face = finalizePart(facePart, CameraRole.FACE)
            val dtl = finalizePart(dtlPart, CameraRole.DTL)
            val faceStartedAt = completedStatuses[CameraRole.FACE]?.recordingStartedAt
            val dtlStartedAt = completedStatuses[CameraRole.DTL]?.recordingStartedAt
            saveCaptureTimingMetadata(
                directory,
                CaptureTimingMetadata(faceStartedAt, dtlStartedAt)
            )
            logger.debug("Workflow stage: ready")
            GolfSession(
                id = captureId,
                faceVideoUrl = face.toURI().toString(),
                dtlVideoUrl = dtl.toURI().toString(),
                fps = 30,
                faceRecordingStartedAtSeconds = faceStartedAt,
                dtlRecordingStartedAtSeconds = dtlStartedAt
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
                val result = client.downloadLatest(part, role, attempt + 1)
                logger.debug(
                    "Download ${role.title}: attempt=${attempt + 1} " +
                        "expected=${result.expectedBytes ?: "unknown"} bytes=${result.bytesWritten}"
                )
                return
            } catch (error: IOException) {
                currentCoroutineContext().ensureActive()
                part.delete()
                lastError = error
                if (attempt < DOWNLOAD_BACKOFF_MS.size) {
                    logger.debug(
                        "Download ${role.title}: transient failure attempt=${attempt + 1}; retrying"
                    )
                    delayFunction(DOWNLOAD_BACKOFF_MS[attempt])
                }
            } catch (error: Throwable) {
                part.delete()
                throw workflowError("Downloading", role, error.message ?: "download failed", error)
            }
        }
        throw workflowError(
            "Downloading", role,
            lastError?.message ?: "download failed after $MAX_DOWNLOAD_ATTEMPTS attempts",
            lastError
        )
    }

    private fun finalizePart(part: File, role: CameraRole): File {
        if (!part.isFile || part.length() < MINIMUM_MP4_BYTES) {
            throw workflowError("Saving", role, "partial video is missing or undersized")
        }
        val final = File(part.parentFile, part.name.removeSuffix(".part"))
        if (!part.renameTo(final)) {
            throw workflowError("Saving", role, "rename returned false for ${final.name}")
        }
        logger.debug("Saving ${role.title}: local final path=${final.absolutePath}")
        return final
    }

    private fun HealthResponse?.isHealthy(): Boolean {
        return this?.ok == true
    }

    private fun workflowError(
        stage: String,
        role: CameraRole?,
        detail: String,
        cause: Throwable? = null
    ): IllegalStateException {
        val camera = role?.let { " ${if (it == CameraRole.FACE) "Face-On" else "DTL"}" }.orEmpty()
        return IllegalStateException("$stage$camera failed: $detail", cause)
    }

    private companion object {
        const val MINIMUM_MP4_BYTES = 100_000L
        const val MAX_RECORD_ATTEMPTS = 3
        const val RECORD_BUSY_RETRY_MS = 500L
        const val MAX_STOP_ATTEMPTS = 3
        const val STOP_RETRY_MS = 500L
        const val START_CONFIRMATION_TIMEOUT_MS = 15_000L
        const val MAX_DOWNLOAD_ATTEMPTS = 4
        val DOWNLOAD_BACKOFF_MS = longArrayOf(1_000, 2_000, 4_000)
    }
}
