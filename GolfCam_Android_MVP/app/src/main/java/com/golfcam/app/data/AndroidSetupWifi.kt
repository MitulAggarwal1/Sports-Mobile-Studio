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
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

interface SetupWifiConnector {
    suspend fun setupSsids(): List<String>
    suspend fun connect(ssid: String, password: String)
    fun release()
}

class AndroidSetupWifiConnector(context: Context) : SetupWifiConnector {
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
    override suspend fun connect(ssid: String, password: String) {
        require(ssid.startsWith("GolfCam-Setup-")) { "Select a GolfCam setup network." }
        require(password.length in 8..63) { "The setup network password must contain 8 to 63 characters." }
        release()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) connectModern(ssid, password)
        else connectLegacy(ssid, password)
    }

    @SuppressLint("MissingPermission")
    @RequiresApi(Build.VERSION_CODES.Q)
    private suspend fun connectModern(ssid: String, password: String) = withTimeout(30_000) {
        suspendCancellableCoroutine { continuation ->
            val specifier = WifiNetworkSpecifier.Builder()
                .setSsid(ssid)
                .setWpa2Passphrase(password)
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
                        IllegalStateException("Android could not connect to $ssid.")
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
    private suspend fun connectLegacy(ssid: String, password: String) = withContext(Dispatchers.IO) {
        val configuration = WifiConfiguration().apply {
            SSID = "\"$ssid\""
            preSharedKey = "\"$password\""
        }
        val networkId = wifi.addNetwork(configuration)
        check(networkId >= 0 && wifi.enableNetwork(networkId, true) && wifi.reconnect()) {
            "Android could not connect to $ssid."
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
}
