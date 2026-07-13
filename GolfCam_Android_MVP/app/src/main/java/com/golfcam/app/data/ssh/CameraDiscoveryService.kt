package com.golfcam.app.data.ssh

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.util.Log
import com.golfcam.app.data.settings.GolfCamSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import net.schmizz.sshj.SSHClient
import net.schmizz.sshj.DefaultConfig
import net.schmizz.sshj.transport.verification.HostKeyVerifier
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.security.PublicKey
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory

class CameraDiscoveryService(
    context: Context,
    private val privateKeyStore: PrivateKeyStore
) {
    private val environment = AndroidWifiEnvironment(context)
    private val discoveryMutex = Mutex()
    private val _diagnostics = MutableStateFlow(DiscoveryDiagnostics())
    val diagnostics: StateFlow<DiscoveryDiagnostics> = _diagnostics.asStateFlow()
    private val engine = DiscoveryEngine(
        networkProvider = environment,
        tcpProbe = AndroidTcpPortProbe(environment),
        sshProbe = AndroidSshHostnameProbe(environment, privateKeyStore),
        onProgress = { _diagnostics.value = it }
    )

    suspend fun discover(settings: GolfCamSettings): DiscoveredCameras = discoveryMutex.withLock {
        if (!privateKeyStore.isConfigured()) throw SshKeyNotConfiguredException()
        engine.discover(settings.face.host, settings.dtl.host)
    }
}

internal class AndroidWifiEnvironment(context: Context) : WifiNetworkProvider {
    private val connectivityManager = context.getSystemService(ConnectivityManager::class.java)
    @Volatile private var wifiNetwork: Network? = null

    override fun currentWifiSubnet(): WifiSubnetInfo {
        val network = connectivityManager.activeNetwork
            ?: error("No active Wi-Fi network.")
        val capabilities = connectivityManager.getNetworkCapabilities(network)
        check(capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true) {
            "No active Wi-Fi network. Connect the phone and cameras to the same Wi-Fi."
        }
        val linkAddress = connectivityManager.getLinkProperties(network)?.linkAddresses
            ?.firstOrNull { it.address is Inet4Address && !it.address.isLoopbackAddress }
            ?: error("The active Wi-Fi network has no IPv4 address.")
        wifiNetwork = network
        val subnet = Ipv4Subnet(linkAddress.address as Inet4Address, linkAddress.prefixLength)
        return WifiSubnetInfo(
            phoneIp = linkAddress.address.hostAddress.orEmpty(),
            prefixLength = linkAddress.prefixLength,
            subnetLabel = subnet.label(),
            candidates = subnet.addresses()
        )
    }

    fun socketFactory(): SocketFactory {
        val current = wifiNetwork
        if (current != null) return current.socketFactory
        currentWifiSubnet()
        return checkNotNull(wifiNetwork).socketFactory
    }
}

internal class AndroidTcpPortProbe(
    private val environment: AndroidWifiEnvironment
) : TcpPortProbe {
    override suspend fun isOpen(ip: String, port: Int, timeoutMs: Int): Boolean =
        withContext(Dispatchers.IO) {
            runCatching {
                environment.socketFactory().createSocket().use { socket ->
                    socket.connect(InetSocketAddress(ip, port), timeoutMs)
                }
                true
            }.getOrDefault(false)
        }
}

internal class AndroidSshHostnameProbe(
    private val environment: AndroidWifiEnvironment,
    private val privateKeyStore: PrivateKeyStore
) : SshHostnameProbe {
    override suspend fun hostname(ip: String): HostnameProbeResult = withContext(Dispatchers.IO) {
        SshCryptoProvider.prepare()
        val config = DefaultConfig()
        SshCryptoProvider.configure(config)
        val client = SSHClient(config)
        client.apply {
            socketFactory = environment.socketFactory()
            connectTimeout = 5_000
            timeout = 8_000
            addHostKeyVerifier(object : HostKeyVerifier {
                // Discovery only: operational SSH remains fingerprint-pinned.
                override fun verify(hostname: String, port: Int, key: PublicKey) = true
                override fun findExistingAlgorithms(hostname: String, port: Int) = mutableListOf<String>()
            })
        }
        try {
            client.connect(ip, DiscoveryEngine.SSH_PORT)
            privateKeyStore.withDecryptedFile { key ->
                client.authPublickey("golf", client.loadKeys(key.absolutePath))
            }
            val hostname = client.startSession().use { session ->
                session.exec("hostname").use { command ->
                    command.join(5, TimeUnit.SECONDS)
                    if (command.exitStatus == 0) {
                        command.inputStream.bufferedReader().readText().trim().lowercase()
                    } else null
                }
            }
            HostnameProbeResult(hostname = hostname)
        } catch (error: Throwable) {
            val authenticationFailure = error.message?.contains("auth", ignoreCase = true) == true ||
                error.javaClass.simpleName.contains("auth", ignoreCase = true)
            Log.d(
                "GolfCamDiscovery",
                "SSH hostname probe failed: ${error.javaClass.simpleName}"
            )
            HostnameProbeResult(
                authenticationFailed = authenticationFailure,
                error = error.javaClass.simpleName
            )
        } finally {
            runCatching { client.disconnect() }
            runCatching { client.close() }
        }
    }
}

internal data class Ipv4Subnet(val address: Inet4Address, val prefixLength: Int) {
    private val value = address.address.fold(0L) { result, byte ->
        (result shl 8) or (byte.toInt() and 0xff).toLong()
    }
    private val mask: Long
        get() = (0xffffffffL shl (32 - prefixLength)) and 0xffffffffL
    private val network: Long get() = value and mask
    private val broadcast: Long get() = network or (mask.inv() and 0xffffffffL)

    fun addresses(): List<String> {
        require(prefixLength in 20..30) {
            "Wi-Fi subnet /$prefixLength is too large for safe discovery (maximum 4094 hosts)."
        }
        return ((network + 1) until broadcast)
            .asSequence()
            .filter { it != value }
            .map(::longToAddress)
            .take(MAX_CANDIDATES)
            .toList()
    }

    fun label() = "${longToAddress(network)}/$prefixLength"

    private fun longToAddress(value: Long): String =
        listOf(24, 16, 8, 0).joinToString(".") { shift ->
            ((value shr shift) and 0xff).toString()
        }

    private companion object {
        const val MAX_CANDIDATES = 4_094
    }
}
