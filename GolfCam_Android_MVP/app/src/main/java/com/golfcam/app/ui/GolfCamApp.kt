package com.golfcam.app.ui

import androidx.compose.runtime.Composable
import com.golfcam.app.AppState
import com.golfcam.app.VideoBankState
import com.golfcam.app.data.LocalCapture
import com.golfcam.app.data.settings.GolfCamSettings
import com.golfcam.app.domain.CameraRole
import com.golfcam.app.ui.screens.*

@Composable
fun GolfCamApp(
    state: AppState,
    showSettings: Boolean,
    showVideoBank: Boolean,
    videoBankState: VideoBankState,
    settings: GolfCamSettings,
    testResults: Map<CameraRole, String>,
    onDiscover: () -> Unit,
    onRecord: () -> Unit,
    onBackToCameras: () -> Unit,
    onOpenVideoBank: () -> Unit,
    onCloseVideoBank: () -> Unit,
    onRefreshVideoBank: () -> Unit,
    onOpenBankCapture: (LocalCapture) -> Unit,
    onOpenSettings: () -> Unit,
    onCloseSettings: () -> Unit,
    onSaveSettings: (GolfCamSettings) -> Unit,
    onTestCamera: (CameraRole) -> Unit,
    onRestoreDefaults: () -> Unit
) {
    if (showSettings) {
        SettingsScreen(
            settings,
            testResults,
            onCloseSettings,
            onSaveSettings,
            onTestCamera,
            onRestoreDefaults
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
        AppState.Discovering -> CameraScreen(
            emptyList(), true, onDiscover, onRecord, onOpenVideoBank, onOpenSettings,
            "Checking REST cameras…"
        )
        is AppState.Ready -> CameraScreen(
            state.cameras, false, onDiscover, onRecord, onOpenVideoBank, onOpenSettings,
            "Camera check complete"
        )
        is AppState.Recording -> RecordingScreen(state.cameras, state.secondsRemaining)
        is AppState.Working -> RecordingScreen(
            state.cameras, 0, preparingReview = true, title = state.title, detail = state.detail
        )
        is AppState.Review -> ReviewScreen(state.session, onBackToCameras)
        is AppState.Error -> ErrorScreen(state.message, onDiscover)
    }
}
