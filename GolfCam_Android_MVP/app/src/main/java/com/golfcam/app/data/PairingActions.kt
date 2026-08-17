package com.golfcam.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

data class PairingChallenge(
    val version: Int,
    val deviceId: String,
    val purpose: String,
    val nonce: String,
    val expiresAt: Long
)

data class PairingActionRequest(val deviceId: String, val nonce: String, val proof: String)
data class PairingActionResponse(
    val accepted: Boolean,
    val deviceId: String? = null,
    val action: String? = null,
    val state: String? = null,
    val message: String? = null
)

class PairingActionClient(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build(),
    private val logger: CameraLogger = GolfCamLogger
) {
    private val challengeAdapter = golfCamMoshi.adapter(PairingChallenge::class.java)
    private val requestAdapter = golfCamMoshi.adapter(PairingActionRequest::class.java)
    private val responseAdapter = golfCamMoshi.adapter(PairingActionResponse::class.java)

    suspend fun request(
        baseUrl: String,
        purpose: String,
        deviceId: String,
        credential: SetupNetworkCredential
    ): PairingActionResponse = runInterruptible(Dispatchers.IO) {
        require(purpose == "enter-setup" || purpose == "factory-reset")
        val root = baseUrl.trimEnd('/')
        val challengeUrl = "$root/provision/challenge?purpose=$purpose"
        logger.debug("Pairing action challenge: $purpose $root")
        val challenge = client.newCall(Request.Builder().url(challengeUrl).get().build())
            .execute().use { response ->
                val text = response.body?.string().orEmpty()
                if (!response.isSuccessful) throw IOException("Pairing challenge HTTP ${response.code}")
                challengeAdapter.fromJson(text) ?: throw IOException("Empty pairing challenge")
            }
        check(challenge.version == 1 && challenge.purpose == purpose && challenge.deviceId == deviceId) {
            "The reachable camera does not match the scanned GolfCam."
        }
        val body = requestAdapter.toJson(PairingActionRequest(
            deviceId,
            challenge.nonce,
            credential.pairingProof(purpose, deviceId, challenge.nonce)
        ))
        logger.debug("Pairing action request: $purpose $root; proof body omitted")
        client.newCall(Request.Builder()
            .url("$root/provision/$purpose")
            .post(body.toRequestBody(JSON))
            .build())
            .execute().use { response ->
                val text = response.body?.string().orEmpty()
                val parsed = responseAdapter.fromJson(text)
                if (!response.isSuccessful || parsed == null) {
                    throw IOException(parsed?.message ?: "Pairing action HTTP ${response.code}")
                }
                parsed
            }
    }

    private companion object {
        val JSON = "application/json; charset=utf-8".toMediaType()
    }
}
