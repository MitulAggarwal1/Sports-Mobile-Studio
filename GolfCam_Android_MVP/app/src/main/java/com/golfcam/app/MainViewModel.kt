package com.golfcam.app

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.golfcam.app.data.*
import com.golfcam.app.data.settings.GolfCamSettings
import com.golfcam.app.data.settings.GolfCamSystemMembership
import com.golfcam.app.data.settings.OperatingMode
import com.golfcam.app.data.settings.SettingsRepository
import com.golfcam.app.domain.CameraRole
import com.golfcam.app.domain.CameraUnit
import com.golfcam.app.domain.GolfSession
import com.golfcam.app.ui.screens.CameraSetupController
import com.golfcam.app.ui.screens.CameraSetupState
import com.golfcam.app.ui.screens.AddGolfCamController
import com.golfcam.app.ui.screens.AddGolfCamState
import com.golfcam.app.ui.screens.AddGolfCamStep
import com.golfcam.app.ui.screens.ExposureMode
import com.golfcam.app.ui.screens.CameraManagementReturnDestination
import com.golfcam.app.ui.screens.ManagedCameraNavigation
import com.golfcam.app.ui.screens.openManagedCamera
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
    private val previewReleaseGate = PreviewReleaseGate()
    private val livePreviewSessionFactory = Media3LivePreviewSessionFactory(application)
    private val setupWifiConnector = AndroidSetupWifiConnector(application)
    private val pairingActionClient = PairingActionClient()
    private val changeWifiCoordinator = ChangeWifiCoordinator(pairingActionClient, setupWifiConnector)

    private val _state = MutableStateFlow<AppState>(AppState.Discovering("Starting camera check"))
    val state: StateFlow<AppState> = _state.asStateFlow()
    val settings = settingsRepository.settings.stateIn(
        viewModelScope, SharingStarted.Eagerly, GolfCamSettings()
    )
    val systemMembership = settingsRepository.systemMembership.stateIn(
        viewModelScope, SharingStarted.Eagerly, GolfCamSystemMembership()
    )
    @Volatile private var latestSettings = GolfCamSettings()
    @Volatile private var activeRestSettings = GolfCamSettings()
    @Volatile private var latestSystemMembership = GolfCamSystemMembership()
    private val _showSettings = MutableStateFlow(false)
    val showSettings = _showSettings.asStateFlow()
    private val _managedCameraNavigation = MutableStateFlow<ManagedCameraNavigation?>(null)
    val managedCameraNavigation = _managedCameraNavigation.asStateFlow()
    private val _showCameraSetup = MutableStateFlow(false)
    val showCameraSetup = _showCameraSetup.asStateFlow()
    private val _cameraSetupState = MutableStateFlow(CameraSetupState())
    val cameraSetupState = _cameraSetupState.asStateFlow()
    private var cameraSetupController: CameraSetupController? = null
    private var cameraSetupStateJob: Job? = null
    private val _showAddGolfCam = MutableStateFlow(false)
    val showAddGolfCam = _showAddGolfCam.asStateFlow()
    private val _addGolfCamState = MutableStateFlow(AddGolfCamState())
    val addGolfCamState = _addGolfCamState.asStateFlow()
    private var addGolfCamController: AddGolfCamController? = null
    private var addGolfCamStateJob: Job? = null
    private val _showVideoBank = MutableStateFlow(false)
    val showVideoBank = _showVideoBank.asStateFlow()
    private val _showCameraAlignment = MutableStateFlow(false)
    val showCameraAlignment = _showCameraAlignment.asStateFlow()
    private val _cameraAlignmentState = MutableStateFlow(CameraAlignmentUiState())
    val cameraAlignmentState = _cameraAlignmentState.asStateFlow()
    private var alignmentController: CameraAlignmentController? = null
    private var alignmentStateJob: Job? = null
    private var alignmentExitJob: Job? = null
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
            settingsRepository.systemMembership.collect { latestSystemMembership = it }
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
        val refreshedMembership = latestSystemMembership.refreshAddresses(result.devices)
        if (refreshedMembership != latestSystemMembership) {
            latestSystemMembership = refreshedMembership
            settingsRepository.saveSystemMembership(refreshedMembership)
        }
        val identityUrls = refreshedMembership.takeIf { it.hasValidRoles }?.roleUrls()
        val runtimeUrls = identityUrls ?: result.urls
        settingsRepository.saveCachedCameraUrls(runtimeUrls.mergeFallback(cached))
        activeRestSettings = resolveRuntimeSettings(manual, runtimeUrls)
        val effectiveUrls = runtimeUrls.mergeFallback(configured)
        val cameras = CameraRole.entries.map { role -> cameraUnit(role, result, effectiveUrls) }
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
                    alignmentController?.stopAndAwait()
                    previewReleaseGate.awaitReleased()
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

    fun openSettings() {
        _managedCameraNavigation.value = null
        _showSettings.value = true
    }

    fun manageSavedCameraFromAddGolfCam(deviceId: String) {
        _managedCameraNavigation.value = openManagedCamera(
            latestSystemMembership,
            deviceId,
            CameraManagementReturnDestination.ADD_GOLFCAM
        )
        _showAddGolfCam.value = false
        _showSettings.value = false
    }

    fun manageSavedCameraFromSettings(deviceId: String) {
        _managedCameraNavigation.value = openManagedCamera(
            latestSystemMembership,
            deviceId,
            CameraManagementReturnDestination.SETTINGS
        )
        _showSettings.value = false
    }

    fun closeSavedCameraManagement() {
        val destination = _managedCameraNavigation.value?.returnDestination
        _managedCameraNavigation.value = null
        when (destination) {
            CameraManagementReturnDestination.ADD_GOLFCAM -> _showAddGolfCam.value = true
            CameraManagementReturnDestination.SETTINGS -> _showSettings.value = true
            null -> Unit
        }
    }

    fun openGolfCamSystemManagement() {
        closeAddGolfCam()
        _managedCameraNavigation.value = null
        _showSettings.value = true
    }

    private suspend fun discoverSystemMembers(
        membership: GolfCamSystemMembership,
        targetDeviceIds: Set<String> = membership.members.map { it.deviceId }.toSet()
    ): RestDiscoveryResult {
        val members = membership.members
        val identityHints = CameraUrls(
            face = members.getOrNull(0)?.baseUrl,
            dtl = members.getOrNull(1)?.baseUrl
        )
        val configured = CameraUrls(latestSettings.face.baseUrl, latestSettings.dtl.baseUrl)
        return restDiscovery.discover(
            identityHints,
            configured,
            targetDeviceIds = targetDeviceIds
        )
    }

    private suspend fun persistOnboardingMembership(membership: GolfCamSystemMembership) {
        latestSystemMembership = membership
        settingsRepository.saveSystemMembership(membership)
        if (membership.hasValidRoles) {
            val urls = membership.roleUrls()
            val updated = latestSettings.copy(
                operatingMode = OperatingMode.REST,
                face = latestSettings.face.copy(baseUrl = checkNotNull(urls.face)),
                dtl = latestSettings.dtl.copy(baseUrl = checkNotNull(urls.dtl))
            )
            latestSettings = updated
            activeRestSettings = updated
            settingsRepository.save(updated)
            settingsRepository.saveCachedCameraUrls(urls)
        }
    }

    fun openAddGolfCam() {
        viewModelScope.launch {
            latestSystemMembership = settingsRepository.systemMembership.first()
            openAddGolfCamLoaded()
        }
    }

    private fun openAddGolfCamLoaded(
        reprovisionDeviceId: String? = null,
        pairingCode: String? = null
    ) {
        addGolfCamStateJob?.cancel()
        val setupCredential = SetupNetworkCredential.forDevelopmentBuild(
            enabled = BuildConfig.DEVELOPMENT_SETUP_CREDENTIAL_ENABLED,
            configuredValue = BuildConfig.DEVELOPMENT_SETUP_PASSWORD
        )
        val controller = AddGolfCamController(
            scope = viewModelScope,
            connector = setupWifiConnector,
            client = HttpProvisioningClient(),
            setupCredential = setupCredential,
            initialMembership = latestSystemMembership,
            persistMembership = ::persistOnboardingMembership,
            updateRole = { member, role ->
                val response = restClientFactory.create(member.baseUrl)
                    .updateRole(if (role == CameraRole.FACE) "face" else "dtl")
                response.successful && response.body?.updated == true &&
                    response.body.device?.deviceId == member.deviceId
            },
            verifySystem = { membership ->
                val result = discoverSystemMembers(membership)
                val refreshed = membership.refreshAddresses(result.devices)
                val verified = refreshed.members.all { member ->
                    result.devices[member.deviceId]?.let { camera ->
                        camera.ready && camera.role == member.role
                    } == true
                }
                refreshed.takeIf { verified }
            },
            rediscover = { expectedDeviceId ->
                val result = discoverSystemMembers(
                    latestSystemMembership,
                    targetDeviceIds = setOf(expectedDeviceId)
                )
                result.devices[expectedDeviceId]?.takeIf { it.healthy && it.ready }
            },
            reprovisionDeviceId = reprovisionDeviceId
        )
        addGolfCamController = controller
        addGolfCamStateJob = viewModelScope.launch {
            controller.state.collect { _addGolfCamState.value = it }
        }
        _showAddGolfCam.value = true
        if (reprovisionDeviceId == null) controller.resume()
        if (pairingCode != null) {
            controller.acceptPairingCode(pairingCode)
        } else if (
            reprovisionDeviceId == null && controller.state.value.step == AddGolfCamStep.INTRO
        ) {
            controller.findCameras()
        }
    }

    fun startChangeWifi(role: CameraRole, onPairingRequired: () -> Unit) {
        viewModelScope.launch {
            prepareChangeWifi(role, rawPairingCode = null, onPairingRequired)
        }
    }

    fun changeWifiFromPairing(role: CameraRole, rawPairingCode: String) {
        viewModelScope.launch {
            prepareChangeWifi(role, rawPairingCode, onPairingRequired = {})
        }
    }

    private suspend fun prepareChangeWifi(
        role: CameraRole,
        rawPairingCode: String?,
        onPairingRequired: () -> Unit
    ) {
        try {
            val member = latestSystemMembership.members.firstOrNull { it.role == role }
                ?: error("The selected GolfCam is not in the saved system.")
            if (rawPairingCode != null) {
                GolfCamLogger.debug(
                    "Change Wi-Fi QR received: role=${role.name} deviceId=${member.deviceId} " +
                        "baseUrl=${member.baseUrl}"
                )
            }
            _testResults.update {
                it + (role to "Looking for ${setupSsidForDeviceId(member.deviceId)}...")
            }
            when (val preparation = changeWifiCoordinator.prepare(
                member = member,
                rawPairingCode = rawPairingCode,
                automaticSetupCredentialAvailable =
                    BuildConfig.DEVELOPMENT_SETUP_CREDENTIAL_ENABLED
            )) {
                is ChangeWifiPreparation.Ready -> {
                    GolfCamLogger.debug(
                        "Change Wi-Fi opening reprovision controller: deviceId=${member.deviceId} " +
                            "route=${preparation.route.name}"
                    )
                    openAddGolfCamLoaded(member.deviceId, rawPairingCode)
                    if (rawPairingCode == null) {
                        addGolfCamController?.selectCamera(setupSsidForDeviceId(member.deviceId))
                    }
                }
                is ChangeWifiPreparation.PairingRequired -> {
                    _testResults.update { it + (role to preparation.message) }
                    onPairingRequired()
                }
                is ChangeWifiPreparation.Waiting ->
                    _testResults.update { it + (role to preparation.message) }
            }
        } catch (error: Throwable) {
            _testResults.update { it + (role to (error.message ?: "Could not start Change Wi-Fi.")) }
        }
    }

    fun factoryResetFromPairing(role: CameraRole, rawPairingCode: String) {
        viewModelScope.launch {
            try {
                val pairing = GolfCamPairingQr.parse(rawPairingCode)
                val member = latestSystemMembership.members.firstOrNull { it.role == role }
                    ?: error("The selected GolfCam is not in the saved system.")
                check(member.deviceId == pairing.deviceId) {
                    "The scanned QR does not belong to the selected system camera."
                }
                val response = pairingActionClient.request(
                    member.baseUrl, "factory-reset", member.deviceId, pairing.credential
                )
                check(response.accepted) { response.message ?: "The camera rejected factory reset." }
                val updated = latestSystemMembership.remove(member.deviceId)
                persistOnboardingMembership(updated)
                settingsRepository.clearCachedCameraUrl(role)
                if (_managedCameraNavigation.value?.deviceId == member.deviceId) {
                    _managedCameraNavigation.value = null
                    _showSettings.value = true
                }
                _testResults.update {
                    it + (role to "Factory reset accepted. The physical QR remains valid.")
                }
            } catch (error: Throwable) {
                _testResults.update { it + (role to (error.message ?: "Could not factory reset GolfCam.")) }
            }
        }
    }

    fun removeSavedGolfCam(deviceId: String) {
        viewModelScope.launch {
            val member = latestSystemMembership.members.firstOrNull { it.deviceId == deviceId }
                ?: return@launch
            val updated = latestSystemMembership.remove(deviceId)
            latestSystemMembership = updated
            settingsRepository.saveSystemMembership(updated)
            settingsRepository.clearCachedCameraUrl(member.role)
            member.role?.let { role -> _testResults.update { it - role } }
            if (_managedCameraNavigation.value?.deviceId == deviceId) {
                _managedCameraNavigation.value = null
                _showSettings.value = true
            }
        }
    }

    fun resetGolfCamOnboardingData(openAddAfterReset: Boolean) {
        if (!BuildConfig.DEBUG) return
        viewModelScope.launch {
            addGolfCamController?.close()
            addGolfCamStateJob?.cancel()
            addGolfCamStateJob = null
            addGolfCamController = null
            _showAddGolfCam.value = false
            settingsRepository.clearGolfCamOnboardingData()
            latestSystemMembership = GolfCamSystemMembership()
            _managedCameraNavigation.value = null
            _testResults.value = emptyMap()
            _addGolfCamState.value = AddGolfCamState()
            if (openAddAfterReset) {
                _showSettings.value = false
                openAddGolfCamLoaded()
            }
        }
    }

    fun closeAddGolfCam() {
        addGolfCamController?.close()
        addGolfCamStateJob?.cancel()
        addGolfCamStateJob = null
        addGolfCamController = null
        _showAddGolfCam.value = false
    }

    fun findSetupCameras() { addGolfCamController?.findCameras() }
    fun acceptGolfCamPairingCode(raw: String) { addGolfCamController?.acceptPairingCode(raw) }
    fun golfCamPairingScanFailed(message: String) { addGolfCamController?.pairingScanFailed(message) }
    fun golfCamMaintenanceScanFailed(role: CameraRole, message: String) {
        _testResults.update { it + (role to message) }
    }
    fun selectSetupCamera(ssid: String) { addGolfCamController?.selectCamera(ssid) }
    fun selectProvisioningWifi(network: ProvisioningNetwork) { addGolfCamController?.selectWifi(network) }
    fun openManualProvisioningSsid() { addGolfCamController?.openManualSsid() }
    fun setManualProvisioningSsid(value: String) { addGolfCamController?.setManualSsid(value) }
    fun setManualProvisioningNetworkOpen(value: Boolean) { addGolfCamController?.setManualNetworkOpen(value) }
    fun continueManualProvisioningSsid() { addGolfCamController?.continueManualSsid() }
    fun setProvisioningWifiPassword(value: String) { addGolfCamController?.setWifiPassword(value) }
    fun submitProvisioningWifi() { addGolfCamController?.submit() }
    fun retryAddGolfCamDiscovery() { addGolfCamController?.retryDiscovery() }
    fun retryAddGolfCamSetup() { addGolfCamController?.retrySetup() }
    fun continueAddGolfCamOnboarding() { addGolfCamController?.continueOnboarding() }
    fun assignAddGolfCamFaceOn(deviceId: String) { addGolfCamController?.assignFaceOn(deviceId) }
    fun saveAddGolfCamRoles() { addGolfCamController?.saveRoles() }
    fun retryAddGolfCamRoles() { addGolfCamController?.saveRoles() }
    fun retryAddGolfCamVerification() { addGolfCamController?.retryVerification() }

    fun openAlignmentAfterOnboarding() {
        closeAddGolfCam()
        viewModelScope.launch {
            performDiscovery()
            openCameraAlignment()
        }
    }

    fun openCameraSetup(value: GolfCamSettings) {
        val previousSettings = latestSettings
        val setupSettings = value.copy(
            face = value.face.copy(
                baseUrl = if (value.face.baseUrl == previousSettings.face.baseUrl) {
                    activeRestSettings.face.baseUrl
                } else {
                    value.face.baseUrl
                }
            ),
            dtl = value.dtl.copy(
                baseUrl = if (value.dtl.baseUrl == previousSettings.dtl.baseUrl) {
                    activeRestSettings.dtl.baseUrl
                } else {
                    value.dtl.baseUrl
                }
            )
        )
        latestSettings = value
        viewModelScope.launch {
            runCatching { settingsRepository.save(value) }
                .onFailure { _state.value = AppState.Error(userMessage(it)) }
        }
        cameraSetupStateJob?.cancel()
        val controller = CameraSetupController(
            scope = viewModelScope,
            repository = RestCameraConfigRepository(setupSettings, restClientFactory)
        )
        _cameraSetupState.value = CameraSetupState()
        cameraSetupController = controller
        cameraSetupStateJob = viewModelScope.launch {
            controller.state.collect { _cameraSetupState.value = it }
        }
        _showCameraSetup.value = true
        controller.loadAll()
    }

    fun closeCameraSetup() {
        _showCameraSetup.value = false
        cameraSetupStateJob?.cancel()
        cameraSetupStateJob = null
        cameraSetupController = null
    }

    fun refreshCameraConfig(role: CameraRole) {
        cameraSetupController?.refresh(role)
    }

    fun setCameraBitrate(role: CameraRole, value: String) {
        cameraSetupController?.setBitrate(role, value)
    }

    fun setCameraExposure(role: CameraRole, value: ExposureMode) {
        cameraSetupController?.setExposure(role, value)
    }

    fun setCameraManualShutter(role: CameraRole, value: String) {
        cameraSetupController?.setManualShutter(role, value)
    }

    fun restoreRecommendedCameraConfig(role: CameraRole) {
        cameraSetupController?.restoreRecommended(role)
    }

    fun saveCameraConfig(role: CameraRole) {
        cameraSetupController?.save(role)
    }

    fun openCameraAlignment() {
        if (_showCameraAlignment.value || alignmentExitJob?.isActive == true) return
        val readyState = state.value as? AppState.Ready ?: return
        val current = if (latestSettings.operatingMode == OperatingMode.REST) {
            activeRestSettings
        } else latestSettings
        val usable = current.operatingMode == OperatingMode.DEMO || CameraRole.entries.all { role ->
            readyState.cameras.firstOrNull { it.role == role }?.host
                ?.let { it.startsWith("http://") || it.startsWith("https://") } == true
        }
        if (!usable) return

        alignmentStateJob?.cancel()
        alignmentController?.let {
            viewModelScope.launch { it.stopAndAwait() }
        }
        val controller = CameraAlignmentController(
            scope = viewModelScope,
            sessionFactory = livePreviewSessionFactory,
            endpoints = mapOf(CameraRole.FACE to current.face, CameraRole.DTL to current.dtl),
            rotations = mapOf(
                CameraRole.FACE to current.face.previewRotationDegrees,
                CameraRole.DTL to current.dtl.previewRotationDegrees
            ),
            demoMode = current.operatingMode == OperatingMode.DEMO,
            releaseGate = previewReleaseGate
        )
        alignmentController = controller
        alignmentStateJob = viewModelScope.launch {
            controller.state.collect { _cameraAlignmentState.value = it }
        }
        _showCameraAlignment.value = true
        controller.resume()
    }

    fun setAlignmentLifecycleActive(active: Boolean) {
        alignmentController?.setLifecycleActive(active)
    }

    fun toggleAlignmentPaused() { alignmentController?.togglePaused() }
    fun refreshAlignment() { alignmentController?.refreshAll() }
    fun retryAlignment(role: CameraRole) { alignmentController?.retry(role) }
    fun setAlignmentGuidesVisible(visible: Boolean) {
        alignmentController?.setGuidesVisible(visible)
    }

    fun closeCameraAlignment() {
        if (alignmentExitJob?.isActive == true) return
        val controller = alignmentController ?: run {
            _showCameraAlignment.value = false
            return
        }
        alignmentExitJob = viewModelScope.launch {
            controller.stopAndAwait()
            _showCameraAlignment.value = false
            alignmentStateJob?.cancel()
            alignmentStateJob = null
            if (alignmentController === controller) alignmentController = null
        }
    }

    fun closeSettings() {
        _showSettings.value = false
        _managedCameraNavigation.value = null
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
