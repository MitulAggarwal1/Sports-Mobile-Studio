package com.golfcam.app.data.ssh

import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

data class WifiSubnetInfo(
    val phoneIp: String,
    val prefixLength: Int,
    val subnetLabel: String,
    val candidates: List<String>
)

enum class DiscoveryStage {
    IDLE, DETERMINING_NETWORK, TESTING_CACHE, SCANNING, FOUND_FACE, FOUND_DTL, COMPLETE, FAILED
}

data class DiscoveryDiagnostics(
    val stage: DiscoveryStage = DiscoveryStage.IDLE,
    val phoneIp: String? = null,
    val prefixLength: Int? = null,
    val subnetLabel: String? = null,
    val candidateCount: Int = 0,
    val scannedCount: Int = 0,
    val tcpPort22Matches: Int = 0,
    val sshAuthenticationFailures: Int = 0,
    val discoveredHostnames: Map<String, String> = emptyMap(),
    val faceIp: String? = null,
    val dtlIp: String? = null,
    val lastError: String? = null
) {
    val statusText: String
        get() = when (stage) {
            DiscoveryStage.IDLE -> "Waiting to discover cameras"
            DiscoveryStage.DETERMINING_NETWORK -> "Determining network"
            DiscoveryStage.TESTING_CACHE -> "Testing saved camera addresses"
            DiscoveryStage.SCANNING -> "Scanning $scannedCount/$candidateCount"
            DiscoveryStage.FOUND_FACE -> "Found Face-On"
            DiscoveryStage.FOUND_DTL -> "Found DTL"
            DiscoveryStage.COMPLETE -> "Both cameras found"
            DiscoveryStage.FAILED -> lastError ?: "Discovery failed"
        }
}

data class DiscoveredCameras(val faceIp: String, val dtlIp: String)
data class HostnameProbeResult(
    val hostname: String? = null,
    val authenticationFailed: Boolean = false,
    val error: String? = null
)

fun interface WifiNetworkProvider {
    fun currentWifiSubnet(): WifiSubnetInfo
}

fun interface TcpPortProbe {
    suspend fun isOpen(ip: String, port: Int, timeoutMs: Int): Boolean
}

fun interface SshHostnameProbe {
    suspend fun hostname(ip: String): HostnameProbeResult
}

class DiscoveryEngine(
    private val networkProvider: WifiNetworkProvider,
    private val tcpProbe: TcpPortProbe,
    private val sshProbe: SshHostnameProbe,
    private val onProgress: (DiscoveryDiagnostics) -> Unit = {}
) {
    suspend fun discover(cachedFaceIp: String?, cachedDtlIp: String?): DiscoveredCameras {
        var diagnostics = DiscoveryDiagnostics(stage = DiscoveryStage.DETERMINING_NETWORK)
        fun publish(update: DiscoveryDiagnostics) {
            diagnostics = update
            onProgress(update)
        }
        publish(diagnostics)

        var faceIp: String? = null
        var dtlIp: String? = null
        val hostnames = linkedMapOf<String, String>()
        var authFailures = 0
        var portMatches = 0

        val subnet = try {
            networkProvider.currentWifiSubnet()
        } catch (error: Throwable) {
            publish(diagnostics.copy(stage = DiscoveryStage.FAILED, lastError = error.message))
            throw error
        }
        diagnostics = diagnostics.copy(
            phoneIp = subnet.phoneIp,
            prefixLength = subnet.prefixLength,
            subnetLabel = subnet.subnetLabel,
            candidateCount = subnet.candidates.size
        )
        publish(diagnostics.copy(stage = DiscoveryStage.TESTING_CACHE))
        val cached = listOfNotNull(
            cachedFaceIp?.takeIf(::isIpv4Literal)?.let { it to FACE_HOSTNAME },
            cachedDtlIp?.takeIf(::isIpv4Literal)?.let { it to DTL_HOSTNAME }
        ).distinctBy { it.first }
        for ((ip, expected) in cached) {
            if (!tcpProbe.isOpen(ip, SSH_PORT, TCP_TIMEOUT_MS)) continue
            portMatches++
            val result = sshProbe.hostname(ip)
            if (result.authenticationFailed) authFailures++
            result.hostname?.let { hostnames[ip] = it }
            if (result.hostname == expected) {
                if (expected == FACE_HOSTNAME) faceIp = ip else dtlIp = ip
            }
        }
        if (faceIp != null && dtlIp != null) {
            val complete = diagnostics.copy(
                stage = DiscoveryStage.COMPLETE,
                tcpPort22Matches = portMatches,
                sshAuthenticationFailures = authFailures,
                discoveredHostnames = hostnames,
                faceIp = faceIp,
                dtlIp = dtlIp
            )
            publish(complete)
            return DiscoveredCameras(faceIp, dtlIp)
        }

        diagnostics = diagnostics.copy(
            stage = DiscoveryStage.SCANNING,
            phoneIp = subnet.phoneIp,
            prefixLength = subnet.prefixLength,
            subnetLabel = subnet.subnetLabel,
            candidateCount = subnet.candidates.size,
            tcpPort22Matches = portMatches,
            sshAuthenticationFailures = authFailures,
            discoveredHostnames = hostnames
        )
        publish(diagnostics)

        var scanned = 0
        scan@ for (batch in subnet.candidates.chunked(SCAN_CONCURRENCY)) {
            val openHosts = coroutineScope {
                batch.map { ip ->
                    async { ip.takeIf { tcpProbe.isOpen(it, SSH_PORT, TCP_TIMEOUT_MS) } }
                }.mapNotNull { it.await() }
            }
            scanned += batch.size
            portMatches += openHosts.size
            for (ip in openHosts) {
                val result = sshProbe.hostname(ip)
                if (result.authenticationFailed) authFailures++
                result.hostname?.let { hostname ->
                    hostnames[ip] = hostname
                    when (hostname) {
                        FACE_HOSTNAME -> if (faceIp == null) {
                            faceIp = ip
                            publish(diagnostics.copy(
                                stage = DiscoveryStage.FOUND_FACE,
                                scannedCount = scanned,
                                tcpPort22Matches = portMatches,
                                sshAuthenticationFailures = authFailures,
                                discoveredHostnames = hostnames.toMap(),
                                faceIp = faceIp,
                                dtlIp = dtlIp
                            ))
                        }
                        DTL_HOSTNAME -> if (dtlIp == null) {
                            dtlIp = ip
                            publish(diagnostics.copy(
                                stage = DiscoveryStage.FOUND_DTL,
                                scannedCount = scanned,
                                tcpPort22Matches = portMatches,
                                sshAuthenticationFailures = authFailures,
                                discoveredHostnames = hostnames.toMap(),
                                faceIp = faceIp,
                                dtlIp = dtlIp
                            ))
                        }
                    }
                }
                if (faceIp != null && dtlIp != null) break@scan
            }
            diagnostics = diagnostics.copy(
                stage = DiscoveryStage.SCANNING,
                scannedCount = scanned,
                tcpPort22Matches = portMatches,
                sshAuthenticationFailures = authFailures,
                discoveredHostnames = hostnames.toMap(),
                faceIp = faceIp,
                dtlIp = dtlIp
            )
            publish(diagnostics)
        }

        if (faceIp == null || dtlIp == null) {
            val message = buildString {
                append("Could not find both GolfCam units.")
                append(" Scanned $scanned addresses; port 22 open on $portMatches.")
                if (authFailures > 0) append(" SSH authentication failed on $authFailures host(s).")
                if (hostnames.isNotEmpty()) append(" Hostnames: ${hostnames.values.sorted().joinToString()}.")
            }
            publish(diagnostics.copy(stage = DiscoveryStage.FAILED, lastError = message))
            error(message)
        }

        publish(diagnostics.copy(stage = DiscoveryStage.COMPLETE, faceIp = faceIp, dtlIp = dtlIp))
        return DiscoveredCameras(faceIp, dtlIp)
    }

    companion object {
        const val FACE_HOSTNAME = "golfcam1"
        const val DTL_HOSTNAME = "golfcam2"
        const val SSH_PORT = 22
        const val TCP_TIMEOUT_MS = 500
        const val SCAN_CONCURRENCY = 32

        fun isIpv4Literal(value: String): Boolean {
            val parts = value.split('.')
            return parts.size == 4 && parts.all { part ->
                part.toIntOrNull()?.let { it in 0..255 } == true
            }
        }
    }
}
