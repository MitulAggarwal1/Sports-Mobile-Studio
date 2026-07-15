package com.golfcam.app

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.golfcam.app.data.*
import com.golfcam.app.data.settings.GolfCamSettings
import com.golfcam.app.data.settings.OperatingMode
import com.golfcam.app.data.settings.SettingsRepository
import com.golfcam.app.domain.CameraRole
import com.golfcam.app.domain.CameraUnit
import com.golfcam.app.domain.GolfSession
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import java.io.File

sealed interface AppState {
    data class Discovering(val status: String) : AppState
    data class Ready(val cameras: List<CameraUnit>, val discoveryStatus: String) : AppState
    data class Recording(val cameras: List<CameraUnit>, val secondsRemaining: Int) : AppState
    data class Working(val cameras: List<CameraUnit>, val title: String, val detail: String) : AppState
    data class Review(val session: GolfSession) : AppState
    data class Error(val message: String) : AppState
}

data class VideoBankState(
    val captures: List<LocalCapture> = emptyList(),
    val loading: Boolean = false
)

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val settingsRepository = SettingsRepository(application)
    private val restClientFactory = RetrofitCameraClientFactory()
    private val restDiscovery = RestCameraDiscovery(
        AndroidActiveSubnetProvider(application),
        OkHttpRestDiscoveryProbe(restClientFactory.okHttpClient)
    )
    private val capturesRoot = File(application.filesDir, "captures")
    private val localCaptureBank = LocalCaptureBank(capturesRoot)

    private val _state = MutableStateFlow<AppState>(AppState.Discovering("Starting camera check"))
    val state: StateFlow<AppState> = _state.asStateFlow()
    val settings = settingsRepository.settings.stateIn(
        viewModelScope, SharingStarted.Eagerly, GolfCamSettings()
    )
    @Volatile private var latestSettings = GolfCamSettings()
    @Volatile private var activeRestSettings = GolfCamSettings()
    private val _showSettings = MutableStateFlow(false)
    val showSettings = _showSettings.asStateFlow()
    private val _showVideoBank = MutableStateFlow(false)
    val showVideoBank = _showVideoBank.asStateFlow()
    private val _videoBankState = MutableStateFlow(VideoBankState())
    val videoBankState = _videoBankState.asStateFlow()
    private var reviewReturnsToBank = false
    private val _testResults = MutableStateFlow<Map<CameraRole, String>>(emptyMap())
    val testResults = _testResults.asStateFlow()
    private val captureJobLock = Any()
    private var captureJob: Job? = null
    private val discoveryJobLock = Any()
    private var discoveryJob: Job? = null

    init {
        viewModelScope.launch {
            settingsRepository.settings.collect { latestSettings = it }
        }
        viewModelScope.launch {
            latestSettings = settingsRepository.settings.first()
            activeRestSettings = latestSettings
            discover()
        }
    }

    fun discover() {
        synchronized(discoveryJobLock) {
            if (discoveryJob?.isActive == true) return
            val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
                try {
                    performDiscovery()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Throwable) {
                    _state.value = AppState.Error(userMessage(error))
                } finally {
                    val currentJob = currentCoroutineContext()[Job]
                    synchronized(discoveryJobLock) {
                        if (discoveryJob === currentJob) discoveryJob = null
                    }
                }
            }
            discoveryJob = job
            job.start()
        }
    }

    private suspend fun performDiscovery() {
        val manual = latestSettings
        if (manual.operatingMode == OperatingMode.DEMO) {
            _state.value = AppState.Discovering("Starting Demo cameras")
            val cameras = repository(manual).discover()
            _state.value = AppState.Ready(cameras, "Demo cameras ready")
            return
        }

        val cached = settingsRepository.cachedCameraUrls()
        val configured = CameraUrls(manual.face.baseUrl, manual.dtl.baseUrl)
        val result = restDiscovery.discover(cached, configured) { progress ->
            _state.value = AppState.Discovering(progress.message)
        }
        settingsRepository.saveCachedCameraUrls(result.urls.mergeFallback(cached))
        activeRestSettings = resolveRuntimeSettings(manual, result.urls)
        val cameras = CameraRole.entries.map { role -> cameraUnit(role, result, configured) }
        cameras.forEach { camera ->
            _testResults.update {
                it + (camera.role to if (camera.ready) "Healthy • Ready"
                else camera.errorMessage.orEmpty())
            }
        }
        _state.value = AppState.Ready(cameras, discoverySummary(result))
    }

    private fun cameraUnit(
        role: CameraRole,
        result: RestDiscoveryResult,
        configured: CameraUrls
    ): CameraUnit {
        val discovered = result.cameras[role]
        val displayName = if (role == CameraRole.FACE) "GolfCam Face-On" else "GolfCam Down-the-Line"
        return if (discovered != null) {
            CameraUnit(
                role = role,
                displayName = displayName,
                host = discovered.baseUrl,
                batteryPercent = -1,
                connected = discovered.healthy,
                cameraDetected = true,
                ready = discovered.healthy && discovered.ready,
                errorMessage = discovered.error
            )
        } else {
            CameraUnit(
                role = role,
                displayName = displayName,
                host = configured.url(role).orEmpty(),
                batteryPercent = -1,
                connected = false,
                cameraDetected = false,
                ready = false,
                errorMessage = "Not found"
            )
        }
    }

    private fun discoverySummary(result: RestDiscoveryResult): String {
        val parts = mutableListOf(
            if (result.cameras.containsKey(CameraRole.FACE)) "Face-On found" else "Face-On missing",
            if (result.cameras.containsKey(CameraRole.DTL)) "DTL found" else "DTL missing"
        )
        result.phoneIpv4?.let { phone ->
            parts += "phone $phone/${result.prefixLength}"
            parts += "${result.scannedCount}/${result.candidateCount} scanned"
            parts += "${result.portMatches} port 8080 matches"
        }
        result.diagnostics.lastOrNull()?.let(parts::add)
        return parts.joinToString(" • ")
    }

    fun testCamera(role: CameraRole) {
        viewModelScope.launch {
            _testResults.update { it + (role to "Checking…") }
            runCatching { repository(latestSettings).discover().first { it.role == role } }
                .onSuccess { camera ->
                    _testResults.update {
                        it + (role to if (camera.ready) "Healthy • Ready"
                        else camera.errorMessage ?: "Camera offline")
                    }
                }
                .onFailure { error ->
                    _testResults.update { it + (role to userMessage(error)) }
                }
        }
    }

    fun record() {
        val cameras = (state.value as? AppState.Ready)?.cameras ?: return
        if (!cameras.all { it.ready }) return
        synchronized(captureJobLock) {
            if (captureJob?.isActive == true) return
            reviewReturnsToBank = false
            val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
                try {
                    val current = if (latestSettings.operatingMode == OperatingMode.REST) {
                        activeRestSettings
                    } else {
                        latestSettings
                    }
                    val duration = if (current.operatingMode == OperatingMode.REST) 10
                        else current.recordingDurationSeconds
                    val session = repository(current).startRecording(duration) { progress ->
                        when (progress) {
                            CaptureProgress.PREPARING ->
                                _state.value = AppState.Working(cameras, "Preparing", "Starting both cameras…")
                            CaptureProgress.RECORDING ->
                                _state.value = AppState.Recording(cameras, duration)
                            CaptureProgress.PROCESSING ->
                                _state.value = AppState.Working(cameras, "Processing", "Cameras are preparing the videos…")
                            CaptureProgress.DOWNLOADING ->
                                _state.value = AppState.Working(cameras, "Downloading", "Downloading both videos…")
                        }
                    }
                    _state.value = AppState.Review(session)
                } catch (error: Throwable) {
                    GolfCamLogger.error("Capture workflow failed", error)
                    _state.value = AppState.Error(userMessage(error))
                } finally {
                    val currentJob = currentCoroutineContext()[Job]
                    synchronized(captureJobLock) {
                        if (captureJob === currentJob) captureJob = null
                    }
                }
            }
            captureJob = job
            job.start()
        }
    }

    fun openSettings() { _showSettings.value = true }

    fun closeSettings() {
        _showSettings.value = false
        discover()
    }

    fun saveSettings(value: GolfCamSettings) {
        latestSettings = value
        activeRestSettings = value
        viewModelScope.launch {
            runCatching { settingsRepository.save(value) }
                .onFailure { _state.value = AppState.Error(userMessage(it)) }
        }
    }

    fun restoreDefaults() {
        latestSettings = GolfCamSettings()
        activeRestSettings = latestSettings
        viewModelScope.launch { settingsRepository.restoreDefaults() }
    }

    fun openVideoBank() {
        _showVideoBank.value = true
        refreshVideoBank()
    }

    fun closeVideoBank() {
        _showVideoBank.value = false
    }

    fun refreshVideoBank() {
        viewModelScope.launch {
            _videoBankState.update { it.copy(loading = true) }
            val captures = withContext(Dispatchers.IO) { localCaptureBank.listCaptures() }
            _videoBankState.value = VideoBankState(captures = captures)
        }
    }

    fun openBankCapture(capture: LocalCapture) {
        reviewReturnsToBank = true
        _showVideoBank.value = false
        _state.value = AppState.Review(capture.session)
    }

    fun leaveReview() {
        if (reviewReturnsToBank) {
            reviewReturnsToBank = false
            openVideoBank()
        } else {
            discover()
        }
    }

    private fun repository(value: GolfCamSettings): CameraRepository =
        if (value.operatingMode == OperatingMode.DEMO) DemoCameraRepository()
        else RestCameraRepository(capturesRoot, value, restClientFactory)

    private fun userMessage(error: Throwable): String =
        generateSequence(error) { it.cause }.last().message
            ?: error.message
            ?: "GolfCam operation failed."
}
