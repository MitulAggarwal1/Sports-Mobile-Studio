package com.golfcam.app.data

import retrofit2.http.GET
import retrofit2.http.POST

// Contract intended for the future Pi firmware.
data class StatusResponse(
    val id: String,
    val role: String,
    val batteryPercent: Int,
    val recording: Boolean
)

data class RecordRequest(val durationMs: Long = 10_000)
data class RecordResponse(val sessionId: String, val accepted: Boolean)
data class LatestResponse(val sessionId: String, val videoUrl: String)

interface CameraApi {
    @GET("status") suspend fun status(): StatusResponse
    @POST("record") suspend fun record(): RecordResponse
    @GET("latest") suspend fun latest(): LatestResponse
}
