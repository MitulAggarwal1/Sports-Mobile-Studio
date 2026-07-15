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
                val showVideoBank by viewModel.showVideoBank.collectAsStateWithLifecycle()
                val videoBankState by viewModel.videoBankState.collectAsStateWithLifecycle()
                val settings by viewModel.settings.collectAsStateWithLifecycle()
                val testResults by viewModel.testResults.collectAsStateWithLifecycle()
                GolfCamApp(
                    state = state,
                    showSettings = showSettings,
                    showVideoBank = showVideoBank,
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
                    onSaveSettings = viewModel::saveSettings,
                    onTestCamera = viewModel::testCamera,
                    onRestoreDefaults = viewModel::restoreDefaults
                )
            }
        }
    }
}
