package com.golfcam.app.data

import com.golfcam.app.data.settings.GolfCamSettings
import com.golfcam.app.domain.CameraRole

interface CameraConfigRepository {
    suspend fun getConfig(role: CameraRole): ApiResult<CameraConfig>
    suspend fun putConfig(
        role: CameraRole,
        config: CameraConfig
    ): ApiResult<UpdateCameraConfigResponse>
    suspend fun getStatus(role: CameraRole): ApiResult<StatusResponse>
}

class RestCameraConfigRepository(
    settings: GolfCamSettings,
    clientFactory: RestCameraClientFactory
) : CameraConfigRepository {
    private val clients = mapOf(
        CameraRole.FACE to clientFactory.create(settings.face.baseUrl),
        CameraRole.DTL to clientFactory.create(settings.dtl.baseUrl)
    )

    override suspend fun getConfig(role: CameraRole): ApiResult<CameraConfig> =
        client(role).config()

    override suspend fun putConfig(
        role: CameraRole,
        config: CameraConfig
    ): ApiResult<UpdateCameraConfigResponse> = client(role).updateConfig(config)

    override suspend fun getStatus(role: CameraRole): ApiResult<StatusResponse> =
        client(role).status()

    private fun client(role: CameraRole): RestCameraClient =
        checkNotNull(clients[role]) { "No REST client configured for ${role.title}" }
}
