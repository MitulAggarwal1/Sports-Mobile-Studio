package com.golfcam.app

import android.Manifest
import android.os.Build
import android.os.Bundle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.golfcam.app.ui.GolfCamApp
import com.golfcam.app.ui.theme.GolfCamTheme
import com.golfcam.app.data.AndroidPairingCodeScanner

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
                val showAddGolfCam by viewModel.showAddGolfCam.collectAsStateWithLifecycle()
                val addGolfCamState by viewModel.addGolfCamState.collectAsStateWithLifecycle()
                val showVideoBank by viewModel.showVideoBank.collectAsStateWithLifecycle()
                val showCameraAlignment by viewModel.showCameraAlignment.collectAsStateWithLifecycle()
                val cameraAlignmentState by viewModel.cameraAlignmentState.collectAsStateWithLifecycle()
                val videoBankState by viewModel.videoBankState.collectAsStateWithLifecycle()
                val settings by viewModel.settings.collectAsStateWithLifecycle()
                val systemMembership by viewModel.systemMembership.collectAsStateWithLifecycle()
                val managedCameraNavigation by viewModel.managedCameraNavigation.collectAsStateWithLifecycle()
                val testResults by viewModel.testResults.collectAsStateWithLifecycle()
                val wifiPermissionLauncher = rememberLauncherForActivityResult(
                    ActivityResultContracts.RequestMultiplePermissions()
                ) { viewModel.openAddGolfCam() }
                val openAddGolfCam = {
                    val permissions = if (Build.VERSION.SDK_INT >= 33) {
                        arrayOf(Manifest.permission.NEARBY_WIFI_DEVICES)
                    } else {
                        arrayOf(
                            Manifest.permission.ACCESS_COARSE_LOCATION,
                            Manifest.permission.ACCESS_FINE_LOCATION
                        )
                    }
                    wifiPermissionLauncher.launch(permissions)
                }
                val pairingScanner = remember { AndroidPairingCodeScanner(this@MainActivity) }
                GolfCamApp(
                    state = state,
                    showSettings = showSettings,
                    showCameraSetup = showCameraSetup,
                    cameraSetupState = cameraSetupState,
                    showAddGolfCam = showAddGolfCam,
                    addGolfCamState = addGolfCamState,
                    showVideoBank = showVideoBank,
                    showCameraAlignment = showCameraAlignment,
                    cameraAlignmentState = cameraAlignmentState,
                    videoBankState = videoBankState,
                    settings = settings,
                    systemMembership = systemMembership,
                    managedCameraNavigation = managedCameraNavigation,
                    debugToolsEnabled = BuildConfig.DEBUG,
                    testResults = testResults,
                    onDiscover = viewModel::discover,
                    onRecord = viewModel::record,
                    onBackToCameras = viewModel::leaveReview,
                    onOpenVideoBank = viewModel::openVideoBank,
                    onCloseVideoBank = viewModel::closeVideoBank,
                    onRefreshVideoBank = viewModel::refreshVideoBank,
                    onOpenBankCapture = viewModel::openBankCapture,
                    onOpenSettings = viewModel::openSettings,
                    onOpenAddGolfCam = openAddGolfCam,
                    onCloseAddGolfCam = viewModel::closeAddGolfCam,
                    onFindSetupCameras = viewModel::findSetupCameras,
                    onScanSetupCamera = {
                        pairingScanner.scan(
                            viewModel::acceptGolfCamPairingCode,
                            viewModel::golfCamPairingScanFailed
                        )
                    },
                    onSelectSetupCamera = viewModel::selectSetupCamera,
                    onSelectProvisioningWifi = viewModel::selectProvisioningWifi,
                    onOpenManualProvisioningSsid = viewModel::openManualProvisioningSsid,
                    onManualProvisioningSsidChange = viewModel::setManualProvisioningSsid,
                    onManualProvisioningNetworkOpenChange = viewModel::setManualProvisioningNetworkOpen,
                    onContinueManualProvisioningSsid = viewModel::continueManualProvisioningSsid,
                    onProvisioningWifiPasswordChange = viewModel::setProvisioningWifiPassword,
                    onSubmitProvisioningWifi = viewModel::submitProvisioningWifi,
                    onRetryAddGolfCamDiscovery = viewModel::retryAddGolfCamDiscovery,
                    onRetryAddGolfCamSetup = viewModel::retryAddGolfCamSetup,
                    onContinueAddGolfCamOnboarding = viewModel::continueAddGolfCamOnboarding,
                    onAssignAddGolfCamFaceOn = viewModel::assignAddGolfCamFaceOn,
                    onSaveAddGolfCamRoles = viewModel::saveAddGolfCamRoles,
                    onRetryAddGolfCamRoles = viewModel::retryAddGolfCamRoles,
                    onRetryAddGolfCamVerification = viewModel::retryAddGolfCamVerification,
                    onOpenAlignmentAfterOnboarding = viewModel::openAlignmentAfterOnboarding,
                    onManageSavedCameraFromAddGolfCam = viewModel::manageSavedCameraFromAddGolfCam,
                    onManageSavedCameraFromSettings = viewModel::manageSavedCameraFromSettings,
                    onCloseSavedCameraManagement = viewModel::closeSavedCameraManagement,
                    onOpenGolfCamSystemManagement = viewModel::openGolfCamSystemManagement,
                    onResetGolfCamOnboarding = viewModel::resetGolfCamOnboardingData,
                    onCloseSettings = viewModel::closeSettings,
                    onOpenCameraSetup = viewModel::openCameraSetup,
                    onChangeGolfCamWifi = { role ->
                        viewModel.startChangeWifi(role) {
                            pairingScanner.scan(
                                { raw -> viewModel.changeWifiFromPairing(role, raw) },
                                { message -> viewModel.golfCamMaintenanceScanFailed(role, message) }
                            )
                        }
                    },
                    onFactoryResetGolfCam = { role ->
                        pairingScanner.scan(
                            { raw -> viewModel.factoryResetFromPairing(role, raw) },
                            { message -> viewModel.golfCamMaintenanceScanFailed(role, message) }
                        )
                    },
                    onRemoveSavedGolfCam = viewModel::removeSavedGolfCam,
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
