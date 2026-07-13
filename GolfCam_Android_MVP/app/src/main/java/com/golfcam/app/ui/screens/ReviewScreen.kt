package com.golfcam.app.ui.screens

import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.FrameLayout
import androidx.annotation.OptIn
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.golfcam.app.domain.GolfSession
import kotlinx.coroutines.delay

@OptIn(UnstableApi::class)
@kotlin.OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReviewScreen(session: GolfSession, onBack: () -> Unit) {
    val context = LocalContext.current
    val facePlayer = remember { ExoPlayer.Builder(context).build() }
    val dtlPlayer = remember { ExoPlayer.Builder(context).build() }
    var playing by remember { mutableStateOf(false) }
    var speed by remember { mutableFloatStateOf(1f) }
    var facePosition by remember { mutableLongStateOf(0L) }
    var dtlPosition by remember { mutableLongStateOf(0L) }
    var faceImpact by remember { mutableStateOf<Long?>(null) }
    var dtlImpact by remember { mutableStateOf<Long?>(null) }
    var syncOffset by remember { mutableLongStateOf(0L) }
    var syncApplied by remember { mutableStateOf(false) }
    var zoom by remember { mutableFloatStateOf(1f) }

    DisposableEffect(session.id) {
        facePlayer.setMediaItem(MediaItem.fromUri(session.faceVideoUrl))
        dtlPlayer.setMediaItem(MediaItem.fromUri(session.dtlVideoUrl))
        facePlayer.prepare(); dtlPlayer.prepare()
        onDispose { facePlayer.release(); dtlPlayer.release() }
    }

    LaunchedEffect(Unit) {
        while (true) {
            facePosition = facePlayer.currentPosition
            dtlPosition = dtlPlayer.currentPosition
            delay(33)
        }
    }

    fun pauseBoth() { facePlayer.pause(); dtlPlayer.pause(); playing = false }
    fun playBoth() {
        if (syncApplied) dtlPlayer.seekTo((facePlayer.currentPosition + syncOffset).coerceAtLeast(0))
        facePlayer.play(); dtlPlayer.play(); playing = true
    }
    fun step(player: ExoPlayer, frames: Int) {
        pauseBoth(); player.seekTo((player.currentPosition + frames * 1000L / session.fps).coerceAtLeast(0))
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Swing Review") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } }
            )
        }
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                VideoPanel("Face On", facePlayer, facePosition, session.fps, zoom, { step(facePlayer, it) }, { faceImpact = facePlayer.currentPosition }, Modifier.weight(1f))
                VideoPanel("Down The Line", dtlPlayer, dtlPosition, session.fps, zoom, { step(dtlPlayer, it) }, { dtlImpact = dtlPlayer.currentPosition }, Modifier.weight(1f))
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                Button(onClick = { if (playing) pauseBoth() else playBoth() }) {
                    Icon(if (playing) Icons.Default.Pause else Icons.Default.PlayArrow, null)
                    Text(if (playing) "Pause both" else "Play both")
                }
                Spacer(Modifier.width(12.dp))
                listOf(.25f, .5f, 1f).forEach { value ->
                    FilterChip(
                        selected = speed == value,
                        onClick = { speed = value; facePlayer.setPlaybackSpeed(value); dtlPlayer.setPlaybackSpeed(value) },
                        label = { Text("${value}x") },
                        modifier = Modifier.padding(horizontal = 3.dp)
                    )
                }
                Spacer(Modifier.width(12.dp))
                FilledTonalButton(onClick = {
                    val f = faceImpact; val d = dtlImpact
                    if (f != null && d != null) { syncOffset = d - f; syncApplied = true }
                }) { Text(if (syncApplied) "Synced" else "Apply sync") }
                TextButton(
                    onClick = {
                        syncApplied = false
                        faceImpact = null
                        dtlImpact = null
                        syncOffset = 0
                    }
                ) { Text("Clear") }
                OutlinedButton(onClick = { zoom = (zoom - .25f).coerceAtLeast(1f) }) { Text("−") }
                Text("${"%.2f".format(zoom)}×", modifier = Modifier.padding(horizontal = 6.dp))
                OutlinedButton(onClick = { zoom = (zoom + .25f).coerceAtMost(2.5f) }) { Text("+") }
            }
        }
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun VideoPanel(
    title: String,
    player: ExoPlayer,
    positionMs: Long,
    fps: Int,
    zoom: Float,
    onStep: (Int) -> Unit,
    onSetImpact: () -> Unit,
    modifier: Modifier
) {
    val duration = player.duration.takeIf { it > 0 } ?: 1L
    Column(modifier) {
        Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.align(Alignment.CenterHorizontally))
        AndroidView(
            factory = { context -> PlayerView(context).apply { this.player = player; useController = false; layoutParams = FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT) } },
            modifier = Modifier.weight(1f).fillMaxWidth().clipToBounds()
                .graphicsLayer(scaleX = zoom, scaleY = zoom)
        )
        Slider(
            value = positionMs.coerceAtMost(duration).toFloat(),
            onValueChange = { player.seekTo(it.toLong()) },
            valueRange = 0f..duration.toFloat()
        )
        Text("${"%.2f".format(positionMs / 1000f)}s  |  Frame ${(positionMs * fps / 1000)}", modifier = Modifier.align(Alignment.CenterHorizontally))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
            OutlinedButton(onClick = { onStep(-1) }) { Text("◀ 1") }
            Spacer(Modifier.width(6.dp))
            OutlinedButton(onClick = { onStep(1) }) { Text("1 ▶") }
            Spacer(Modifier.width(6.dp))
            Button(onClick = onSetImpact) { Text("Set impact") }
        }
    }
}
