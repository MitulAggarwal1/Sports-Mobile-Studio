package com.golfcam.app

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.golfcam.app.data.*
import com.golfcam.app.data.settings.GolfCamSettings
import com.golfcam.app.data.settings.OperatingMode
import com.golfcam.app.data.settings.SettingsRepository
import com.golfcam.app.data.ssh.*
import com.golfcam.app.domain.CameraRole
import com.golfcam.app.domain.CameraUnit
import com.golfcam.app.domain.GolfSession
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

sealed interface AppState {
    data object Discovering : AppState
    data class Ready(val cameras: List<CameraUnit>) : AppState
    data class Recording(val cameras: List<CameraUnit>, val secondsRemaining: Int) : AppState
    data class Working(val cameras: List<CameraUnit>, val title: String, val detail: String) : AppState
    data class Review(val session: GolfSession) : AppState
    data class Error(val message: String) : AppState
}

data class PendingHostKey(
    val deviceId: String,
    val host: String,
    val fingerprint: String
)

data class ManualSshDiagnostics(
    val targetIp: String,
    val sshConnected: Boolean? = null,
    val authenticationSuccessful: Boolean? = null,
    val commandExitCode: Int? = null,
    val stdout: String = "",
    val stderr: String = "",
    val error: String? = null,
    val androidApiLevel: Int? = null,
    val selectedProvider: String? = null,
    val configuredKex: String? = null,
    val negotiatedKex: String? = null
)

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val settingsRepository = SettingsRepository(application)
    private val privateKeyStore = PrivateKeyStore(application)
    private val hostKeyStore = HostKeyStore(application)
    private val transport = SshCameraTransport(privateKeyStore, hostKeyStore)
    private val manualSshTester = ManualSshTester(transport)
    private val discoveryService = CameraDiscoveryService(application, privateKeyStore)
    val discoveryDiagnostics = discoveryService.diagnostics

    private val _state = MutableStateFlow<AppState>(AppState.Discovering)
    val state: StateFlow<AppState> = _state.asStateFlow()
    val settings = settingsRepository.settings.stateIn(
        viewModelScope,
        SharingStarted.Eagerly,
        GolfCamSettings()
    )
    @Volatile private var latestSettings = GolfCamSettings()
    private val _showSettings = MutableStateFlow(false)
    val showSettings = _showSettings.asStateFlow()
    private val _keyConfigured = MutableStateFlow(privateKeyStore.isConfigured())
    val keyConfigured = _keyConfigured.asStateFlow()
    private val _testResults = MutableStateFlow<Map<CameraRole, String>>(emptyMap())
    val testResults = _testResults.asStateFlow()
    private val _pendingHostKey = MutableStateFlow<PendingHostKey?>(null)
    val pendingHostKey = _pendingHostKey.asStateFlow()
    private val _manualSshDiagnostics =
        MutableStateFlow<Map<CameraRole, ManualSshDiagnostics>>(emptyMap())
    val manualSshDiagnostics = _manualSshDiagnostics.asStateFlow()
    private val captureInProgress = AtomicBoolean(false)

    init {
        viewModelScope.launch {
            settingsRepository.settings.collect { latestSettings = it }
        }
        viewModelScope.launch {
            latestSettings = settingsRepository.settings.first()
            discover()
        }
    }

    fun discover() {
        viewModelScope.launch {
            _state.value = AppState.Discovering
            runCatching {
                val current = resolveCameraAddresses(latestSettings)
                repository(current).discover()
            }
                .onSuccess { _state.value = AppState.Ready(it) }
                .onFailure { _state.value = AppState.Error(userMessage(it)) }
        }
    }

    fun record() {
        if (!captureInProgress.compareAndSet(false, true)) return
        val cameras = (state.value as? AppState.Ready)?.cameras ?: run {
            captureInProgress.set(false)
            return
        }
        if (!cameras.all { it.ready }) {
            captureInProgress.set(false)
            return
        }
        viewModelScope.launch {
            try {
                val current = if (latestSettings.operatingMode == OperatingMode.SSH) {
                    resolveCameraAddresses(latestSettings)
                } else latestSettings
                val duration = current.recordingDurationSeconds
                val capture = async {
                    repository(current).startRecording(duration) { progress ->
                        when (progress) {
                            CaptureProgress.PREPARING ->
                                _state.value = AppState.Working(cameras, "Preparing", "Removing old camera files…")
                            CaptureProgress.PROCESSING ->
                                _state.value = AppState.Working(cameras, "Processing", "Creating MP4 files on both cameras…")
                            CaptureProgress.DOWNLOADING ->
                                _state.value = AppState.Working(cameras, "Downloading", "Transferring both videos securely…")
                            CaptureProgress.RECORDING -> Unit
                        }
                    }
                }
                for (remaining in duration downTo 1) {
                    _state.value = AppState.Recording(cameras, remaining)
                    delay(1_000)
                }
                _state.value = AppState.Review(capture.await())
            } catch (error: Throwable) {
                _state.value = AppState.Error(userMessage(error))
            } finally {
                captureInProgress.set(false)
            }
        }
    }

    fun openSettings() { _showSettings.value = true }
    fun closeSettings() {
        _showSettings.value = false
        discover()
    }

    fun saveSettings(value: GolfCamSettings) {
        latestSettings = value
        viewModelScope.launch { settingsRepository.save(value) }
    }

    fun restoreDefaults() {
        viewModelScope.launch { settingsRepository.restoreDefaults() }
    }

    fun importPrivateKey(uri: Uri) {
        viewModelScope.launch {
            runCatching {
                val bytes = getApplication<Application>().contentResolver.openInputStream(uri)
                    ?.use { it.readBytes() } ?: error("Could not read the selected key.")
                privateKeyStore.import(bytes)
            }.onSuccess {
                _keyConfigured.value = true
                _testResults.value = emptyMap()
            }.onFailure {
                _testResults.value = mapOf(CameraRole.FACE to userMessage(it))
            }
        }
    }

    fun removePrivateKey() {
        privateKeyStore.remove()
        _keyConfigured.value = false
        _testResults.value = emptyMap()
    }

    fun resetFingerprints() {
        hostKeyStore.clear()
        _pendingHostKey.value = null
        _testResults.value = emptyMap()
    }

    fun testCamera(role: CameraRole) {
        viewModelScope.launch {
            _testResults.update { it + (role to "Checking…") }
            val endpoint = if (role == CameraRole.FACE) latestSettings.face else latestSettings.dtl
            if (endpoint.manualHost.isNotBlank()) {
                testManualAddress(role, latestSettings)
                return@launch
            }
            try {
                val current = resolveCameraAddresses(latestSettings)
                val device = current.devices().first { it.role == role }
                transport.open(device).use { session ->
                    val result = session.execute(
                        "hostname; rpicam-vid --list-cameras 2>&1; command -v ffmpeg",
                        20
                    )
                    check(result.exitCode == 0 && result.stdout.contains("imx708", ignoreCase = true)) {
                        "Connected, but Camera Module 3 or ffmpeg was not detected."
                    }
                }
                _testResults.update { it + (role to "Connected • Camera detected • Ready") }
            } catch (confirmation: HostKeyConfirmationRequiredException) {
                _pendingHostKey.value = PendingHostKey(
                    confirmation.deviceId,
                    confirmation.host,
                    confirmation.fingerprint
                )
                _testResults.update { it + (role to "Host identity confirmation required") }
            } catch (error: Throwable) {
                _testResults.update { it + (role to userMessage(error)) }
            }
        }
    }

    private suspend fun testManualAddress(role: CameraRole, settings: GolfCamSettings) {
        val device = settings.devices().first { it.role == role }
        _manualSshDiagnostics.update {
            it + (role to ManualSshDiagnostics(targetIp = device.host))
        }
        var authenticated = false
        try {
            val testResult = manualSshTester.test(device) { crypto, negotiatedKex ->
                authenticated = true
                _manualSshDiagnostics.update {
                    it + (role to ManualSshDiagnostics(
                        targetIp = device.host,
                        sshConnected = true,
                        authenticationSuccessful = true,
                        androidApiLevel = crypto?.androidApiLevel,
                        selectedProvider = crypto?.selectedProvider,
                        configuredKex = crypto?.configuredKex?.firstOrNull(),
                        negotiatedKex = negotiatedKex
                    ))
                }
            }
            val result = testResult.command
            run {
                val expected = if (role == CameraRole.FACE) "golfcam1" else "golfcam2"
                val identityMatches = result.exitCode == 0 &&
                    result.stdout.contains(expected, ignoreCase = true)
                _manualSshDiagnostics.update {
                    it + (role to ManualSshDiagnostics(
                        targetIp = device.host,
                        sshConnected = true,
                        authenticationSuccessful = true,
                        commandExitCode = result.exitCode,
                        stdout = result.stdout,
                        stderr = result.stderr,
                        androidApiLevel = testResult.crypto?.androidApiLevel,
                        selectedProvider = testResult.crypto?.selectedProvider,
                        configuredKex = testResult.crypto?.configuredKex?.firstOrNull(),
                        negotiatedKex = testResult.negotiatedKex,
                        error = if (identityMatches) null
                            else "Hostname did not identify the expected camera ($expected)."
                    ))
                }
                _testResults.update {
                    it + (role to if (identityMatches) {
                        "SSH connected • Authentication successful • Hostname verified"
                    } else {
                        "Connected, but hostname did not match $expected"
                    })
                }
            }
        } catch (confirmation: HostKeyConfirmationRequiredException) {
            _pendingHostKey.value = PendingHostKey(
                confirmation.deviceId,
                confirmation.host,
                confirmation.fingerprint
            )
            _manualSshDiagnostics.update {
                it + (role to ManualSshDiagnostics(
                    targetIp = device.host,
                    sshConnected = true,
                    error = "Host identity confirmation required."
                ))
            }
            _testResults.update { it + (role to "Host identity confirmation required") }
        } catch (error: Throwable) {
            val authFailed = error.message?.contains("authentication", ignoreCase = true) == true
            val crypto = SshCryptoProvider.diagnostics()
            _manualSshDiagnostics.update {
                it + (role to ManualSshDiagnostics(
                    targetIp = device.host,
                    sshConnected = authenticated || authFailed,
                    authenticationSuccessful = when {
                        authenticated -> true
                        authFailed -> false
                        else -> null
                    },
                    androidApiLevel = crypto?.androidApiLevel,
                    selectedProvider = crypto?.selectedProvider,
                    configuredKex = crypto?.configuredKex?.firstOrNull(),
                    error = userMessage(error)
                ))
            }
            _testResults.update { it + (role to userMessage(error)) }
        }
    }

    fun approveHostKey() {
        val pending = _pendingHostKey.value ?: return
        hostKeyStore.approve(pending.deviceId, pending.fingerprint)
        _pendingHostKey.value = null
    }

    fun returnToCameras() = discover()

    private fun repository(value: GolfCamSettings): CameraRepository =
        if (value.operatingMode == OperatingMode.DEMO) DemoCameraRepository()
        else SshCameraRepository(
            java.io.File(getApplication<Application>().filesDir, "captures"),
            value,
            transport
        )

    private suspend fun resolveCameraAddresses(value: GolfCamSettings): GolfCamSettings {
        if (value.operatingMode != OperatingMode.SSH) return value
        if (value.face.manualHost.isNotBlank() || value.dtl.manualHost.isNotBlank()) {
            return value
        }
        val discovered = discoveryService.discover(value)
        val resolved = value.copy(
            face = value.face.copy(host = discovered.faceIp),
            dtl = value.dtl.copy(host = discovered.dtlIp)
        )
        latestSettings = resolved
        settingsRepository.cacheDiscoveredAddresses(discovered.faceIp, discovered.dtlIp)
        return resolved
    }

    private fun userMessage(error: Throwable): String {
        val root = generateSequence(error) { it.cause }.last()
        return when (error) {
            is HostKeyChangedException -> error.message.orEmpty()
            is SshKeyNotConfiguredException -> error.message.orEmpty()
            is HostKeyConfirmationRequiredException -> error.message.orEmpty()
            is IllegalStateException
                -> error.message ?: root.message ?: "GolfCam operation failed."
            else -> root.message ?: error.message ?: "GolfCam operation failed."
        }
    }
}
