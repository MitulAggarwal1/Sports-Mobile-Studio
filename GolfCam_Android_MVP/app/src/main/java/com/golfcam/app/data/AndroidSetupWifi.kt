package com.golfcam.app.data

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiConfiguration
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSpecifier
import android.os.Build
import androidx.annotation.RequiresApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.security.MessageDigest
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

interface SetupWifiConnector {
    suspend fun setupSsids(): List<String>
    suspend fun connect(ssid: String, credential: SetupNetworkCredential)
    suspend fun awaitNormalNetwork(timeoutMillis: Long): Boolean
    fun release()
}

const val SETUP_NETWORK_CONNECTION_ERROR = "Could not connect to the GolfCam setup network."

class AndroidSetupWifiConnector(
    context: Context,
    private val logger: CameraLogger = GolfCamLogger
) : SetupWifiConnector {
    private val appContext = context.applicationContext
    private val wifi = appContext.getSystemService(WifiManager::class.java)
    private val connectivity = appContext.getSystemService(ConnectivityManager::class.java)
    private var callback: ConnectivityManager.NetworkCallback? = null

    @SuppressLint("MissingPermission")
    override suspend fun setupSsids(): List<String> = withContext(Dispatchers.IO) {
        runCatching { wifi.startScan() }
        delay(1_500)
        wifi.scanResults.asSequence()
            .map { it.SSID }
            .filter { it.startsWith("GolfCam-Setup-") }
            .distinct()
            .sorted()
            .toList()
    }

    @SuppressLint("MissingPermission")
    override suspend fun connect(ssid: String, credential: SetupNetworkCredential) {
        require(ssid.startsWith("GolfCam-Setup-")) { "Select a GolfCam setup network." }
        release()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) connectModern(ssid, credential)
        else connectLegacy(ssid, credential)
    }

    @SuppressLint("MissingPermission")
    @RequiresApi(Build.VERSION_CODES.Q)
    private suspend fun connectModern(ssid: String, credential: SetupNetworkCredential) = withTimeout(30_000) {
        suspendCancellableCoroutine { continuation ->
            val passphrase = credential.passphrase()
            logger.debug(setupCredentialFingerprintLog(ssid, passphrase))
            val specifier = WifiNetworkSpecifier.Builder()
                .setSsid(ssid)
                .setWpa2Passphrase(passphrase)
                .build()
            val request = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .setNetworkSpecifier(specifier)
                .build()
            val networkCallback = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    connectivity.bindProcessToNetwork(network)
                    if (continuation.isActive) continuation.resume(Unit)
                }
                override fun onUnavailable() {
                    if (continuation.isActive) continuation.resumeWithException(
                        IllegalStateException(SETUP_NETWORK_CONNECTION_ERROR)
                    )
                }
            }
            callback = networkCallback
            connectivity.requestNetwork(request, networkCallback)
            continuation.invokeOnCancellation { release() }
        }
    }

    @Suppress("DEPRECATION")
    @SuppressLint("MissingPermission")
    private suspend fun connectLegacy(ssid: String, credential: SetupNetworkCredential) = withContext(Dispatchers.IO) {
        val configuration = WifiConfiguration().apply {
            SSID = "\"$ssid\""
            preSharedKey = "\"${credential.passphrase()}\""
        }
        val networkId = wifi.addNetwork(configuration)
        check(networkId >= 0 && wifi.enableNetwork(networkId, true) && wifi.reconnect()) {
            SETUP_NETWORK_CONNECTION_ERROR
        }
        withTimeout(30_000) {
            while (wifi.connectionInfo.ssid?.trim('"') != ssid) delay(500)
        }
    }

    override fun release() {
        connectivity.bindProcessToNetwork(null)
        callback?.let { runCatching { connectivity.unregisterNetworkCallback(it) } }
        callback = null
    }

    override suspend fun awaitNormalNetwork(timeoutMillis: Long): Boolean =
        withTimeoutOrNull(timeoutMillis) {
            while (true) {
                val capabilities = connectivity.activeNetwork
                    ?.let(connectivity::getNetworkCapabilities)
                if (capabilities != null &&
                    capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
                    capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                ) {
                    return@withTimeoutOrNull true
                }
                delay(500)
            }
            @Suppress("UNREACHABLE_CODE")
            false
        } ?: false
}

internal fun setupCredentialFingerprintLog(ssid: String, passphrase: String): String {
    val sha256 = MessageDigest.getInstance("SHA-256")
        .digest(passphrase.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }
    return "GolfCam setup credential: ssid=$ssid length=${passphrase.length} sha256=$sha256"
}
