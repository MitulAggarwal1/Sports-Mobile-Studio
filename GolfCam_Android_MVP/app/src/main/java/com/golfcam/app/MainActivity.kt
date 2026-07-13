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
                val settings by viewModel.settings.collectAsStateWithLifecycle()
                val keyConfigured by viewModel.keyConfigured.collectAsStateWithLifecycle()
                val testResults by viewModel.testResults.collectAsStateWithLifecycle()
                val pendingHostKey by viewModel.pendingHostKey.collectAsStateWithLifecycle()
                val discoveryDiagnostics by viewModel.discoveryDiagnostics.collectAsStateWithLifecycle()
                val manualSshDiagnostics by viewModel.manualSshDiagnostics.collectAsStateWithLifecycle()
                GolfCamApp(
                    state = state,
                    showSettings = showSettings,
                    settings = settings,
                    keyConfigured = keyConfigured,
                    testResults = testResults,
                    pendingHostKey = pendingHostKey,
                    discoveryDiagnostics = discoveryDiagnostics,
                    manualSshDiagnostics = manualSshDiagnostics,
                    onDiscover = viewModel::discover,
                    onRecord = viewModel::record,
                    onBackToCameras = viewModel::returnToCameras,
                    onOpenSettings = viewModel::openSettings,
                    onCloseSettings = viewModel::closeSettings,
                    onSaveSettings = viewModel::saveSettings,
                    onImportKey = viewModel::importPrivateKey,
                    onRemoveKey = viewModel::removePrivateKey,
                    onTestCamera = viewModel::testCamera,
                    onApproveHostKey = viewModel::approveHostKey,
                    onResetFingerprints = viewModel::resetFingerprints,
                    onRestoreDefaults = viewModel::restoreDefaults
                )
            }
        }
    }
}
