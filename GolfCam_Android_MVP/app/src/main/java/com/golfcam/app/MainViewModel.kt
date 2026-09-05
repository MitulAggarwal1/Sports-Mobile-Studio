package com.golfcam.app

import android.app.Application
import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.golfcam.app.data.*
import com.golfcam.app.data.settings.GolfCamSettings
import com.golfcam.app.data.settings.GolfCamSystemMembership
import com.golfcam.app.data.settings.OperatingMode
import com.golfcam.app.data.settings.SettingsRepository
import com.golfcam.app.data.swing.AndroidSwingDetectionEngine
import com.golfcam.app.data.swing.AndroidFrameAccurateMp4ClipTrimmer
import com.golfcam.app.data.swing.AndroidMp4MetadataReader
import com.golfcam.app.data.swing.Mp4MetadataReader
import com.golfcam.app.data.swing.TwoCameraTrimProcessor
import com.golfcam.app.data.swing.PostStopSwingWorkflow
import com.golfcam.app.data.swing.PostStopCandidateReview
import com.golfcam.app.data.swing.AndroidSwingLabLabelStore
import com.golfcam.app.data.swing.AndroidSwingLabBatchStore
import com.golfcam.app.data.swing.AndroidBallStateValidator
import com.golfcam.app.data.swing.NormalizedRoi
import com.golfcam.app.data.swing.BallCameraView
import com.golfcam.app.data.swing.BallValidatorConfiguration
import com.golfcam.app.data.swing.AndroidSwingLabVideoImporter
import com.golfcam.app.data.swing.SwingDetectionLabController
import com.golfcam.app.data.swing.SwingLabDeveloperLabel
import com.golfcam.app.data.swing.SwingLabNotSwingSubtype
import com.golfcam.app.data.swing.AndroidSwingVerifierDatasetExporter
import com.golfcam.app.data.swing.SwingLabSavedCapture
import com.golfcam.app.domain.CameraRole
import com.golfcam.app.domain.CameraUnit
import com.golfcam.app.domain.GolfSession
import com.golfcam.app.domain.LocalVideo
import com.golfcam.app.domain.SwingDetectionEngine
import com.golfcam.app.domain.CameraRecordingTiming
import com.golfcam.app.domain.TwoCameraSwingTrimPlanner
import com.golfcam.app.domain.SwingDetectionResult
import com.golfcam.app.ui.screens.CameraSetupController
import com.golfcam.app.ui.screens.CameraSetupState
import com.golfcam.app.ui.screens.AddGolfCamController
import com.golfcam.app.ui.screens.AddGolfCamState
import com.golfcam.app.ui.screens.AddGolfCamStep
import com.golfcam.app.ui.screens.ExposureMode
import com.golfcam.app.ui.screens.CameraManagementReturnDestination
import com.golfcam.app.ui.screens.ManagedCameraNavigation
import com.golfcam.app.ui.screens.SwingBenchmarkVideo
import com.golfcam.app.ui.screens.SwingDetectionBenchmarkState
import com.golfcam.app.ui.screens.swingDetectionBenchmarkLog
import com.golfcam.app.ui.screens.openManagedCamera
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import java.io.File
import java.net.URI

sealed interface AppState {
    data class Discovering(val status: String) : AppState
    data class Ready(val cameras: List<CameraUnit>, val discoveryStatus: String) : AppState
    data class Recording(val cameras: List<CameraUnit>, val elapsedSeconds: Int) : AppState
    data class Working(val cameras: List<CameraUnit>, val title: String, val detail: String) : AppState
    data class SwingSelection(
        val cameras: List<CameraUnit>,
        val rawSession: GolfSession,
        val detection: SwingDetectionResult?,
        val candidateReview: PostStopCandidateReview? = null,
        val error: String? = null
    ) : AppState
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
    private val swingDetectionEngine: SwingDetectionEngine = AndroidSwingDetectionEngine()
    private val mp4MetadataReader: Mp4MetadataReader = AndroidMp4MetadataReader()
    private val swingTrimPlanner = TwoCameraSwingTrimPlanner()
    private val trimProcessor = TwoCameraTrimProcessor(
        AndroidFrameAccurateMp4ClipTrimmer(application)
    )
    private val postStopSwingWorkflow = PostStopSwingWorkflow(
        swingDetectionEngine,
        mp4MetadataReader,
        swingTrimPlanner,
        trimProcessor
    )
    private val swingLabVideoImporter = AndroidSwingLabVideoImporter(application)
    private val swingLabBallValidator = AndroidBallStateValidator(application)
    private val swingLabController = SwingDetectionLabController(
        swingLabVideoImporter,
        swingDetectionEngine,
        AndroidSwingLabLabelStore(application),
        AndroidSwingLabBatchStore(application),
        ballValidator = swingLabBallValidator,
        verifierExporter = if (BuildConfig.DEBUG) AndroidSwingVerifierDatasetExporter(application) else null,
        swingVerifier = com.golfcam.app.data.swing.createSwingVerifierEngine(application),
        reviewLog = { message -> if (BuildConfig.DEBUG) Log.d("GolfCamSwingLab", message) }
    )
    private val previewReleaseGate = PreviewReleaseGate()
    private val livePreviewSessionFactory = Media3LivePreviewSessionFactory(application)
    private val setupWifiConnector = AndroidSetupWifiConnector(application)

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
    private val _swingBenchmarkState = MutableStateFlow(SwingDetectionBenchmarkState())
    val swingBenchmarkState = _swingBenchmarkState.asStateFlow()
    val swingDetectionLabState = swingLabController.state
    private var reviewReturnsToBank = false
    private val _testResults = MutableStateFlow<Map<CameraRole, String>>(emptyMap())
    val testResults = _testResults.asStateFlow()
    private val captureJobLock = Any()
    private var captureJob: Job? = null
    private var recordingTimerJob: Job? = null
    private var activeCaptureRepository: CameraRepository? = null
    private var swingLabBatchJob: Job? = null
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
        if (BuildConfig.DEBUG) {
            viewModelScope.launch { swingLabController.loadPersistedData() }
            viewModelScope.launch {
                var lastCandidate: String? = null
                swingLabController.state.collect { state ->
                    val id = state.reviewSession?.current?.stableId
                    if (id != lastCandidate) {
                        lastCandidate = id
                        if (id != null) swingLabController.verifyCurrentReviewItem()
                    }
                }
            }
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

    fun swingVerifierAction(action: String) {
        if (!BuildConfig.DEBUG) return
        viewModelScope.launch {
            when (action) {
                "fixtures" -> swingLabController.validateVerifierFixtures()
                "verify" -> swingLabController.verifyAllCandidates()
                "evaluate" -> swingLabController.evaluateVerifierAgainstLabels()
            }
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
            if (captureJob?.isActive == true || activeCaptureRepository != null) return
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
                    val captureRepository = repository(current)
                    activeCaptureRepository = captureRepository
                    captureRepository.startRecording { progress ->
                        when (progress) {
                            CaptureProgress.PREPARING ->
                                _state.value = AppState.Working(cameras, "Preparing", "Starting both cameras…")
                            CaptureProgress.RECORDING -> Unit
                            CaptureProgress.FINALIZING -> Unit
                            CaptureProgress.PROCESSING ->
                                _state.value = AppState.Working(cameras, "Processing", "Cameras are preparing the videos…")
                            CaptureProgress.DOWNLOADING ->
                                _state.value = AppState.Working(cameras, "Downloading", "Downloading both videos…")
                        }
                    }
                    _state.value = AppState.Recording(cameras, 0)
                    startRecordingTimer()
                } catch (error: Throwable) {
                    activeCaptureRepository = null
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

    fun stopRecording() {
        val recording = state.value as? AppState.Recording ?: return
        val captureRepository = activeCaptureRepository ?: return
        synchronized(captureJobLock) {
            if (captureJob?.isActive == true) return
            recordingTimerJob?.cancel()
            recordingTimerJob = null
            val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
                try {
                    _state.value = AppState.Working(
                        recording.cameras,
                        "Finalizing cameras",
                        "Stopping both cameras and preparing the videos…"
                    )
                    val session = captureRepository.stopRecording { progress ->
                        when (progress) {
                            CaptureProgress.FINALIZING,
                            CaptureProgress.PROCESSING -> _state.value = AppState.Working(
                                recording.cameras,
                                "Finalizing cameras",
                                "Both cameras are preparing the videos…"
                            )
                            CaptureProgress.DOWNLOADING -> _state.value = AppState.Working(
                                recording.cameras,
                                "Downloading",
                                "Downloading both videos…"
                            )
                            CaptureProgress.PREPARING,
                            CaptureProgress.RECORDING -> Unit
                        }
                    }
                    activeCaptureRepository = null
                    refreshVideoBank()
                    detectPostStopSwing(session, recording.cameras)
                } catch (error: Throwable) {
                    activeCaptureRepository = null
                    GolfCamLogger.error("Stop workflow failed", error)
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

    private fun startRecordingTimer() {
        recordingTimerJob?.cancel()
        val startedAt = SystemClock.elapsedRealtime()
        recordingTimerJob = viewModelScope.launch {
            while (isActive) {
                val elapsed = ((SystemClock.elapsedRealtime() - startedAt) / 1_000L).toInt()
                _state.update { current ->
                    if (current is AppState.Recording) current.copy(elapsedSeconds = elapsed)
                    else current
                }
                delay(250)
            }
        }
    }

    private suspend fun detectPostStopSwing(
        session: GolfSession,
        cameras: List<CameraUnit>
    ) {
        _state.value = AppState.Working(cameras, "Detecting swing", "Analyzing Face-On video…")
        runCatching {
            postStopSwingWorkflow.detectFaceOn(session, faceCameraId())
        }.onSuccess { detection ->
            val review = runCatching {
                postStopSwingWorkflow.prepareCandidateReview(session, detection)
            }
            _state.value = AppState.SwingSelection(
                cameras = cameras,
                rawSession = session,
                detection = detection,
                candidateReview = review.getOrNull(),
                error = review.exceptionOrNull()?.let(::userMessage)
            )
        }.onFailure { error ->
            GolfCamLogger.error("Post-stop swing detection failed", error)
            _state.value = AppState.SwingSelection(
                cameras = cameras,
                rawSession = session,
                detection = null,
                error = userMessage(error)
            )
        }
    }

    fun retryPostStopDetection() {
        val selection = state.value as? AppState.SwingSelection ?: return
        viewModelScope.launch {
            detectPostStopSwing(selection.rawSession, selection.cameras)
        }
    }

    fun selectPostStopSwing(candidateIndex: Int) {
        val selection = state.value as? AppState.SwingSelection ?: return
        val detection = selection.detection ?: return
        if (detection.candidates.getOrNull(candidateIndex) == null) return
        viewModelScope.launch {
            _state.value = AppState.Working(
                selection.cameras,
                "Creating trimmed pair",
                "Frame-accurate synchronized trimming…"
            )
            runCatching {
                postStopSwingWorkflow.trimCandidate(
                    selection.rawSession,
                    detection,
                    candidateIndex
                )
            }.onSuccess { result ->
                _state.value = AppState.Review(postStopSwingWorkflow.trimmedSession(result))
            }.onFailure { error ->
                GolfCamLogger.error("Post-stop swing trim failed", error)
                _state.value = selection.copy(error = userMessage(error))
            }
        }
    }

    fun previousPostStopSwingCandidate() {
        _state.update { current ->
            val selection = current as? AppState.SwingSelection ?: return@update current
            val review = selection.candidateReview ?: return@update current
            selection.copy(candidateReview = review.previous(), error = null)
        }
    }

    fun nextPostStopSwingCandidate() {
        _state.update { current ->
            val selection = current as? AppState.SwingSelection ?: return@update current
            val review = selection.candidateReview ?: return@update current
            selection.copy(candidateReview = review.next(), error = null)
        }
    }

    fun reviewRawPostStopCapture() {
        val selection = state.value as? AppState.SwingSelection ?: return
        _state.value = AppState.Review(selection.rawSession)
    }

    private fun faceCameraId(): String? = latestSystemMembership.camera1
        ?.takeIf { it.role == CameraRole.FACE }
        ?.deviceId
        ?: latestSystemMembership.camera2?.takeIf { it.role == CameraRole.FACE }?.deviceId


    fun openSettings() {
        _managedCameraNavigation.value = null
        _showSettings.value = true
        refreshVideoBank()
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

    private fun openAddGolfCamLoaded(reprovisionDeviceId: String? = null) {
        addGolfCamStateJob?.cancel()
        val setupCredential = SetupNetworkCredential.fromConfiguredValue(
            BuildConfig.GOLFCAM_SETUP_PASSWORD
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
        if (controller.state.value.step == AddGolfCamStep.INTRO) {
            controller.findCameras()
        }
    }

    fun startChangeWifi(role: CameraRole) {
        viewModelScope.launch {
            val member = latestSystemMembership.members.firstOrNull { it.role == role }
            if (member == null) {
                _testResults.update { it + (role to "The selected GolfCam is not in the saved system.") }
                return@launch
            }
            _testResults.update {
                it + (role to "Put ${setupSsidForDeviceId(member.deviceId)} into setup mode, then select it.")
            }
            openAddGolfCamLoaded(member.deviceId)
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

    fun beginSwingLabVideoSelection() {
        if (BuildConfig.DEBUG) swingLabController.beginVideoSelection()
    }

    fun acceptSwingLabVideo(sourceUri: String?) {
        if (!BuildConfig.DEBUG) return
        viewModelScope.launch { swingLabController.acceptVideo(sourceUri) }
    }

    fun runSwingLabDetection() {
        if (!BuildConfig.DEBUG) return
        viewModelScope.launch { swingLabController.analyze() }
    }

    fun runSwingLabSavedCapture(captureId: String) {
        if (!BuildConfig.DEBUG) return
        swingLabController.selectSavedCapture(captureId)
        viewModelScope.launch { swingLabController.analyze() }
    }

    fun analyzeAllSwingLabCaptures() {
        if (!BuildConfig.DEBUG || swingLabBatchJob?.isActive == true) return
        swingLabBatchJob = viewModelScope.launch {
            swingLabController.analyzeAllSavedCaptures()
            swingLabController.verifyAllCandidates()
        }
    }

    fun cancelSwingLabBatch() {
        if (BuildConfig.DEBUG) swingLabBatchJob?.cancel()
    }

    fun continueSwingLabReview() {
        if (BuildConfig.DEBUG) viewModelScope.launch { swingLabController.continueReview() }
    }

    fun reviewAllSwingLabCandidates() {
        if (BuildConfig.DEBUG) viewModelScope.launch {
            swingLabController.startReview(unlabeledOnly = false)
        }
    }

    fun reviewUnlabeledSwingLabCandidates() {
        if (BuildConfig.DEBUG) viewModelScope.launch {
            swingLabController.startReview(unlabeledOnly = true)
        }
    }

    fun previousSwingLabReviewItem() {
        if (BuildConfig.DEBUG) swingLabController.previousReviewItem()
    }

    fun skipSwingLabReviewItem() {
        if (BuildConfig.DEBUG) swingLabController.skipReviewItem()
    }

    fun closeSwingLabReview() {
        if (BuildConfig.DEBUG) swingLabController.closeReview()
    }

    fun labelCurrentSwingLabReviewItem(
        label: SwingLabDeveloperLabel,
        subtype: SwingLabNotSwingSubtype? = null
    ) {
        if (!BuildConfig.DEBUG) return
        viewModelScope.launch { swingLabController.labelCurrentReviewItem(label, subtype) }
    }

    fun exportSwingVerifierTrainingSet() {
        if (!BuildConfig.DEBUG) return
        viewModelScope.launch { swingLabController.exportSwingVerifierTrainingSet() }
    }

    fun validateCurrentSwingLabBallState() {
        if (!BuildConfig.DEBUG) return
        viewModelScope.launch { swingLabController.validateCurrentReviewItem() }
    }

    fun debugCurrentSwingLabOnnxFrame(view: BallCameraView, ignoreRoi: Boolean) {
        if (!BuildConfig.DEBUG) return
        viewModelScope.launch { swingLabController.debugCurrentOnnxFrame(view, ignoreRoi) }
    }

    fun evaluateSwingLabBallValidator() {
        if (!BuildConfig.DEBUG) return
        viewModelScope.launch { swingLabController.evaluateBallValidatorAgainstLabels() }
    }

    fun setSwingLabBallRoi(view: BallCameraView, roi: NormalizedRoi) {
        if (BuildConfig.DEBUG) viewModelScope.launch { swingLabController.setBallRoi(view, roi) }
    }

    fun setSwingLabBallConfiguration(view: BallCameraView, configuration: BallValidatorConfiguration) {
        if (BuildConfig.DEBUG) viewModelScope.launch {
            swingLabController.setBallConfiguration(view, configuration)
        }
    }

    fun markSwingLabMissedSwing(captureId: String) {
        if (!BuildConfig.DEBUG) return
        viewModelScope.launch { swingLabController.markMissedSwing(captureId) }
    }

    fun previewSwingLabCandidate(candidateIndex: Int) {
        if (BuildConfig.DEBUG) swingLabController.previewCandidate(candidateIndex)
    }

    fun closeSwingLabPreview() {
        if (BuildConfig.DEBUG) swingLabController.closePreview()
    }

    fun labelSwingLabCandidate(candidateIndex: Int, label: SwingLabDeveloperLabel) {
        if (!BuildConfig.DEBUG) return
        viewModelScope.launch { swingLabController.labelCandidate(candidateIndex, label) }
    }

    fun markSwingLabUndetectedSwing() {
        if (!BuildConfig.DEBUG) return
        viewModelScope.launch { swingLabController.labelUndetectedSwing() }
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
            val (captures, labCaptures) = withContext(Dispatchers.IO) {
                val listed = localCaptureBank.listCaptures()
                listed to if (BuildConfig.DEBUG) listed.map(::toSwingLabSavedCapture) else emptyList()
            }
            _videoBankState.value = VideoBankState(captures = captures)
            if (BuildConfig.DEBUG) swingLabController.setSavedCaptures(labCaptures)
            val videos = captures.map { capture ->
                SwingBenchmarkVideo(capture.id, "${capture.id} · Face-On")
            }
            _swingBenchmarkState.update { current ->
                current.copy(
                    videos = videos,
                    selectedVideoId = current.selectedVideoId
                        ?.takeIf { selected -> videos.any { it.id == selected } }
                        ?: videos.firstOrNull()?.id
                )
            }
        }
    }

    fun selectSwingBenchmarkVideo(videoId: String) {
        _swingBenchmarkState.update { current ->
            if (current.videos.none { it.id == videoId } || current.running ||
                current.planningTrim || current.trimming
            ) current
            else current.copy(
                selectedVideoId = videoId,
                result = null,
                error = null,
                selectedCandidateIndex = null,
                trimPlan = null,
                trimResult = null,
                trimError = null
            )
        }
    }

    fun benchmarkSwingDetection() {
        val benchmarkState = _swingBenchmarkState.value
        if (benchmarkState.running || benchmarkState.planningTrim || benchmarkState.trimming) return
        val selectedId = benchmarkState.selectedVideoId ?: return
        val capture = _videoBankState.value.captures.firstOrNull { it.id == selectedId }
        if (capture == null) {
            _swingBenchmarkState.update { it.copy(error = "Selected local recording is unavailable") }
            return
        }
        val sourceFile = runCatching { File(URI(capture.session.faceVideoUrl)) }.getOrNull()
        if (sourceFile == null) {
            _swingBenchmarkState.update { it.copy(error = "Selected recording path is invalid") }
            return
        }
        _swingBenchmarkState.update { it.copy(running = true, result = null, error = null) }
        viewModelScope.launch {
            runCatching {
                swingDetectionEngine.analyze(
                    LocalVideo(
                        id = capture.id,
                        path = sourceFile.absolutePath,
                        recordingStartedAtSeconds =
                            capture.session.faceRecordingStartedAtSeconds,
                        sourceCameraId = latestSystemMembership.camera1
                            ?.takeIf { it.role == CameraRole.FACE }
                            ?.deviceId
                            ?: latestSystemMembership.camera2
                                ?.takeIf { it.role == CameraRole.FACE }
                                ?.deviceId
                    )
                )
            }.onSuccess { result ->
                GolfCamLogger.debug(swingDetectionBenchmarkLog(result))
                _swingBenchmarkState.update {
                    it.copy(
                        running = false,
                        result = result,
                        error = null,
                        selectedCandidateIndex = null,
                        trimPlan = null,
                        trimResult = null,
                        trimError = null
                    )
                }
            }.onFailure { error ->
                GolfCamLogger.error("Swing detection benchmark failed", error)
                _swingBenchmarkState.update {
                    it.copy(
                        running = false,
                        error = error.message ?: "Swing detection benchmark failed"
                    )
                }
            }
        }
    }

    fun selectSwingCandidate(candidateIndex: Int) {
        val state = _swingBenchmarkState.value
        if (state.running || state.planningTrim || state.trimming) return
        val result = state.result ?: return
        val candidate = result.candidates.getOrNull(candidateIndex) ?: return
        val capture = _videoBankState.value.captures
            .firstOrNull { it.id == state.selectedVideoId }
        if (capture == null) {
            _swingBenchmarkState.update { it.copy(trimError = "Selected capture is unavailable") }
            return
        }
        _swingBenchmarkState.update {
            it.copy(
                selectedCandidateIndex = candidateIndex,
                planningTrim = true,
                trimPlan = null,
                trimResult = null,
                trimError = null
            )
        }
        viewModelScope.launch {
            runCatching {
                val faceFile = File(URI(capture.session.faceVideoUrl))
                val dtlFile = File(URI(capture.session.dtlVideoUrl))
                val (faceDuration, dtlDuration) = withContext(Dispatchers.IO) {
                    mp4MetadataReader.durationSeconds(faceFile) to
                        mp4MetadataReader.durationSeconds(dtlFile)
                }
                swingTrimPlanner.plan(
                    candidate,
                    CameraRecordingTiming(
                        CameraRole.FACE,
                        capture.session.faceRecordingStartedAtSeconds,
                        faceDuration
                    ),
                    CameraRecordingTiming(
                        CameraRole.DTL,
                        capture.session.dtlRecordingStartedAtSeconds,
                        dtlDuration
                    )
                )
            }.onSuccess { plan ->
                _swingBenchmarkState.update { current ->
                    if (current.selectedVideoId != capture.id ||
                        current.selectedCandidateIndex != candidateIndex
                    ) current
                    else current.copy(planningTrim = false, trimPlan = plan, trimError = null)
                }
            }.onFailure { error ->
                _swingBenchmarkState.update { current ->
                    if (current.selectedVideoId != capture.id ||
                        current.selectedCandidateIndex != candidateIndex
                    ) current
                    else current.copy(
                        planningTrim = false,
                        trimPlan = null,
                        trimError = error.message ?: "Could not plan synchronized trim"
                    )
                }
            }
        }
    }

    fun createTrimmedSwingPair() {
        val state = _swingBenchmarkState.value
        if (state.trimming || state.planningTrim || state.running) return
        val plan = state.trimPlan ?: return
        val capture = _videoBankState.value.captures
            .firstOrNull { it.id == state.selectedVideoId }
        if (capture == null) {
            _swingBenchmarkState.update { it.copy(trimError = "Selected capture is unavailable") }
            return
        }
        _swingBenchmarkState.update {
            it.copy(trimming = true, trimResult = null, trimError = null)
        }
        viewModelScope.launch {
            runCatching {
                trimProcessor.createTrimmedPair(
                    capture.id,
                    File(URI(capture.session.faceVideoUrl)),
                    File(URI(capture.session.dtlVideoUrl)),
                    plan
                )
            }.onSuccess { trimResult ->
                GolfCamLogger.debug(
                    "swing_trim capture=${capture.id} " +
                        "face_seconds=${trimResult.faceOnOutput.outputDurationSeconds} " +
                        "dtl_seconds=${trimResult.dtlOutput.outputDurationSeconds} " +
                        "backend=${trimResult.faceOnOutput.trimBackend.name} " +
                        "requested_start_delta=" +
                        "${trimResult.requestedAbsoluteStartDifferenceSeconds} " +
                        "actual_start_delta=${trimResult.actualAbsoluteStartDifferenceSeconds} " +
                        "face_requested_start=" +
                        "${trimResult.faceOnOutput.requestedLocalStartSeconds} " +
                        "face_preceding_keyframe=" +
                        "${trimResult.faceOnOutput.precedingKeyframeStartSeconds} " +
                        "dtl_requested_start=${trimResult.dtlOutput.requestedLocalStartSeconds} " +
                        "dtl_preceding_keyframe=" +
                        "${trimResult.dtlOutput.precedingKeyframeStartSeconds}"
                )
                _swingBenchmarkState.update {
                    it.copy(trimming = false, trimResult = trimResult, trimError = null)
                }
            }.onFailure { error ->
                GolfCamLogger.error("Synchronized swing trim failed", error)
                _swingBenchmarkState.update {
                    it.copy(
                        trimming = false,
                        trimError = error.message ?: "Synchronized trim failed"
                    )
                }
            }
        }
    }

    fun openTrimmedSwingPair() {
        val result = _swingBenchmarkState.value.trimResult ?: return
        _showSettings.value = false
        reviewReturnsToBank = false
        _state.value = AppState.Review(
            GolfSession(
                id = "${result.plan.canonicalWindow.candidate.startSeconds}-trimmed",
                faceVideoUrl = File(result.faceOnOutput.outputPath).toURI().toString(),
                dtlVideoUrl = File(result.dtlOutput.outputPath).toURI().toString(),
                faceRecordingStartedAtSeconds =
                    result.plan.faceOnTrim.recordingStartedAtSeconds +
                    result.faceOnOutput.actualLocalStartSeconds,
                dtlRecordingStartedAtSeconds = result.plan.dtlTrim.recordingStartedAtSeconds +
                    result.dtlOutput.actualLocalStartSeconds
            )
        )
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

    private fun toSwingLabSavedCapture(capture: LocalCapture): SwingLabSavedCapture {
        val face = runCatching { File(URI(capture.session.faceVideoUrl)) }.getOrNull()
        val dtl = runCatching { File(URI(capture.session.dtlVideoUrl)) }.getOrNull()
        val faceAvailable = face?.isFile == true && face.canRead()
        val dtlAvailable = dtl?.isFile == true && dtl.canRead()
        return SwingLabSavedCapture(
            captureId = capture.id,
            capturedAtMillis = capture.capturedAtMillis,
            facePath = face?.absolutePath,
            dtlPath = dtl?.absolutePath,
            faceAvailable = faceAvailable,
            dtlAvailable = dtlAvailable,
            faceBytes = capture.faceBytes,
            dtlBytes = capture.dtlBytes,
            faceDurationSeconds = face?.takeIf { faceAvailable }
                ?.let { runCatching { mp4MetadataReader.durationSeconds(it) }.getOrNull() },
            faceRecordingStartedAtSeconds = capture.session.faceRecordingStartedAtSeconds,
            dtlRecordingStartedAtSeconds = capture.session.dtlRecordingStartedAtSeconds,
            faceVideoIdentity = face?.takeIf { faceAvailable }?.let(::stableLabFileIdentity),
            dtlVideoIdentity = dtl?.takeIf { dtlAvailable }?.let(::stableLabFileIdentity),
            dtlDurationSeconds = dtl?.takeIf { dtlAvailable }
                ?.let { runCatching { mp4MetadataReader.durationSeconds(it) }.getOrNull() }
        )
    }

    private fun stableLabFileIdentity(file: File): String =
        "${file.absolutePath}|${file.length()}|${file.lastModified()}"

    private fun userMessage(error: Throwable): String =
        generateSequence(error) { it.cause }.last().message
            ?: error.message
            ?: "GolfCam operation failed."

    override fun onCleared() {
        swingLabVideoImporter.clear()
        swingLabBallValidator.close()
        super.onCleared()
    }
}
