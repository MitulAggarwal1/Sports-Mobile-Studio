package com.golfcam.app.data

import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import okhttp3.ResponseBody
import retrofit2.Response
import retrofit2.http.*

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
    val message: String? = null
)

data class RecordRequest(val durationMs: Long)
data class RecordResponse(
    val accepted: Boolean = false,
    val sessionId: String? = null,
    val error: String? = null
)

data class LatestResponse(
    val latestAvailable: Boolean = false,
    val sessionId: String? = null
)

interface CameraApi {
    @GET("health") suspend fun health(): HealthResponse
    @GET("status") suspend fun status(): Response<StatusResponse>
    @POST("record") suspend fun record(@Body request: RecordRequest): Response<RecordResponse>
    @GET("latest") suspend fun latest(): Response<LatestResponse>
    @Streaming
    @GET("download/latest") suspend fun downloadLatest(): Response<ResponseBody>
    @POST("reset") suspend fun reset(): Response<Unit>
}

data class ApiResult<T>(
    val code: Int,
    val body: T?,
    val errorBody: String? = null
) {
    val successful: Boolean get() = code in 200..299
}

interface RestCameraClient {
    suspend fun health(): ApiResult<HealthResponse>
    suspend fun status(): ApiResult<StatusResponse>
    suspend fun record(request: RecordRequest): ApiResult<RecordResponse>
    suspend fun latest(): ApiResult<LatestResponse>
    suspend fun downloadLatest(): ApiResult<ResponseBody>
    suspend fun reset(): ApiResult<Unit>
}

class RetrofitCameraClient(private val api: CameraApi) : RestCameraClient {
    override suspend fun health() = ApiResult(200, api.health())
    override suspend fun status() = api.status().toResult()
    override suspend fun record(request: RecordRequest) = api.record(request).toResult()
    override suspend fun latest() = api.latest().toResult()
    override suspend fun downloadLatest() = api.downloadLatest().toResult()
    override suspend fun reset() = api.reset().toResult()

    private fun <T> Response<T>.toResult() =
        ApiResult(code(), body(), errorBody()?.string())
}
