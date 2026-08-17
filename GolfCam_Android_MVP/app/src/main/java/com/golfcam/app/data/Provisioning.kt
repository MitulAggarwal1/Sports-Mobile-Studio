package com.golfcam.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.runInterruptible
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

const val PROVISIONING_BASE_URL = "http://192.168.4.1:8090"

internal fun provisioningRequestUrl(path: String): String {
    require(path.startsWith('/')) { "Provisioning paths must be absolute." }
    return PROVISIONING_BASE_URL + path
}

data class ProvisioningStatus(
    val deviceId: String,
    val hardwareRevision: String,
    val role: String? = null,
    val setupSsid: String,
    val state: String,
    val setupActive: Boolean,
    val error: String? = null,
    val targetSsid: String? = null
)

data class ProvisioningNetwork(
    val ssid: String,
    val signal: Int,
    val security: String,
    val inUse: Boolean = false
)

data class ProvisioningNetworksResponse(
    val networks: List<ProvisioningNetwork>,
    val scanMode: String? = null,
    val manualSsidSupported: Boolean = true
)
data class ProvisionWifiRequest(val ssid: String, val password: String)
data class ProvisionWifiResponse(
    val accepted: Boolean,
    val deviceId: String? = null,
    val ssid: String? = null,
    val state: String? = null,
    val error: String? = null
)

interface ProvisioningClient {
    suspend fun status(): ProvisioningStatus
    suspend fun networks(): List<ProvisioningNetwork>
    suspend fun submit(ssid: String, password: String): ProvisionWifiResponse
}

class HttpProvisioningClient(
    client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build(),
    private val logger: CameraLogger = GolfCamLogger
) : ProvisioningClient {
    private val client = client
    private val statusAdapter = golfCamMoshi.adapter(ProvisioningStatus::class.java)
    private val networksAdapter = golfCamMoshi.adapter(ProvisioningNetworksResponse::class.java)
    private val requestAdapter = golfCamMoshi.adapter(ProvisionWifiRequest::class.java)
    private val responseAdapter = golfCamMoshi.adapter(ProvisionWifiResponse::class.java)

    override suspend fun status(): ProvisioningStatus = execute("GET", "/provision/status") {
        statusAdapter.fromJson(it) ?: throw IOException("Empty provisioning status")
    }

    override suspend fun networks(): List<ProvisioningNetwork> =
        execute("GET", "/provision/networks") {
            networksAdapter.fromJson(it)?.networks ?: throw IOException("Empty Wi-Fi list")
        }

    override suspend fun submit(ssid: String, password: String): ProvisionWifiResponse {
        val json = requestAdapter.toJson(ProvisionWifiRequest(ssid, password))
        return execute("POST", "/provision/wifi", json) {
            responseAdapter.fromJson(it) ?: throw IOException("Empty provisioning response")
        }
    }

    private suspend fun <T> execute(
        method: String,
        path: String,
        body: String? = null,
        parser: (String) -> T
    ): T {
        val url = provisioningRequestUrl(path)
        val builder = Request.Builder().url(url).header("Connection", "close")
        if (body == null) builder.get() else builder.post(body.toRequestBody(JSON))
        val call = client.newCall(builder.build())
        val cancellationHandle = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
            if (cause != null) call.cancel()
        }
        try {
            return runInterruptible(Dispatchers.IO) {
                // Deliberately log method/path only: the POST body contains a customer password.
                logger.debug("Provisioning request: $method $url")
                call.execute().use { response ->
                    val text = response.body?.string().orEmpty()
                    logger.debug("Provisioning response: $method $url code=${response.code}; body closed")
                    if (!response.isSuccessful) throw IOException("Provisioning HTTP ${response.code}")
                    parser(text)
                }
            }
        } finally {
            cancellationHandle?.dispose()
        }
    }

    private companion object {
        val JSON = "application/json; charset=utf-8".toMediaType()
    }
}
