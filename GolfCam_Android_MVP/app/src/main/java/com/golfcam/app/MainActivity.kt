package com.golfcam.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.golfcam.app.ui.GolfCamApp
import com.golfcam.app.ui.theme.GolfCamTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            GolfCamTheme {
                val viewModel: MainViewModel = viewModel()
                val state by viewModel.state.collectAsStateWithLifecycle()
                val showSettings by viewModel.showSettings.collectAsStateWithLifecycle()
                val showCameraSetup by viewModel.showCameraSetup.collectAsStateWithLifecycle()
                val cameraSetupState by viewModel.cameraSetupState.collectAsStateWithLifecycle()
                val showVideoBank by viewModel.showVideoBank.collectAsStateWithLifecycle()
                val showCameraAlignment by viewModel.showCameraAlignment.collectAsStateWithLifecycle()
                val cameraAlignmentState by viewModel.cameraAlignmentState.collectAsStateWithLifecycle()
                val videoBankState by viewModel.videoBankState.collectAsStateWithLifecycle()
                val settings by viewModel.settings.collectAsStateWithLifecycle()
                val testResults by viewModel.testResults.collectAsStateWithLifecycle()
                GolfCamApp(
                    state = state,
                    showSettings = showSettings,
                    showCameraSetup = showCameraSetup,
                    cameraSetupState = cameraSetupState,
                    showVideoBank = showVideoBank,
                    showCameraAlignment = showCameraAlignment,
                    cameraAlignmentState = cameraAlignmentState,
                    videoBankState = videoBankState,
                    settings = settings,
                    testResults = testResults,
                    onDiscover = viewModel::discover,
                    onRecord = viewModel::record,
                    onBackToCameras = viewModel::leaveReview,
                    onOpenVideoBank = viewModel::openVideoBank,
                    onCloseVideoBank = viewModel::closeVideoBank,
                    onRefreshVideoBank = viewModel::refreshVideoBank,
                    onOpenBankCapture = viewModel::openBankCapture,
                    onOpenSettings = viewModel::openSettings,
                    onCloseSettings = viewModel::closeSettings,
                    onOpenCameraSetup = viewModel::openCameraSetup,
                    onCloseCameraSetup = viewModel::closeCameraSetup,
                    onRefreshCameraConfig = viewModel::refreshCameraConfig,
                    onCameraBitrateChange = viewModel::setCameraBitrate,
                    onCameraExposureChange = viewModel::setCameraExposure,
                    onCameraManualShutterChange = viewModel::setCameraManualShutter,
                    onRestoreRecommendedCameraConfig =
                        viewModel::restoreRecommendedCameraConfig,
                    onSaveCameraConfig = viewModel::saveCameraConfig,
                    onSaveSettings = viewModel::saveSettings,
                    onTestCamera = viewModel::testCamera,
                    onRestoreDefaults = viewModel::restoreDefaults,
                    onOpenCameraAlignment = viewModel::openCameraAlignment,
                    onCloseCameraAlignment = viewModel::closeCameraAlignment,
                    onRefreshAlignment = viewModel::refreshAlignment,
                    onToggleAlignmentPaused = viewModel::toggleAlignmentPaused,
                    onRetryAlignment = viewModel::retryAlignment,
                    onSetAlignmentGuidesVisible = viewModel::setAlignmentGuidesVisible,
                    onAlignmentLifecycleActive = viewModel::setAlignmentLifecycleActive
                )
            }
        }
    }
}
