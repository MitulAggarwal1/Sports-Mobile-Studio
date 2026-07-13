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
                val testResults by viewModel.testResults.collectAsStateWithLifecycle()
                GolfCamApp(
                    state = state,
                    showSettings = showSettings,
                    settings = settings,
                    testResults = testResults,
                    onDiscover = viewModel::discover,
                    onRecord = viewModel::record,
                    onBackToCameras = viewModel::returnToCameras,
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
