package com.golfcam.app.data

import com.golfcam.app.domain.CameraRole
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.runInterruptible
import okhttp3.OkHttpClient
import okhttp3.Request
import retrofit2.Response
import retrofit2.HttpException
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.POST
import retrofit2.http.PUT
import java.io.File
import java.io.IOException
import java.util.logging.Level
import java.util.logging.Logger

data class HealthResponse(
    val apiVersion: String,
    val hostname: String,
    val ok: Boolean,
    val role: String
)

internal val golfCamMoshi: Moshi = Moshi.Builder()
    .addLast(KotlinJsonAdapterFactory())
    .build()

data class StatusResponse(
    val role: String? = null,
    val state: String? = null,
    val latestAvailable: Boolean = false,
    val error: String? = null,
    val message: String? = null,
    val ready: Boolean = false,
    val busy: Boolean = false,
    val recordingStartedAt: Double? = null,
    val recordingFinishedAt: Double? = null
)

data class DeviceIdentityResponse(
    val deviceId: String,
    val hardwareRevision: String,
    val role: String? = null,
    val setupSsid: String
)

data class DeviceRoleRequest(val role: String?)
data class DeviceRoleUpdateResponse(
    val updated: Boolean,
    val device: DeviceIdentityResponse? = null,
    val message: String? = null
)

internal fun isCameraResourceBusy(message: String?): Boolean {
    val text = message.orEmpty()
    return text.contains("device or resource busy", ignoreCase = true) ||
        text.contains("camera_busy", ignoreCase = true) ||
        (text.contains("resource busy", ignoreCase = true) &&
            text.contains("camera", ignoreCase = true))
}

data class RecordRequest(val durationMs: Long)
data class RecordResponse(
    val accepted: Boolean = false,
    val sessionId: String? = null,
    val error: String? = null,
    val message: String? = null,
    val state: String? = null
)

data class LatestResponse(
    @com.squareup.moshi.Json(name = "latestAvailable") private val current: Boolean? = null,
    val sessionId: String? = null,
    @com.squareup.moshi.Json(name = "available") private val legacy: Boolean? = null
) {
    // Honour a current false value even if a legacy peer also reports true.
    val latestAvailable: Boolean get() = current ?: legacy ?: false
}

data class CameraRecordingConfig(
    val width: Int,
    val height: Int,
    val fps: Int,
    val bitrate: Long,
    val sensorMode: String,
    val shutterUs: Long?,
    val denoise: String,
    val autofocusMode: String,
    val minimumValidFileSize: Long
)

data class CameraConfig(
    val recording: CameraRecordingConfig
)

data class UpdateCameraConfigResponse(
    val updated: Boolean,
    val config: CameraConfig
)

data class CameraApiErrorResponse(
    val message: String? = null,
    val error: String? = null
)

interface CameraApi {
    @GET("device") suspend fun device(): Response<DeviceIdentityResponse>
    @PUT("device/role") suspend fun updateRole(
        @Body request: DeviceRoleRequest
    ): Response<DeviceRoleUpdateResponse>
    @GET("health") suspend fun health(): HealthResponse
    @GET("status") suspend fun status(): Response<StatusResponse>
    @POST("record") suspend fun record(@Body request: RecordRequest): Response<RecordResponse>
    @POST("record/start") suspend fun recordStart(): Response<RecordResponse>
    @POST("record/stop") suspend fun recordStop(): Response<RecordResponse>
    @GET("latest") suspend fun latest(): Response<LatestResponse>
    @POST("reset") suspend fun reset(): Response<Unit>
    @GET("config") suspend fun config(): Response<CameraConfig>
    @PUT("config") suspend fun updateConfig(
        @Body config: CameraConfig
    ): Response<UpdateCameraConfigResponse>
}

data class ApiResult<T>(
    val code: Int,
    val body: T?,
    val errorBody: String? = null
) {
    val successful: Boolean get() = code in 200..299
}

data class DownloadResult(val expectedBytes: Long?, val bytesWritten: Long)

internal class DownloadHttpException(message: String) : IllegalStateException(message)
internal class DownloadValidationException(message: String) : IllegalStateException(message)
internal class TransientDownloadIOException(message: String, cause: IOException) :
    IOException(message, cause)
internal class SavingVideoException(message: String, cause: Throwable? = null) :
    IllegalStateException(message, cause)

interface CameraLogger {
    fun debug(message: String)
    fun error(message: String, error: Throwable)
}

object GolfCamLogger : CameraLogger {
    private val logger = Logger.getLogger("GolfCamREST")
    override fun debug(message: String) = logger.info(message)
    override fun error(message: String, error: Throwable) = logger.log(Level.SEVERE, message, error)
}

interface RestCameraClient {
    suspend fun device(): ApiResult<DeviceIdentityResponse> =
        throw UnsupportedOperationException("Device identity is unavailable")
    suspend fun updateRole(role: String?): ApiResult<DeviceRoleUpdateResponse> =
        throw UnsupportedOperationException("Role assignment is unavailable")
    suspend fun health(): ApiResult<HealthResponse>
    suspend fun status(): ApiResult<StatusResponse>
    suspend fun record(request: RecordRequest): ApiResult<RecordResponse>
    suspend fun recordStart(): ApiResult<RecordResponse> =
        throw UnsupportedOperationException("Manual recording start is unavailable")
    suspend fun recordStop(): ApiResult<RecordResponse> =
        throw UnsupportedOperationException("Manual recording stop is unavailable")
    suspend fun latest(): ApiResult<LatestResponse>
    suspend fun downloadLatest(target: File, role: CameraRole, attempt: Int): DownloadResult
    suspend fun reset(): ApiResult<Unit>
    suspend fun config(): ApiResult<CameraConfig> =
        throw UnsupportedOperationException("Camera configuration is unavailable")
    suspend fun updateConfig(config: CameraConfig): ApiResult<UpdateCameraConfigResponse> =
        throw UnsupportedOperationException("Camera configuration is unavailable")
}

class RetrofitCameraClient(
    private val api: CameraApi,
    private val okHttpClient: OkHttpClient,
    baseUrl: String,
    private val logger: CameraLogger = GolfCamLogger
) : RestCameraClient {
    private val normalizedBaseUrl = baseUrl.trimEnd('/')

    override suspend fun device(): ApiResult<DeviceIdentityResponse> =
        jsonRequest("GET", "device") { api.device().consume() }

    override suspend fun updateRole(role: String?): ApiResult<DeviceRoleUpdateResponse> =
        jsonRequest("PUT", "device/role") {
            api.updateRole(DeviceRoleRequest(role)).consume()
        }

    override suspend fun health(): ApiResult<HealthResponse> =
        jsonRequest("GET", "health") { ApiResult(200, api.health()) }

    override suspend fun status(): ApiResult<StatusResponse> =
        jsonRequest("GET", "status") { api.status().consume() }

    override suspend fun record(request: RecordRequest): ApiResult<RecordResponse> =
        jsonRequest("POST", "record") { api.record(request).consume() }

    override suspend fun recordStart(): ApiResult<RecordResponse> =
        jsonRequest("POST", "record/start") { api.recordStart().consume() }

    override suspend fun recordStop(): ApiResult<RecordResponse> =
        jsonRequest("POST", "record/stop") { api.recordStop().consume() }

    override suspend fun latest(): ApiResult<LatestResponse> =
        jsonRequest("GET", "latest") { api.latest().consume() }

    override suspend fun reset(): ApiResult<Unit> =
        jsonRequest("POST", "reset") { api.reset().consume() }

    override suspend fun config(): ApiResult<CameraConfig> =
        jsonRequest("GET", "config") { api.config().consume() }

    override suspend fun updateConfig(
        config: CameraConfig
    ): ApiResult<UpdateCameraConfigResponse> =
        jsonRequest("PUT", "config") { api.updateConfig(config).consume() }

    override suspend fun downloadLatest(
        target: File,
        role: CameraRole,
        attempt: Int
    ): DownloadResult {
        val url = "$normalizedBaseUrl/download/latest"
        val request = Request.Builder().url(url).get().build()
        val call = okHttpClient.newCall(request)
        val cancellationHandle = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
            if (cause != null) call.cancel()
        }
        try {
            return runInterruptible(Dispatchers.IO) {
                logger.debug("Download ${role.title}: attempt=$attempt request=GET $url")
                var responseOpened = false
                try {
                    call.execute().use { response ->
                responseOpened = true
                logger.debug("Download ${role.title}: response=${response.code} url=$url")
                if (!response.isSuccessful) {
                    val errorText = response.body?.use { it.string() }
                    throw DownloadHttpException(
                        "HTTP ${response.code}${errorText?.let { ": $it" }.orEmpty()}"
                    )
                }

                val body = response.body ?: throw DownloadHttpException("empty response body")
                val expected = body.contentLength().takeIf { it >= 0 }
                logger.debug("Download ${role.title}: expected Content-Length=${expected ?: "unknown"}")
                if (expected != null && expected < MINIMUM_MP4_BYTES) {
                    throw DownloadValidationException(
                        "Content-Length is too small ($expected bytes)"
                    )
                }

                var bytesWritten = 0L
                body.byteStream().use { input ->
                    val output = try {
                        target.outputStream().buffered()
                    } catch (error: IOException) {
                        throw SavingVideoException("could not open ${target.name}", error)
                    }
                    try {
                        output.use { sink ->
                            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                            while (true) {
                                val count = try {
                                    input.read(buffer)
                                } catch (error: IOException) {
                                    throw TransientDownloadIOException(
                                        "connection/read failed after $bytesWritten bytes", error
                                    )
                                }
                                if (count < 0) break
                                try {
                                    sink.write(buffer, 0, count)
                                } catch (error: IOException) {
                                    throw SavingVideoException(
                                        "write failed after $bytesWritten bytes", error
                                    )
                                }
                                bytesWritten += count
                            }
                        }
                    } catch (error: SavingVideoException) {
                        throw error
                    } catch (error: TransientDownloadIOException) {
                        throw error
                    } catch (error: IOException) {
                        throw SavingVideoException("closing output failed", error)
                    }
                }
                logger.debug("Download ${role.title}: bytes written=$bytesWritten")
                if (bytesWritten < MINIMUM_MP4_BYTES) {
                    throw DownloadValidationException(
                        "download is too small ($bytesWritten bytes)"
                    )
                }
                DownloadResult(expected, bytesWritten)
                    }
                } finally {
                    if (responseOpened) {
                        logger.debug("Download ${role.title}: response body closed attempt=$attempt")
                    }
                }
            }
        } finally {
            cancellationHandle?.dispose()
        }
    }

    private suspend fun <T> jsonRequest(
        method: String,
        path: String,
        call: suspend () -> ApiResult<T>
    ): ApiResult<T> {
        val url = "$normalizedBaseUrl/$path"
        logger.debug("REST request: $method $url")
        return try {
            call().also { result ->
                logger.debug("REST response: $method $url code=${result.code}")
                logger.debug("REST response body closed: $method $url")
            }
        } catch (error: Throwable) {
            if (error is HttpException) {
                error.response()?.errorBody()?.use { it.string() }
                logger.debug("REST response body closed after HTTP error: $method $url")
            }
            logger.error("REST failed: $method $url", error)
            throw error
        }
    }

    private companion object {
        const val MINIMUM_MP4_BYTES = 100_000L
    }
}

internal fun <T> Response<T>.consume(): ApiResult<T> {
    val responseCode = code()
    val successfulBody = if (isSuccessful) body() else null
    val responseErrorBody = errorBody()
    val errorText = responseErrorBody?.use { it.string() }
    return ApiResult(responseCode, successfulBody, errorText)
}
