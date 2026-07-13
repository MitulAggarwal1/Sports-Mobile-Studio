package com.golfcam.app

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.golfcam.app.data.CameraRepository
import com.golfcam.app.data.DemoCameraRepository
import com.golfcam.app.domain.CameraUnit
import com.golfcam.app.domain.GolfSession
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

sealed interface AppState {
    data object Discovering : AppState
    data class Ready(val cameras: List<CameraUnit>) : AppState
    data class Recording(val cameras: List<CameraUnit>, val secondsRemaining: Int) : AppState
    data class PreparingReview(val cameras: List<CameraUnit>) : AppState
    data class Review(val session: GolfSession) : AppState
    data class Error(val message: String) : AppState
}

class MainViewModel(
    private val repository: CameraRepository = DemoCameraRepository()
) : ViewModel() {
    private val _state = MutableStateFlow<AppState>(AppState.Discovering)
    val state: StateFlow<AppState> = _state.asStateFlow()

    init { discover() }

    fun discover() {
        viewModelScope.launch {
            _state.value = AppState.Discovering
            runCatching { repository.discover() }
                .onSuccess { _state.value = AppState.Ready(it) }
                .onFailure { _state.value = AppState.Error(it.message ?: "Discovery failed") }
        }
    }

    fun record() {
        val cameras = (state.value as? AppState.Ready)?.cameras ?: return
        viewModelScope.launch {
            try {
                val recording = async { repository.startRecording(RECORDING_SECONDS) }
                for (remaining in 10 downTo 1) {
                    _state.value = AppState.Recording(cameras, remaining)
                    delay(1_000)
                }
                _state.value = AppState.PreparingReview(cameras)
                _state.value = AppState.Review(recording.await())
            } catch (error: Throwable) {
                _state.value = AppState.Error(error.message ?: "Recording failed")
            }
        }
    }

    fun returnToCameras() = discover()

    private companion object {
        const val RECORDING_SECONDS = 10
    }
}
