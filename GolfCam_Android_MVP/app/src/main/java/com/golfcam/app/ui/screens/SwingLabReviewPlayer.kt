package com.golfcam.app.ui.screens

import android.content.Context
import android.net.Uri
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.golfcam.app.data.swing.SwingLabPreview
import com.golfcam.app.data.swing.SwingLabReviewCameraRole
import com.golfcam.app.data.swing.SwingLabReviewPreviewMode
import java.io.File
import kotlin.math.max
import kotlin.math.roundToLong

internal sealed interface SwingLabPlaybackState {
    data object Loading : SwingLabPlaybackState
    data object Ready : SwingLabPlaybackState
    data object Playing : SwingLabPlaybackState
    data object Unavailable : SwingLabPlaybackState
    data class Error(val reason: String) : SwingLabPlaybackState

    val displayText: String
        get() = when (this) {
            Loading -> "Loading preview…"
            Ready -> "Ready"
            Playing -> "Playing"
            Unavailable -> "Video unavailable"
            is Error -> "Playback error: $reason"
        }
}

internal data class SwingLabPlayerRequest(
    val captureId: String,
    val preview: SwingLabPreview,
    val identity: String,
    val mode: SwingLabReviewPreviewMode,
    val role: SwingLabReviewCameraRole
)

internal class SwingLabReviewPlayerController(
    context: Context,
    private val role: SwingLabReviewCameraRole,
    private val log: (String) -> Unit
) {
    private val applicationContext = context.applicationContext
    private var attachedView: PlayerView? = null
    private var loadedIdentity: String? = null
    private var request: SwingLabPlayerRequest? = null

    var player: ExoPlayer? by mutableStateOf(null)
        private set
    var playbackState: SwingLabPlaybackState by mutableStateOf(SwingLabPlaybackState.Loading)
        private set

    fun loadCandidate(next: SwingLabPlayerRequest) {
        if (loadedIdentity == next.identity && player != null) return
        releasePlayer("candidate_or_mode_change", resetState = false)
        request = next
        loadedIdentity = next.identity
        if (!next.preview.available) {
            playbackState = SwingLabPlaybackState.Unavailable
            logTransition("PLAYER_UNAVAILABLE", next)
            return
        }

        playbackState = SwingLabPlaybackState.Loading
        logTransition("PLAYER_LOAD", next)
        logTransition("PLAYER_PREPARING", next)
        try {
            val created = ExoPlayer.Builder(applicationContext).build()
            created.addListener(object : Player.Listener {
                override fun onPlaybackStateChanged(state: Int) {
                    if (player !== created) return
                    if (state == Player.STATE_READY) {
                        playbackState = if (created.isPlaying) {
                            SwingLabPlaybackState.Playing
                        } else {
                            SwingLabPlaybackState.Ready
                        }
                        logTransition("PLAYER_READY", next)
                    }
                }

                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    if (player !== created) return
                    if (isPlaying) {
                        playbackState = SwingLabPlaybackState.Playing
                        logTransition("PLAYER_PLAYING", next)
                    } else if (created.playbackState == Player.STATE_READY) {
                        playbackState = SwingLabPlaybackState.Ready
                    }
                }

                override fun onPlayerError(error: PlaybackException) {
                    if (player !== created) return
                    val reason = error.errorCodeName.ifBlank {
                        error.message?.take(120) ?: "unknown"
                    }
                    playbackState = SwingLabPlaybackState.Error(reason)
                    logTransition("PLAYER_ERROR reason=$reason", next)
                }
            })
            val startMs = (next.preview.startSeconds * 1_000.0).roundToLong()
            val endMs = max(startMs + 1L, (next.preview.endSeconds * 1_000.0).roundToLong())
            val mediaItem = MediaItem.Builder()
                .setUri(Uri.fromFile(File(next.preview.localPath)))
                .setClippingConfiguration(
                    MediaItem.ClippingConfiguration.Builder()
                        .setStartPositionMs(startMs)
                        .setEndPositionMs(endMs)
                        .build()
                )
                .build()
            player = created
            attachedView?.player = created
            created.setMediaItem(mediaItem)
            created.repeatMode = Player.REPEAT_MODE_ONE
            created.prepare()
            created.seekTo(0L)
            created.playWhenReady = true
        } catch (error: Throwable) {
            val reason = error.message?.take(120) ?: error.javaClass.simpleName
            releasePlayer("load_failed", resetState = false)
            request = next
            loadedIdentity = next.identity
            playbackState = SwingLabPlaybackState.Error(reason)
            logTransition("PLAYER_ERROR reason=$reason", next)
        }
    }

    fun attach(view: PlayerView) {
        if (attachedView !== view) attachedView?.player = null
        attachedView = view
        view.player = player
    }

    fun pause() {
        player?.pause()
    }

    fun resume() {
        player?.play()
    }

    fun release(reason: String) {
        releasePlayer(reason, resetState = true)
    }

    private fun releasePlayer(reason: String, resetState: Boolean) {
        val oldPlayer = player
        if (attachedView?.player === oldPlayer) attachedView?.player = null
        player = null
        oldPlayer?.stop()
        oldPlayer?.clearMediaItems()
        oldPlayer?.release()
        if (oldPlayer != null) {
            request?.let { logTransition("PLAYER_RELEASE reason=$reason", it) }
        }
        loadedIdentity = null
        request = null
        if (resetState) playbackState = SwingLabPlaybackState.Loading
    }

    private fun logTransition(event: String, value: SwingLabPlayerRequest) {
        log(
            "$event candidate=${value.preview.candidateIndex} captureId=${value.captureId} " +
                "role=${role.name} mode=${value.mode.name} " +
                "filename=${File(value.preview.localPath).name} " +
                "range=${value.preview.startSeconds}-${value.preview.endSeconds} " +
                "identity=${value.identity}"
        )
    }
}

@Composable
internal fun SwingLabReviewPlayerSurface(
    controller: SwingLabReviewPlayerController,
    modifier: Modifier = Modifier
) {
    val currentPlayer = controller.player
    val state = controller.playbackState
    Box(modifier) {
        if (currentPlayer != null) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { PlayerView(it) },
                update = { view ->
                    view.player = currentPlayer
                    controller.attach(view)
                }
            )
        }
        Text(
            text = state.displayText,
            color = if (state is SwingLabPlaybackState.Error || state == SwingLabPlaybackState.Unavailable) {
                MaterialTheme.colorScheme.error
            } else {
                MaterialTheme.colorScheme.onSurface
            },
            modifier = Modifier.align(Alignment.TopStart).padding(8.dp)
        )
    }
}
