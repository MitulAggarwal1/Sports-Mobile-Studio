package com.golfcam.app.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.golfcam.app.data.settings.CameraEndpoint
import com.golfcam.app.data.settings.GolfCamSettings
import com.golfcam.app.data.settings.normalizeBaseUrl
import com.golfcam.app.domain.CameraRole
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.TimeUnit

data class CameraUrls(val face: String? = null, val dtl: String? = null) {
    fun url(role: CameraRole): String? = if (role == CameraRole.FACE) face else dtl

    fun with(role: CameraRole, url: String): CameraUrls = if (role == CameraRole.FACE) {
        copy(face = url)
    } else {
        copy(dtl = url)
    }

    fun mergeFallback(fallback: CameraUrls): CameraUrls = CameraUrls(
        face = face ?: fallback.face,
        dtl = dtl ?: fallback.dtl
    )
}

data class ActiveIpv4Subnet(val phoneIpv4: String, val prefixLength: Int) {
    val display: String get() = "$phoneIpv4/$prefixLength"
}

data class DiscoveredRestCamera(
    val role: CameraRole?,
    val baseUrl: String,
    val hostname: String,
    val healthy: Boolean,
    val ready: Boolean,
    val error: String? = null,
    val deviceId: String = hostname,
    val hardwareRevision: String = "legacy",
    val setupSsid: String = ""
)

data class ProbeOutcome(
    val portOpen: Boolean,
    val camera: DiscoveredRestCamera? = null,
    val diagnostic: String? = null
)

data class DiscoveryProgress(
    val message: String,
    val scanned: Int = 0,
    val candidateCount: Int = 0,
    val portMatches: Int = 0,
    val foundRoles: Set<CameraRole> = emptySet()
)

data class RestDiscoveryResult(
    val cameras: Map<CameraRole, DiscoveredRestCamera>,
    val phoneIpv4: String? = null,
    val prefixLength: Int? = null,
    val candidateCount: Int = 0,
    val scannedCount: Int = 0,
    val portMatches: Int = 0,
    val diagnostics: List<String> = emptyList(),
    val devices: Map<String, DiscoveredRestCamera> = cameras.values.associateBy { it.deviceId }
) {
    val urls: CameraUrls get() = CameraUrls(
        face = cameras[CameraRole.FACE]?.baseUrl,
        dtl = cameras[CameraRole.DTL]?.baseUrl
    )
}

fun interface ActiveSubnetProvider {
    fun activeWifiSubnet(): ActiveIpv4Subnet?
}

interface RestDiscoveryProbe {
    suspend fun checkKnownUrl(baseUrl: String): ProbeOutcome
    suspend fun scanHost(ipv4: String): ProbeOutcome
}

class AndroidActiveSubnetProvider(context: Context) : ActiveSubnetProvider {
    private val connectivityManager =
        context.getSystemService(ConnectivityManager::class.java)

    override fun activeWifiSubnet(): ActiveIpv4Subnet? {
        val network = connectivityManager.activeNetwork ?: return null
        val capabilities = connectivityManager.getNetworkCapabilities(network) ?: return null
        if (!capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return null
        val linkProperties = connectivityManager.getLinkProperties(network) ?: return null
        val address = linkProperties.linkAddresses.firstOrNull {
            it.address is Inet4Address && !it.address.isLoopbackAddress
        } ?: return null
        return ActiveIpv4Subnet(address.address.hostAddress ?: return null, address.prefixLength)
    }
}

class OkHttpRestDiscoveryProbe(
    private val client: OkHttpClient,
    private val tcpTimeoutMs: Int = 350,
    private val httpTimeoutMs: Long = 1_500,
    private val logger: CameraLogger = GolfCamLogger
) : RestDiscoveryProbe {
    private val healthAdapter = golfCamMoshi.adapter(HealthResponse::class.java)
    private val statusAdapter = golfCamMoshi.adapter(StatusResponse::class.java)
    private val identityAdapter = golfCamMoshi.adapter(DeviceIdentityResponse::class.java)

    override suspend fun checkKnownUrl(baseUrl: String): ProbeOutcome = inspect(baseUrl, false)

    override suspend fun scanHost(ipv4: String): ProbeOutcome {
        val portOpen = try {
            runInterruptible(Dispatchers.IO) {
                Socket().use { socket ->
                    socket.connect(InetSocketAddress(ipv4, REST_PORT), tcpTimeoutMs)
                }
            }
            true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: IOException) {
            false
        }
        if (!portOpen) return ProbeOutcome(portOpen = false)
        return inspect("http://$ipv4:$REST_PORT", true)
    }

    private suspend fun inspect(baseUrl: String, portOpen: Boolean): ProbeOutcome {
        val normalized = runCatching { normalizeBaseUrl(baseUrl) }.getOrElse {
            return ProbeOutcome(portOpen, diagnostic = "Invalid URL: $baseUrl")
        }
        return try {
            val identity = getJson("$normalized/device", identityAdapter::fromJson)
                ?: return ProbeOutcome(portOpen, diagnostic = "$normalized returned empty identity")
            val health = getJson("$normalized/health", healthAdapter::fromJson)
                ?: return ProbeOutcome(portOpen, diagnostic = "$normalized returned empty health")
            val role = when (identity.role?.lowercase()) {
                "face" -> CameraRole.FACE
                "dtl" -> CameraRole.DTL
                null -> null
                else -> return ProbeOutcome(
                    portOpen,
                    diagnostic = "$normalized returned unknown role '${identity.role}'"
                )
            }
            if (!health.ok) {
                return ProbeOutcome(portOpen, diagnostic = "$normalized health reported ok=false")
            }

            var status = runCatching {
                getJson("$normalized/status", statusAdapter::fromJson)
            }.getOrElse { error ->
                return ProbeOutcome(
                    portOpen,
                    DiscoveredRestCamera(
                        role, normalized, health.hostname, healthy = true, ready = false,
                        error = "Status failed: ${error.message}",
                        deviceId = identity.deviceId,
                        hardwareRevision = identity.hardwareRevision,
                        setupSsid = identity.setupSsid
                    ),
                    "$normalized status failed: ${error.message}"
                )
            }
            val staleBusyError = status?.takeIf {
                it.state.equals("error", ignoreCase = true)
            }?.let { it.error ?: it.message }
            if (isCameraResourceBusy(staleBusyError)) {
                logger.debug("Discovery recovery: clearing stale camera-busy error at $normalized")
                if (postReset("$normalized/reset")) {
                    delay(800)
                    status = getJson("$normalized/status", statusAdapter::fromJson)
                }
            }
            val statusRoleMatches = role == null || status?.role.isNullOrBlank() ||
                status?.role.equals(identity.role, ignoreCase = true)
            val statusError = when {
                status == null -> "Empty status response"
                !statusRoleMatches -> "Health/status role mismatch"
                status.state.equals("error", ignoreCase = true) ->
                    status.error ?: status.message ?: "Camera reports an error"
                status.busy -> "Camera is busy"
                !status.ready -> "Camera is not ready (${status.state ?: "unknown state"})"
                else -> null
            }
            ProbeOutcome(
                portOpen,
                DiscoveredRestCamera(
                    role = role,
                    baseUrl = normalized,
                    hostname = health.hostname,
                    healthy = true,
                    ready = statusError == null,
                    error = statusError,
                    deviceId = identity.deviceId,
                    hardwareRevision = identity.hardwareRevision,
                    setupSsid = identity.setupSsid
                ),
                statusError
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            ProbeOutcome(portOpen, diagnostic = "$normalized failed: ${error.message}")
        }
    }

    private suspend fun <T> getJson(url: String, parser: (String) -> T?): T? {
        val request = Request.Builder()
            .url(url)
            .header("Connection", "close")
            .get()
            .build()
        val call = client.newCall(request)
        call.timeout().timeout(httpTimeoutMs, TimeUnit.MILLISECONDS)
        val cancellationHandle = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
            if (cause != null) call.cancel()
        }
        try {
            return runInterruptible(Dispatchers.IO) {
                logger.debug("Discovery request: GET $url")
                call.execute().use { response ->
                    val text = response.body?.string().orEmpty()
                    logger.debug("Discovery response: GET $url code=${response.code}; body closed")
                    if (!response.isSuccessful) {
                        throw IOException("HTTP ${response.code}")
                    }
                    parser(text)
                }
            }
        } finally {
            cancellationHandle?.dispose()
        }
    }

    private suspend fun postReset(url: String): Boolean {
        val request = Request.Builder()
            .url(url)
            .header("Connection", "close")
            .post(ByteArray(0).toRequestBody(null))
            .build()
        val call = client.newCall(request)
        call.timeout().timeout(httpTimeoutMs, TimeUnit.MILLISECONDS)
        val cancellationHandle = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
            if (cause != null) call.cancel()
        }
        try {
            return runInterruptible(Dispatchers.IO) {
                logger.debug("Discovery recovery request: POST $url")
                call.execute().use { response ->
                    logger.debug("Discovery recovery response: POST $url code=${response.code}; body closed")
                    response.isSuccessful
                }
            }
        } finally {
            cancellationHandle?.dispose()
        }
    }

    private companion object {
        const val REST_PORT = 8080
    }
}

class RestCameraDiscovery(
    private val subnetProvider: ActiveSubnetProvider,
    private val probe: RestDiscoveryProbe,
    private val maxCandidates: Int = 1_024,
    private val concurrency: Int = 24
) {
    init {
        require(maxCandidates > 0)
        require(concurrency > 0)
    }

    suspend fun discover(
        cached: CameraUrls,
        configured: CameraUrls,
        targetDeviceIds: Set<String> = emptySet(),
        onProgress: (DiscoveryProgress) -> Unit = {}
    ): RestDiscoveryResult {
        val found = linkedMapOf<String, DiscoveredRestCamera>()
        val diagnostics = mutableListOf<String>()
        val triedUrls = linkedSetOf<String>()

        fun discoveryComplete(): Boolean =
            (targetDeviceIds.isNotEmpty() && targetDeviceIds.all { found[it]?.ready == true }) ||
                found.byRole().hasBothReady()

        suspend fun checkKnown(label: String, urls: CameraUrls) {
            if (discoveryComplete()) return
            onProgress(DiscoveryProgress(label, foundRoles = found.byRole().keys))
            val candidates = CameraRole.entries.mapNotNull(urls::url)
                .mapNotNull { runCatching { normalizeBaseUrl(it) }.getOrNull() }
                .filter(triedUrls::add)
            candidates.forEach { url ->
                val outcome = probe.checkKnownUrl(url)
                outcome.camera?.let { camera -> found.acceptByIdentity(camera) }
                outcome.diagnostic?.let { diagnostics += "$url: $it" }
                announceFound(found, onProgress)
            }
        }

        checkKnown("Checking cached cameras", cached)
        checkKnown("Checking configured URLs", configured)
        if (discoveryComplete()) {
            val byRole = found.byRole()
            return RestDiscoveryResult(byRole, diagnostics = diagnostics, devices = found)
        }

        onProgress(
            DiscoveryProgress("Determining Wi-Fi network", foundRoles = found.byRole().keys)
        )
        val subnet = subnetProvider.activeWifiSubnet()
            ?: return RestDiscoveryResult(
                found.byRole(),
                diagnostics = diagnostics + "No active Wi-Fi IPv4 network"
                , devices = found
            )
        val candidates = enumerateSubnetCandidates(
            subnet.phoneIpv4,
            subnet.prefixLength,
            maxCandidates
        )
        var scanned = 0
        var portMatches = 0

        scanCandidates(candidates) { ip, outcome ->
            scanned++
            if (outcome.portOpen) portMatches++
            outcome.camera?.let { camera -> found.acceptByIdentity(camera) }
            outcome.diagnostic?.let { diagnostics += "$ip: $it" }
            val foundRoles = found.byRole().keys
            val foundText = foundRoles.joinToString { roleLabel(it) }
            onProgress(
                DiscoveryProgress(
                    message = "Scanning $scanned/${candidates.size}" +
                        if (foundText.isNotEmpty()) " • Found $foundText" else "",
                    scanned = scanned,
                    candidateCount = candidates.size,
                    portMatches = portMatches,
                    foundRoles = foundRoles
                )
            )
            discoveryComplete()
        }

        return RestDiscoveryResult(
            cameras = found.byRole(),
            phoneIpv4 = subnet.phoneIpv4,
            prefixLength = subnet.prefixLength,
            candidateCount = candidates.size,
            scannedCount = scanned,
            portMatches = portMatches,
            diagnostics = diagnostics,
            devices = found
        )
    }

    private suspend fun scanCandidates(
        candidates: List<String>,
        consume: (String, ProbeOutcome) -> Boolean
    ) = coroutineScope {
        if (candidates.isEmpty()) return@coroutineScope
        val input = Channel<String>(concurrency)
        val output = Channel<Pair<String, ProbeOutcome>>(concurrency)
        val producer = launch {
            try {
                candidates.forEach { input.send(it) }
            } finally {
                input.close()
            }
        }
        val workers = List(minOf(concurrency, candidates.size)) {
            launch {
                for (ip in input) {
                    ensureActive()
                    output.send(ip to probe.scanHost(ip))
                }
            }
        }
        try {
            repeat(candidates.size) {
                val (ip, outcome) = output.receive()
                if (consume(ip, outcome)) return@coroutineScope
            }
        } finally {
            producer.cancel()
            workers.forEach { it.cancel() }
            input.cancel()
            output.cancel()
        }
    }
}

fun enumerateSubnetCandidates(
    phoneIpv4: String,
    prefixLength: Int,
    maximumHosts: Int = 1_024
): List<String> {
    require(prefixLength in 0..32) { "Invalid IPv4 prefix: $prefixLength" }
    require(maximumHosts > 0)
    val phone = ipv4ToLong(phoneIpv4)
    val mask = if (prefixLength == 0) 0L else {
        (0xffff_ffffL shl (32 - prefixLength)) and 0xffff_ffffL
    }
    val network = phone and mask
    val broadcast = network or (mask xor 0xffff_ffffL)
    val first = network + 1
    val last = broadcast - 1
    if (first > last) return emptyList()

    val usableCount = last - first + 1 - if (phone in first..last) 1 else 0
    if (usableCount <= maximumHosts) {
        return (first..last).asSequence()
            .filter { it != phone }
            .map(::longToIpv4)
            .toList()
    }

    val result = ArrayList<String>(maximumHosts)
    var distance = 1L
    while (result.size < maximumHosts && (phone - distance >= first || phone + distance <= last)) {
        val above = phone + distance
        if (above <= last) result += longToIpv4(above)
        if (result.size == maximumHosts) break
        val below = phone - distance
        if (below >= first) result += longToIpv4(below)
        distance++
    }
    return result
}

fun resolveRuntimeSettings(
    manual: GolfCamSettings,
    discovered: CameraUrls
): GolfCamSettings = manual.copy(
    face = manual.face.copy(baseUrl = discovered.face ?: manual.face.baseUrl),
    dtl = manual.dtl.copy(baseUrl = discovered.dtl ?: manual.dtl.baseUrl)
)

private fun announceFound(
    found: Map<String, DiscoveredRestCamera>,
    onProgress: (DiscoveryProgress) -> Unit
) {
    val roles = found.byRole().keys
    roles.forEach { role ->
        onProgress(DiscoveryProgress("${roleLabel(role)} found", foundRoles = roles))
    }
}

private fun Map<CameraRole, DiscoveredRestCamera>.hasBothReady(): Boolean =
    CameraRole.entries.all { role -> this[role]?.ready == true }

private fun MutableMap<CameraRole, DiscoveredRestCamera>.accept(camera: DiscoveredRestCamera) {
    val role = camera.role ?: return
    val existing = this[role]
    if (existing == null || (!existing.ready && camera.ready)) this[role] = camera
}

private fun Map<String, DiscoveredRestCamera>.byRole(): Map<CameraRole, DiscoveredRestCamera> {
    val result = linkedMapOf<CameraRole, DiscoveredRestCamera>()
    values.forEach(result::accept)
    return result
}

private fun MutableMap<String, DiscoveredRestCamera>.acceptByIdentity(
    camera: DiscoveredRestCamera
) {
    val existing = this[camera.deviceId]
    if (existing == null || (!existing.ready && camera.ready)) this[camera.deviceId] = camera
}

private fun roleLabel(role: CameraRole): String =
    if (role == CameraRole.FACE) "Face-On" else "DTL"

private fun ipv4ToLong(value: String): Long {
    val parts = value.split('.')
    require(parts.size == 4) { "Invalid IPv4 address: $value" }
    return parts.fold(0L) { result, part ->
        val octet = part.toIntOrNull()
        require(octet != null && octet in 0..255) { "Invalid IPv4 address: $value" }
        (result shl 8) or octet.toLong()
    }
}

private fun longToIpv4(value: Long): String = listOf(24, 16, 8, 0)
    .joinToString(".") { shift -> ((value shr shift) and 0xff).toString() }
