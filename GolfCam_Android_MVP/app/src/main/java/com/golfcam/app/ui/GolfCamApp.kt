package com.golfcam.app.ui

import androidx.compose.runtime.Composable
import com.golfcam.app.*
import com.golfcam.app.data.settings.GolfCamSettings
import com.golfcam.app.domain.CameraRole
import com.golfcam.app.data.ssh.DiscoveryDiagnostics
import com.golfcam.app.ui.screens.*

@Composable
fun GolfCamApp(
    state: AppState,
    showSettings: Boolean,
    settings: GolfCamSettings,
    keyConfigured: Boolean,
    testResults: Map<CameraRole, String>,
    pendingHostKey: PendingHostKey?,
    discoveryDiagnostics: DiscoveryDiagnostics,
    manualSshDiagnostics: Map<CameraRole, ManualSshDiagnostics>,
    onDiscover: () -> Unit,
    onRecord: () -> Unit,
    onBackToCameras: () -> Unit,
    onOpenSettings: () -> Unit,
    onCloseSettings: () -> Unit,
    onSaveSettings: (GolfCamSettings) -> Unit,
    onImportKey: (android.net.Uri) -> Unit,
    onRemoveKey: () -> Unit,
    onTestCamera: (CameraRole) -> Unit,
    onApproveHostKey: () -> Unit,
    onResetFingerprints: () -> Unit,
    onRestoreDefaults: () -> Unit
) {
    if (showSettings) {
        SettingsScreen(
            settings, keyConfigured, testResults, pendingHostKey, discoveryDiagnostics,
            manualSshDiagnostics,
            onCloseSettings, onSaveSettings, onImportKey, onRemoveKey,
            onTestCamera, onApproveHostKey, onResetFingerprints, onRestoreDefaults
        )
        return
    }
    when (state) {
        AppState.Discovering -> CameraScreen(
            emptyList(), true, onDiscover, onRecord, onOpenSettings, discoveryDiagnostics.statusText
        )
        is AppState.Ready -> CameraScreen(
            state.cameras, false, onDiscover, onRecord, onOpenSettings, discoveryDiagnostics.statusText
        )
        is AppState.Recording -> RecordingScreen(state.cameras, state.secondsRemaining)
        is AppState.Working -> RecordingScreen(
            state.cameras, 0, preparingReview = true, title = state.title, detail = state.detail
        )
        is AppState.Review -> ReviewScreen(state.session, onBackToCameras)
        is AppState.Error -> ErrorScreen(state.message, onDiscover)
    }
}
