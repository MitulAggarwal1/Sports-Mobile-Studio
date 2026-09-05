package com.golfcam.app.ui.screens

import android.net.Uri
import android.util.Log
import androidx.annotation.OptIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.golfcam.app.data.swing.PostStopCandidatePreview
import com.golfcam.app.data.swing.PostStopCandidateReview
import com.golfcam.app.data.swing.synchronizedPreviewPlaybackState
import com.golfcam.app.domain.SwingDetectionResult
import java.io.File
import java.util.Locale
import kotlin.math.roundToLong
import kotlinx.coroutines.delay

@Composable
fun PostStopSwingScreen(
    detection: SwingDetectionResult?,
    candidateReview: PostStopCandidateReview?,
    error: String?,
    onUseCandidate: (Int) -> Unit,
    onPreviousCandidate: () -> Unit,
    onNextCandidate: () -> Unit,
    onRetryDetection: () -> Unit,
    onReviewRaw: () -> Unit
) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("Review detected swing", style = MaterialTheme.typography.headlineMedium)
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        when {
            detection == null -> Text("Swing detection failed. The raw recordings are safe.")
            detection.candidates.isEmpty() -> Text("No swing detected. The raw recordings are safe.")
            candidateReview?.current == null -> Text(
                "Candidate previews are unavailable. You can retry detection or review the raw recording.",
                color = MaterialTheme.colorScheme.error
            )
            else -> {
                val review = requireNotNull(candidateReview)
                val preview = requireNotNull(review.current)
                Text(
                    "Candidate ${review.currentIndex + 1} of ${review.items.size}",
                    style = MaterialTheme.typography.titleLarge
                )
                Text(
                    String.format(
                        Locale.US,
                        "%.2f-%.2f s | peak %.2f s | motion score %.2f",
                        preview.candidate.startSeconds,
                        preview.candidate.endSeconds,
                        preview.candidate.peakMotionSeconds,
                        preview.candidate.score
                    )
                )
                preview.ballAssessment?.let { Text("Ball assessment: ${it.name} (advisory)") }
                key(preview.stableId) { SynchronizedCandidatePlayers(preview) }
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    OutlinedButton(
                        onClick = onPreviousCandidate,
                        enabled = review.hasPrevious
                    ) { Text("Previous Candidate") }
                    OutlinedButton(
                        onClick = onNextCandidate,
                        enabled = review.hasNext
                    ) { Text("Next Candidate") }
                }
                Button(
                    onClick = { onUseCandidate(preview.candidateIndex) },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("USE THIS SWING") }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(onClick = onReviewRaw) { Text("Review raw recording") }
            OutlinedButton(onClick = onRetryDetection) { Text("Retry detection") }
        }
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun SynchronizedCandidatePlayers(preview: PostStopCandidatePreview) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val facePlayer = remember(preview.stableId) { ExoPlayer.Builder(context).build() }
    val dtlPlayer = remember(preview.stableId) {
        ExoPlayer.Builder(context).build().apply { volume = 0f }
    }
    var playing by remember(preview.stableId) { mutableStateOf(false) }
    val faceStartMs = (preview.faceOn.startSeconds * 1_000.0).roundToLong()
    val dtlStartMs = (preview.dtl.startSeconds * 1_000.0).roundToLong()

    fun seekToStart() {
        facePlayer.seekTo(faceStartMs)
        dtlPlayer.seekTo(dtlStartMs)
    }

    fun pauseBoth() {
        facePlayer.pause()
        dtlPlayer.pause()
        playing = false
    }

    DisposableEffect(preview.stableId, lifecycleOwner) {
        facePlayer.setMediaItem(MediaItem.fromUri(Uri.fromFile(File(preview.faceOn.path))))
        dtlPlayer.setMediaItem(MediaItem.fromUri(Uri.fromFile(File(preview.dtl.path))))
        facePlayer.prepare()
        dtlPlayer.prepare()
        seekToStart()
        Log.d(
            "GolfCamSwingReview",
            "Candidate changed: capture=${preview.captureId}, index=${preview.candidateIndex}, " +
                "face=${File(preview.faceOn.path).name}, dtl=${File(preview.dtl.path).name}, " +
                "canonical=${preview.canonicalStartSeconds}-${preview.canonicalEndSeconds}"
        )
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) pauseBoth()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            facePlayer.stop()
            dtlPlayer.stop()
            facePlayer.release()
            dtlPlayer.release()
        }
    }

    LaunchedEffect(preview.stableId, playing) {
        while (playing) {
            val sync = synchronizedPreviewPlaybackState(
                preview,
                facePlayer.currentPosition,
                dtlPlayer.currentPosition
            )
            when {
                sync.reachedEnd -> {
                    seekToStart()
                    facePlayer.play()
                    dtlPlayer.play()
                }
                sync.shouldCorrectDrift -> dtlPlayer.seekTo(sync.dtlExpectedPositionMillis)
            }
            delay(100)
        }
    }

    ElevatedCard(Modifier.fillMaxWidth()) {
        Column(
            Modifier.fillMaxWidth().padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                CandidatePlayer("FACE-ON", facePlayer, Modifier.weight(1f))
                CandidatePlayer("DTL", dtlPlayer, Modifier.weight(1f))
            }
            Button(
                onClick = {
                    if (playing) {
                        pauseBoth()
                    } else {
                        val state = synchronizedPreviewPlaybackState(
                            preview, facePlayer.currentPosition, dtlPlayer.currentPosition
                        )
                        if (state.reachedEnd) seekToStart()
                        facePlayer.play()
                        dtlPlayer.play()
                        playing = true
                    }
                },
                modifier = Modifier.fillMaxWidth()
            ) { Text(if (playing) "Pause" else "Play") }
        }
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun CandidatePlayer(label: String, player: ExoPlayer, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, style = MaterialTheme.typography.labelLarge)
        AndroidView(
            modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f),
            factory = {
                PlayerView(it).apply {
                    useController = false
                    this.player = player
                }
            },
            update = { if (it.player !== player) it.player = player }
        )
    }
}
