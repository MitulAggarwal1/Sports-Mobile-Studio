package com.golfcam.app.ui

import androidx.compose.runtime.Composable
import com.golfcam.app.AppState
import com.golfcam.app.ui.screens.CameraScreen
import com.golfcam.app.ui.screens.ErrorScreen
import com.golfcam.app.ui.screens.RecordingScreen
import com.golfcam.app.ui.screens.ReviewScreen

@Composable
fun GolfCamApp(
    state: AppState,
    onDiscover: () -> Unit,
    onRecord: () -> Unit,
    onBackToCameras: () -> Unit
) {
    when (state) {
        AppState.Discovering -> CameraScreen(emptyList(), true, onDiscover, onRecord)
        is AppState.Ready -> CameraScreen(state.cameras, false, onDiscover, onRecord)
        is AppState.Recording -> RecordingScreen(state.cameras, state.secondsRemaining)
        is AppState.PreparingReview -> RecordingScreen(state.cameras, 0, preparingReview = true)
        is AppState.Review -> ReviewScreen(state.session, onBackToCameras)
        is AppState.Error -> ErrorScreen(state.message, onDiscover)
    }
}
