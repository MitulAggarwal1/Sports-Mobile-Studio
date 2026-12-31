package com.golfcam.app.ui

import androidx.compose.runtime.Composable
import com.golfcam.app.AppState
import com.golfcam.app.VideoBankState
import com.golfcam.app.data.CameraAlignmentUiState
import com.golfcam.app.data.LocalCapture
import com.golfcam.app.data.ProvisioningNetwork
import com.golfcam.app.data.settings.GolfCamSettings
import com.golfcam.app.data.settings.GolfCamSystemMembership
import com.golfcam.app.data.swing.SwingDetectionLabState
import com.golfcam.app.data.swing.SwingLabDeveloperLabel
import com.golfcam.app.data.swing.SwingLabNotSwingSubtype
import com.golfcam.app.data.swing.NormalizedRoi
import com.golfcam.app.data.swing.BallCameraView
import com.golfcam.app.data.swing.BallValidatorConfiguration
import com.golfcam.app.domain.CameraRole
import com.golfcam.app.ui.screens.*

@Composable
fun GolfCamApp(
    state: AppState,
    showSettings: Boolean,
    showCameraSetup: Boolean,
    cameraSetupState: CameraSetupState,
    showAddGolfCam: Boolean,
    addGolfCamState: AddGolfCamState,
    showVideoBank: Boolean,
    showCameraAlignment: Boolean,
    cameraAlignmentState: CameraAlignmentUiState,
    videoBankState: VideoBankState,
    settings: GolfCamSettings,
    systemMembership: GolfCamSystemMembership,
    managedCameraNavigation: ManagedCameraNavigation?,
    debugToolsEnabled: Boolean,
    testResults: Map<CameraRole, String>,
    swingBenchmarkState: SwingDetectionBenchmarkState,
    swingDetectionLabState: SwingDetectionLabState,
    onDiscover: () -> Unit,
    onRecord: () -> Unit,
    onStopRecording: () -> Unit,
    onUsePostStopCandidate: (Int) -> Unit,
    onPreviousPostStopCandidate: () -> Unit,
    onNextPostStopCandidate: () -> Unit,
    onRetryPostStopDetection: () -> Unit,
    onReviewRawPostStop: () -> Unit,
    onBackToCameras: () -> Unit,
    onOpenVideoBank: () -> Unit,
    onCloseVideoBank: () -> Unit,
    onRefreshVideoBank: () -> Unit,
    onOpenBankCapture: (LocalCapture) -> Unit,
    onOpenSettings: () -> Unit,
    onOpenAddGolfCam: () -> Unit,
    onCloseAddGolfCam: () -> Unit,
    onFindSetupCameras: () -> Unit,
    onSelectSetupCamera: (String, String) -> Unit,
    onSelectProvisioningWifi: (ProvisioningNetwork) -> Unit,
    onOpenManualProvisioningSsid: () -> Unit,
    onManualProvisioningSsidChange: (String) -> Unit,
    onManualProvisioningNetworkOpenChange: (Boolean) -> Unit,
    onContinueManualProvisioningSsid: () -> Unit,
    onProvisioningWifiPasswordChange: (String) -> Unit,
    onSubmitProvisioningWifi: () -> Unit,
    onRetryAddGolfCamDiscovery: () -> Unit,
    onRetryAddGolfCamSetup: () -> Unit,
    onContinueAddGolfCamOnboarding: () -> Unit,
    onAssignAddGolfCamFaceOn: (String) -> Unit,
    onSaveAddGolfCamRoles: () -> Unit,
    onRetryAddGolfCamRoles: () -> Unit,
    onRetryAddGolfCamVerification: () -> Unit,
    onOpenAlignmentAfterOnboarding: () -> Unit,
    onManageSavedCameraFromAddGolfCam: (String) -> Unit,
    onManageSavedCameraFromSettings: (String) -> Unit,
    onCloseSavedCameraManagement: () -> Unit,
    onOpenGolfCamSystemManagement: () -> Unit,
    onResetGolfCamOnboarding: (Boolean) -> Unit,
    onCloseSettings: () -> Unit,
    onOpenCameraSetup: (GolfCamSettings) -> Unit,
    onChangeGolfCamWifi: (CameraRole) -> Unit,
    onRemoveSavedGolfCam: (String) -> Unit,
    onCloseCameraSetup: () -> Unit,
    onRefreshCameraConfig: (CameraRole) -> Unit,
    onCameraBitrateChange: (CameraRole, String) -> Unit,
    onCameraExposureChange: (CameraRole, ExposureMode) -> Unit,
    onCameraManualShutterChange: (CameraRole, String) -> Unit,
    onRestoreRecommendedCameraConfig: (CameraRole) -> Unit,
    onSaveCameraConfig: (CameraRole) -> Unit,
    onSaveSettings: (GolfCamSettings) -> Unit,
    onTestCamera: (CameraRole) -> Unit,
    onRestoreDefaults: () -> Unit,
    onSelectSwingLabVideo: () -> Unit,
    onAnalyzeAllSwingLabCaptures: () -> Unit,
    onCancelSwingLabBatch: () -> Unit,
    onContinueSwingLabReview: () -> Unit,
    onReviewAllSwingLabCandidates: () -> Unit,
    onReviewUnlabeledSwingLabCandidates: () -> Unit,
    onPreviousSwingLabReviewItem: () -> Unit,
    onSkipSwingLabReviewItem: () -> Unit,
    onCloseSwingLabReview: () -> Unit,
    onLabelCurrentSwingLabReviewItem: (SwingLabDeveloperLabel, SwingLabNotSwingSubtype?) -> Unit,
    onExportSwingVerifierTrainingSet: () -> Unit,
    onSwingVerifierAction: (String) -> Unit,
    onValidateCurrentSwingLabBallState: () -> Unit,
    onDebugCurrentSwingLabOnnxFrame: (BallCameraView, Boolean) -> Unit,
    onEvaluateSwingLabBallValidator: () -> Unit,
    onSwingLabBallConfigurationChange: (BallCameraView, BallValidatorConfiguration) -> Unit,
    onMarkSwingLabMissedSwing: (String) -> Unit,
    onRunSwingLabSavedCapture: (String) -> Unit,
    onRunSwingLabDetection: () -> Unit,
    onPreviewSwingLabCandidate: (Int) -> Unit,
    onCloseSwingLabPreview: () -> Unit,
    onLabelSwingLabCandidate: (Int, SwingLabDeveloperLabel) -> Unit,
    onMarkSwingLabUndetectedSwing: () -> Unit,
    onSelectSwingBenchmarkVideo: (String) -> Unit,
    onBenchmarkSwingDetection: () -> Unit,
    onSelectSwingCandidate: (Int) -> Unit,
    onCreateTrimmedSwingPair: () -> Unit,
    onOpenTrimmedSwingPair: () -> Unit,
    onOpenCameraAlignment: () -> Unit,
    onCloseCameraAlignment: () -> Unit,
    onRefreshAlignment: () -> Unit,
    onToggleAlignmentPaused: () -> Unit,
    onRetryAlignment: (CameraRole) -> Unit,
    onSetAlignmentGuidesVisible: (Boolean) -> Unit,
    onAlignmentLifecycleActive: (Boolean) -> Unit
) {
    if (showAddGolfCam) {
        AddGolfCamScreen(
            state = addGolfCamState,
            onBack = onCloseAddGolfCam,
            onFind = onFindSetupCameras,
            onSelectCamera = onSelectSetupCamera,
            onSelectWifi = onSelectProvisioningWifi,
            onOpenManualSsid = onOpenManualProvisioningSsid,
            onManualSsidChange = onManualProvisioningSsidChange,
            onManualNetworkOpenChange = onManualProvisioningNetworkOpenChange,
            onContinueManualSsid = onContinueManualProvisioningSsid,
            onWifiPasswordChange = onProvisioningWifiPasswordChange,
            onSubmit = onSubmitProvisioningWifi,
            onRetryDiscovery = onRetryAddGolfCamDiscovery,
            onRetrySetup = onRetryAddGolfCamSetup,
            onContinueOnboarding = onContinueAddGolfCamOnboarding,
            onAssignFaceOn = onAssignAddGolfCamFaceOn,
            onSaveRoles = onSaveAddGolfCamRoles,
            onRetryRoles = onRetryAddGolfCamRoles,
            onRetryVerification = onRetryAddGolfCamVerification,
            onOpenAlignment = onOpenAlignmentAfterOnboarding,
            onManageCamera = onManageSavedCameraFromAddGolfCam,
            onReplaceCamera = onOpenGolfCamSystemManagement,
            onResetOnboarding = { onResetGolfCamOnboarding(true) },
            debugToolsEnabled = debugToolsEnabled,
            onDone = onCloseAddGolfCam
        )
        return
    }
    if (managedCameraNavigation != null) {
        val member = managedSavedCamera(systemMembership, managedCameraNavigation.deviceId)
        if (member != null) {
            val status = savedCameraPresentations(systemMembership, testResults)
                .firstOrNull { it.deviceId == member.deviceId }
                ?.connectionStatus
            ManagedGolfCamScreen(
                member = member,
                status = status,
                onBack = onCloseSavedCameraManagement,
                onChangeWifi = onChangeGolfCamWifi,
                onRemoveFromApp = onRemoveSavedGolfCam
            )
            return
        }
    }
    if (showCameraSetup) {
        CameraSetupScreen(
            state = cameraSetupState,
            onBack = onCloseCameraSetup,
            onRefresh = onRefreshCameraConfig,
            onBitrateChange = onCameraBitrateChange,
            onExposureChange = onCameraExposureChange,
            onManualShutterChange = onCameraManualShutterChange,
            onRestoreRecommended = onRestoreRecommendedCameraConfig,
            onSave = onSaveCameraConfig
        )
        return
    }
    if (showCameraAlignment) {
        CameraAlignmentScreen(
            state = cameraAlignmentState,
            onBack = onCloseCameraAlignment,
            onReady = onCloseCameraAlignment,
            onRefresh = onRefreshAlignment,
            onTogglePaused = onToggleAlignmentPaused,
            onRetry = onRetryAlignment,
            onShowGuides = onSetAlignmentGuidesVisible,
            onLifecycleActive = onAlignmentLifecycleActive
        )
        return
    }
    if (showSettings) {
        SettingsScreen(
            saved = settings,
            membership = systemMembership,
            testResults = testResults,
            debugToolsEnabled = debugToolsEnabled,
            swingBenchmarkState = swingBenchmarkState,
            swingDetectionLabState = swingDetectionLabState,
            onBack = onCloseSettings,
            onSave = onSaveSettings,
            onTestCamera = onTestCamera,
            onRestoreDefaults = onRestoreDefaults,
            onSelectSwingLabVideo = onSelectSwingLabVideo,
            onAnalyzeAllSwingLabCaptures = onAnalyzeAllSwingLabCaptures,
            onCancelSwingLabBatch = onCancelSwingLabBatch,
            onContinueSwingLabReview = onContinueSwingLabReview,
            onReviewAllSwingLabCandidates = onReviewAllSwingLabCandidates,
            onReviewUnlabeledSwingLabCandidates = onReviewUnlabeledSwingLabCandidates,
            onPreviousSwingLabReviewItem = onPreviousSwingLabReviewItem,
            onSkipSwingLabReviewItem = onSkipSwingLabReviewItem,
            onCloseSwingLabReview = onCloseSwingLabReview,
            onLabelCurrentSwingLabReviewItem = onLabelCurrentSwingLabReviewItem,
            onExportSwingVerifierTrainingSet = onExportSwingVerifierTrainingSet,
            onSwingVerifierAction = onSwingVerifierAction,
            onValidateCurrentSwingLabBallState = onValidateCurrentSwingLabBallState,
            onDebugCurrentSwingLabOnnxFrame = onDebugCurrentSwingLabOnnxFrame,
            onEvaluateSwingLabBallValidator = onEvaluateSwingLabBallValidator,
            onSwingLabBallConfigurationChange = onSwingLabBallConfigurationChange,
            onMarkSwingLabMissedSwing = onMarkSwingLabMissedSwing,
            onRunSwingLabSavedCapture = onRunSwingLabSavedCapture,
            onRunSwingLabDetection = onRunSwingLabDetection,
            onPreviewSwingLabCandidate = onPreviewSwingLabCandidate,
            onCloseSwingLabPreview = onCloseSwingLabPreview,
            onLabelSwingLabCandidate = onLabelSwingLabCandidate,
            onMarkSwingLabUndetectedSwing = onMarkSwingLabUndetectedSwing,
            onOpenCameraSetup = onOpenCameraSetup,
            onManageCamera = onManageSavedCameraFromSettings,
            onResetOnboarding = onResetGolfCamOnboarding,
            onRefreshSavedStatus = onDiscover,
            onSelectSwingBenchmarkVideo = onSelectSwingBenchmarkVideo,
            onBenchmarkSwingDetection = onBenchmarkSwingDetection,
            onSelectSwingCandidate = onSelectSwingCandidate,
            onCreateTrimmedSwingPair = onCreateTrimmedSwingPair,
            onOpenTrimmedSwingPair = onOpenTrimmedSwingPair
        )
        return
    }
    if (showVideoBank) {
        VideoBankScreen(
            captures = videoBankState.captures,
            loading = videoBankState.loading,
            onBack = onCloseVideoBank,
            onRefresh = onRefreshVideoBank,
            onOpenCapture = onOpenBankCapture
        )
        return
    }
    when (state) {
        is AppState.Discovering -> CameraScreen(
            emptyList(), true, onDiscover, onRecord, onOpenVideoBank, onOpenSettings, onOpenAddGolfCam,
            onOpenCameraAlignment, settings.operatingMode == com.golfcam.app.data.settings.OperatingMode.DEMO,
            state.status
        )
        is AppState.Ready -> CameraScreen(
            state.cameras, false, onDiscover, onRecord, onOpenVideoBank, onOpenSettings, onOpenAddGolfCam,
            onOpenCameraAlignment,
            settings.operatingMode == com.golfcam.app.data.settings.OperatingMode.DEMO ||
                CameraRole.entries.all { role ->
                    state.cameras.firstOrNull { it.role == role }?.host?.isNotBlank() == true
                },
            state.discoveryStatus
        )
        is AppState.Recording -> RecordingScreen(
            state.cameras,
            state.elapsedSeconds,
            onStopRecording
        )
        is AppState.Working -> RecordingScreen(
            state.cameras,
            0,
            onStopRecording,
            preparingReview = true,
            title = state.title,
            detail = state.detail
        )
        is AppState.SwingSelection -> PostStopSwingScreen(
            detection = state.detection,
            candidateReview = state.candidateReview,
            error = state.error,
            onUseCandidate = onUsePostStopCandidate,
            onPreviousCandidate = onPreviousPostStopCandidate,
            onNextCandidate = onNextPostStopCandidate,
            onRetryDetection = onRetryPostStopDetection,
            onReviewRaw = onReviewRawPostStop
        )
        is AppState.Review -> ReviewScreen(state.session, onBackToCameras)
        is AppState.Error -> ErrorScreen(state.message, onDiscover)
    }
}
