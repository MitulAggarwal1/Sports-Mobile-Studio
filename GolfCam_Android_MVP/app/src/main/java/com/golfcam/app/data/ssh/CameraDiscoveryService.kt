package com.golfcam.app.data.ssh

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.util.Log
import com.golfcam.app.data.settings.GolfCamSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import net.schmizz.sshj.SSHClient
import net.schmizz.sshj.transport.verification.HostKeyVerifier
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.security.PublicKey
import java.util.concurrent.TimeUnit

data class DiscoveredCameras(val faceIp: String, val dtlIp: String)

class CameraDiscoveryService(
    context: Context,
    private val privateKeyStore: PrivateKeyStore
) {
    private val connectivityManager =
        context.getSystemService(ConnectivityManager::class.java)
    private val discoveryMutex = Mutex()
    private var currentLaunchDiscovery: DiscoveredCameras? = null

    suspend fun discover(settings: GolfCamSettings): DiscoveredCameras = discoveryMutex.withLock {
        if (!privateKeyStore.isConfigured()) throw SshKeyNotConfiguredException()
        currentLaunchDiscovery?.let { remembered ->
            val rememberedSettings = settings.copy(
                face = settings.face.copy(host = remembered.faceIp),
                dtl = settings.dtl.copy(host = remembered.dtlIp)
            )
            val verified = tryCached(rememberedSettings)
            if (verified != null) return@withLock verified
            currentLaunchDiscovery = null
        }

        val cached = tryCached(settings)
        if (cached != null) {
            currentLaunchDiscovery = cached
            return@withLock cached
        }

        val subnet = currentSubnet()
        val candidates = subnet.addresses()
        val responsive = findOpenSshHosts(candidates)
        if (responsive.isEmpty()) {
            error("No SSH devices were found on the current Wi-Fi network.")
        }
        val identities = probeIdentities(responsive)
        val face = identities.entries.firstOrNull { it.value == FACE_HOSTNAME }?.key
        val dtl = identities.entries.firstOrNull { it.value == DTL_HOSTNAME }?.key
        check(face != null && dtl != null) {
            val found = identities.values.sorted().joinToString().ifBlank { "no GolfCam hostnames" }
            "Could not find both GolfCam units. SSH hosts identified: $found"
        }
        DiscoveredCameras(face, dtl).also { currentLaunchDiscovery = it }
    }

    private suspend fun tryCached(settings: GolfCamSettings): DiscoveredCameras? = coroutineScope {
        if (!isIpv4Literal(settings.face.host) || !isIpv4Literal(settings.dtl.host)) {
            return@coroutineScope null
        }
        val face = async { probeHostname(settings.face.host) }
        val dtl = async { probeHostname(settings.dtl.host) }
        if (face.await() == FACE_HOSTNAME && dtl.await() == DTL_HOSTNAME) {
            DiscoveredCameras(settings.face.host, settings.dtl.host)
        } else null
    }

    private fun isIpv4Literal(value: String): Boolean {
        val parts = value.split('.')
        return parts.size == 4 && parts.all { part ->
            part.toIntOrNull()?.let { it in 0..255 } == true
        }
    }

    private fun currentSubnet(): Ipv4Subnet {
        val network = connectivityManager.activeNetwork
            ?: error("No active Wi-Fi network. Connect the phone and cameras to the same network.")
        val capabilities = connectivityManager.getNetworkCapabilities(network)
        check(capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true) {
            "GolfCam discovery requires Wi-Fi. Connect the phone and cameras to the same Wi-Fi network."
        }
        val address = connectivityManager.getLinkProperties(network)?.linkAddresses
            ?.firstOrNull { it.address is Inet4Address && !it.address.isLoopbackAddress }
            ?: error("The active network has no IPv4 address.")
        return Ipv4Subnet(address.address as Inet4Address, address.prefixLength)
    }

    private suspend fun findOpenSshHosts(addresses: List<String>): List<String> = coroutineScope {
        val semaphore = Semaphore(96)
        addresses.map { ip ->
            async(Dispatchers.IO) {
                semaphore.withPermit {
                    if (isPortOpen(ip, 22)) ip else null
                }
            }
        }.mapNotNull { it.await() }
    }

    private fun isPortOpen(ip: String, port: Int): Boolean =
        runCatching {
            Socket().use { it.connect(InetSocketAddress(ip, port), PORT_PROBE_TIMEOUT_MS) }
            true
        }.getOrDefault(false)

    private suspend fun probeIdentities(addresses: List<String>): Map<String, String> = coroutineScope {
        val semaphore = Semaphore(8)
        addresses.map { ip ->
            async {
                semaphore.withPermit {
                    probeHostname(ip)?.let { ip to it }
                }
            }
        }.mapNotNull { it.await() }.toMap()
    }

    private suspend fun probeHostname(ip: String): String? = withContext(Dispatchers.IO) {
        val client = SSHClient().apply {
            connectTimeout = SSH_PROBE_TIMEOUT_MS
            timeout = SSH_PROBE_TIMEOUT_MS
            addHostKeyVerifier(object : HostKeyVerifier {
                override fun verify(hostname: String, port: Int, key: PublicKey) = true
                override fun findExistingAlgorithms(hostname: String, port: Int) = mutableListOf<String>()
            })
        }
        try {
            client.connect(ip, 22)
            privateKeyStore.withDecryptedFile { key ->
                client.authPublickey(DEFAULT_USERNAME, client.loadKeys(key.absolutePath))
            }
            client.startSession().use { session ->
                session.exec("hostname").use { command ->
                    command.join(5, TimeUnit.SECONDS)
                    if (command.exitStatus == 0) {
                        command.inputStream.bufferedReader().readText().trim().lowercase()
                    } else null
                }
            }
        } catch (error: Throwable) {
            Log.d("GolfCamDiscovery", "SSH identity probe failed for a candidate address: ${error.javaClass.simpleName}")
            null
        } finally {
            runCatching { client.disconnect() }
            runCatching { client.close() }
        }
    }

    internal data class Ipv4Subnet(val address: Inet4Address, val prefixLength: Int) {
        fun addresses(): List<String> {
            require(prefixLength in 16..30) {
                "The current IPv4 subnet /$prefixLength is too large or invalid for safe discovery."
            }
            val value = address.address.fold(0L) { result, byte ->
                (result shl 8) or (byte.toInt() and 0xff).toLong()
            }
            val mask = (0xffffffffL shl (32 - prefixLength)) and 0xffffffffL
            val network = value and mask
            val broadcast = network or (mask.inv() and 0xffffffffL)
            val own = value
            return ((network + 1) until broadcast)
                .asSequence()
                .filter { it != own }
                .map(::longToAddress)
                .toList()
        }

        private fun longToAddress(value: Long): String =
            listOf(24, 16, 8, 0).joinToString(".") { shift ->
                ((value shr shift) and 0xff).toString()
            }
    }

    private companion object {
        const val FACE_HOSTNAME = "golfcam1"
        const val DTL_HOSTNAME = "golfcam2"
        const val DEFAULT_USERNAME = "golf"
        const val PORT_PROBE_TIMEOUT_MS = 350
        const val SSH_PROBE_TIMEOUT_MS = 4_000
    }
}
