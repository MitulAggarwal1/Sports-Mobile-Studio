package com.golfcam.app.data

import androidx.media3.common.Player
import com.golfcam.app.data.settings.CameraEndpoint
import com.golfcam.app.domain.CameraRole
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicLong

enum class AlignmentRunState { PREVIEW_RUNNING, PREVIEW_PAUSED, LEAVING_SCREEN, READY_TO_EXIT }

data class CameraPreviewUiState(
    val status: LivePreviewStatus = LivePreviewStatus.IDLE,
    val player: Player? = null,
    val message: String? = null
)

data class CameraAlignmentUiState(
    val face: CameraPreviewUiState = CameraPreviewUiState(),
    val dtl: CameraPreviewUiState = CameraPreviewUiState(),
    val runState: AlignmentRunState = AlignmentRunState.PREVIEW_PAUSED,
    val showGuides: Boolean = true,
    val faceRotation: Int = 90,
    val dtlRotation: Int = 90
) {
    fun preview(role: CameraRole): CameraPreviewUiState =
        if (role == CameraRole.FACE) face else dtl
}

class PreviewReleaseGate(
    private val releaseDelayMs: Long = 700,
    private val monotonicMillis: () -> Long = { System.nanoTime() / 1_000_000L },
    private val delayFunction: suspend (Long) -> Unit = { delay(it) }
) {
    private val lastStoppedAt = AtomicLong(Long.MIN_VALUE)

    fun markPreviewStopped() {
        lastStoppedAt.set(monotonicMillis())
    }

    suspend fun awaitReleased() {
        val stoppedAt = lastStoppedAt.get()
        if (stoppedAt == Long.MIN_VALUE) return
        val remaining = releaseDelayMs - (monotonicMillis() - stoppedAt)
        if (remaining > 0) delayFunction(remaining)
    }
}

class CameraAlignmentController(
    private val scope: CoroutineScope,
    private val sessionFactory: LivePreviewSessionFactory,
    private val endpoints: Map<CameraRole, CameraEndpoint>,
    rotations: Map<CameraRole, Int>,
    private val demoMode: Boolean,
    private val releaseGate: PreviewReleaseGate,
    private val retryDelaysMs: List<Long> = listOf(500, 1_000),
    private val delayFunction: suspend (Long) -> Unit = { delay(it) }
) {
    private val _state = MutableStateFlow(
        CameraAlignmentUiState(
            faceRotation = rotations[CameraRole.FACE] ?: 90,
            dtlRotation = rotations[CameraRole.DTL] ?: 90
        )
    )
    val state: StateFlow<CameraAlignmentUiState> = _state.asStateFlow()

    private val sessions = mutableMapOf<CameraRole, LivePreviewSession>()
    private val retryJobs = mutableMapOf<CameraRole, Job>()
    private val retryCounts = CameraRole.entries.associateWith { 0 }.toMutableMap()
    private var lifecycleActive = true
    private var userPaused = false
    private var permanentlyStopped = false

    fun resume() {
        if (permanentlyStopped) return
        userPaused = false
        _state.value = _state.value.copy(runState = AlignmentRunState.PREVIEW_RUNNING)
        if (lifecycleActive) CameraRole.entries.forEach { startRole(it, resetRetry = true) }
    }

    fun pause() {
        if (permanentlyStopped) return
        userPaused = true
        releaseAll(LivePreviewStatus.PAUSED, "Preview paused")
        _state.value = _state.value.copy(runState = AlignmentRunState.PREVIEW_PAUSED)
    }

    fun setLifecycleActive(active: Boolean) {
        if (permanentlyStopped || lifecycleActive == active) return
        lifecycleActive = active
        if (!active) {
            releaseAll(LivePreviewStatus.PAUSED, "Preview paused while app is in background")
        } else if (!userPaused) {
            _state.value = _state.value.copy(runState = AlignmentRunState.PREVIEW_RUNNING)
            CameraRole.entries.forEach { startRole(it, resetRetry = true) }
        }
    }

    fun togglePaused() {
        if (userPaused || _state.value.runState == AlignmentRunState.PREVIEW_PAUSED) resume() else pause()
    }

    fun refreshAll() {
        if (permanentlyStopped || userPaused || !lifecycleActive) return
        CameraRole.entries.forEach(::retry)
    }

    fun retry(role: CameraRole) {
        if (permanentlyStopped || userPaused || !lifecycleActive) return
        releaseRole(role)
        startRole(role, resetRetry = true)
    }

    fun setGuidesVisible(visible: Boolean) {
        _state.value = _state.value.copy(showGuides = visible)
    }

    suspend fun stopAndAwait() {
        if (permanentlyStopped) return
        permanentlyStopped = true
        _state.value = _state.value.copy(runState = AlignmentRunState.LEAVING_SCREEN)
        releaseAll(LivePreviewStatus.IDLE, null)
        releaseGate.markPreviewStopped()
        delayFunction(100)
        _state.value = _state.value.copy(runState = AlignmentRunState.READY_TO_EXIT)
    }

    private fun startRole(role: CameraRole, resetRetry: Boolean) {
        if (sessions.containsKey(role) || permanentlyStopped || userPaused || !lifecycleActive) return
        if (resetRetry) retryCounts[role] = 0
        val source = if (demoMode) {
            LivePreviewSource.Demo()
        } else {
            val endpoint = endpoints[role]
            if (endpoint == null) {
                update(role, CameraPreviewUiState(LivePreviewStatus.UNAVAILABLE, message = "Camera URL unavailable"))
                return
            }
            val rtspUrl = runCatching { controlUrlToRtspPreviewUrl(endpoint.baseUrl) }.getOrElse {
                update(role, CameraPreviewUiState(LivePreviewStatus.ERROR, message = it.message))
                return
            }
            LivePreviewSource.Rtsp(rtspUrl)
        }
        val session = sessionFactory.create(role, source)
        sessions[role] = session
        update(role, CameraPreviewUiState(LivePreviewStatus.CONNECTING, session.player, "Connecting..."))
        session.start { status, message ->
            if (sessions[role] !== session || permanentlyStopped) return@start
            update(role, CameraPreviewUiState(status, session.player, message))
            if (status == LivePreviewStatus.LIVE) retryCounts[role] = 0
            if (status == LivePreviewStatus.ERROR || status == LivePreviewStatus.UNAVAILABLE ||
                status == LivePreviewStatus.STALLED
            ) scheduleRetry(role, session)
        }
    }

    private fun scheduleRetry(role: CameraRole, failedSession: LivePreviewSession) {
        if (retryJobs[role]?.isActive == true || userPaused || !lifecycleActive || permanentlyStopped) return
        val attempt = retryCounts.getValue(role)
        val retryDelay = retryDelaysMs.getOrNull(attempt) ?: return
        retryCounts[role] = attempt + 1
        retryJobs[role] = scope.launch {
            delayFunction(retryDelay)
            if (sessions[role] === failedSession && !userPaused && lifecycleActive && !permanentlyStopped) {
                retryJobs.remove(role)
                releaseRole(role)
                startRole(role, resetRetry = false)
            }
        }
    }

    private fun releaseAll(status: LivePreviewStatus, message: String?) {
        CameraRole.entries.forEach { role ->
            retryJobs.remove(role)?.cancel()
            sessions.remove(role)?.release()
            update(role, CameraPreviewUiState(status = status, message = message))
        }
        releaseGate.markPreviewStopped()
    }

    private fun releaseRole(role: CameraRole) {
        retryJobs.remove(role)?.cancel()
        sessions.remove(role)?.release()
    }

    private fun update(role: CameraRole, preview: CameraPreviewUiState) {
        _state.value = if (role == CameraRole.FACE) {
            _state.value.copy(face = preview)
        } else {
            _state.value.copy(dtl = preview)
        }
    }
}
