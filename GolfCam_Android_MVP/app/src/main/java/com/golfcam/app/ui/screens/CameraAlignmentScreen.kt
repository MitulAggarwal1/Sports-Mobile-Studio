package com.golfcam.app.ui.screens

import android.content.res.Configuration
import android.view.LayoutInflater
import androidx.annotation.OptIn
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.golfcam.app.data.AlignmentRunState
import com.golfcam.app.data.CameraAlignmentUiState
import com.golfcam.app.data.CameraPreviewUiState
import com.golfcam.app.data.LivePreviewStatus
import com.golfcam.app.domain.CameraRole
import com.golfcam.app.R
import kotlin.math.min

@kotlin.OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CameraAlignmentScreen(
    state: CameraAlignmentUiState,
    onBack: () -> Unit,
    onReady: () -> Unit,
    onRefresh: () -> Unit,
    onTogglePaused: () -> Unit,
    onRetry: (CameraRole) -> Unit,
    onShowGuides: (Boolean) -> Unit,
    onLifecycleActive: (Boolean) -> Unit
) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) = onLifecycleActive(true)
            override fun onStop(owner: LifecycleOwner) = onLifecycleActive(false)
        }
        lifecycle.addObserver(observer)
        if (lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) {
            onLifecycleActive(true)
        }
        onDispose {
            lifecycle.removeObserver(observer)
            onLifecycleActive(false)
        }
    }

    val leaving = state.runState == AlignmentRunState.LEAVING_SCREEN ||
        state.runState == AlignmentRunState.READY_TO_EXIT
    val running = state.runState == AlignmentRunState.PREVIEW_RUNNING
    val portrait = LocalConfiguration.current.orientation == Configuration.ORIENTATION_PORTRAIT
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Camera Alignment") },
                navigationIcon = {
                    IconButton(onClick = onBack, enabled = !leaving) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back")
                    }
                },
                actions = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Show guides", style = MaterialTheme.typography.labelMedium)
                        Switch(
                            checked = state.showGuides,
                            onCheckedChange = onShowGuides,
                            enabled = !leaving
                        )
                    }
                }
            )
        }
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (portrait) {
                AlignmentPreviewCard(
                    CameraRole.FACE, state.face, state.faceRotation, state.showGuides,
                    running, { onRetry(CameraRole.FACE) }, Modifier.weight(1f)
                )
                AlignmentPreviewCard(
                    CameraRole.DTL, state.dtl, state.dtlRotation, state.showGuides,
                    running, { onRetry(CameraRole.DTL) }, Modifier.weight(1f)
                )
            } else {
                Row(
                    Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    AlignmentPreviewCard(
                        CameraRole.FACE, state.face, state.faceRotation, state.showGuides,
                        running, { onRetry(CameraRole.FACE) }, Modifier.weight(1f)
                    )
                    AlignmentPreviewCard(
                        CameraRole.DTL, state.dtl, state.dtlRotation, state.showGuides,
                        running, { onRetry(CameraRole.DTL) }, Modifier.weight(1f)
                    )
                }
            }
            AlignmentControls(
                portrait, running, leaving, onRefresh, onTogglePaused, onReady
            )
        }
    }
}

@Composable
private fun AlignmentControls(
    portrait: Boolean,
    running: Boolean,
    leaving: Boolean,
    onRefresh: () -> Unit,
    onTogglePaused: () -> Unit,
    onReady: () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        tonalElevation = 4.dp,
        shape = MaterialTheme.shapes.medium
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedButton(
                onClick = onRefresh,
                enabled = !leaving && running,
                modifier = if (portrait) Modifier.weight(.27f) else Modifier,
                contentPadding = PaddingValues(horizontal = 6.dp)
            ) {
                Icon(Icons.Default.Refresh, null)
                Spacer(Modifier.width(4.dp))
                Text("Refresh")
            }
            FilledTonalButton(
                onClick = onTogglePaused,
                enabled = !leaving,
                modifier = if (portrait) Modifier.weight(.27f) else Modifier,
                contentPadding = PaddingValues(horizontal = 6.dp)
            ) {
                Icon(if (running) Icons.Default.Pause else Icons.Default.PlayArrow, null)
                Spacer(Modifier.width(4.dp))
                Text(if (running) "Pause" else "Resume")
            }
            if (!portrait) Spacer(Modifier.weight(1f))
            Button(
                onClick = onReady,
                enabled = !leaving,
                modifier = if (portrait) Modifier.weight(.46f) else Modifier,
                contentPadding = PaddingValues(horizontal = 6.dp)
            ) {
                if (leaving) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                else Icon(Icons.Default.CheckCircle, null)
                Spacer(Modifier.width(4.dp))
                Text(if (leaving) "Releasing..." else "Ready to Record")
            }
        }
    }
}

@Composable
private fun AlignmentPreviewCard(
    role: CameraRole,
    preview: CameraPreviewUiState,
    rotationDegrees: Int,
    showGuides: Boolean,
    previewRunning: Boolean,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier
) {
    ElevatedCard(modifier) {
        Column(Modifier.fillMaxSize().padding(10.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        if (role == CameraRole.FACE) "Face-On" else "Down-the-Line",
                        style = MaterialTheme.typography.titleMedium
                    )
                    Text(
                        previewStatusText(preview, previewRunning),
                        color = previewStatusColor(preview.status),
                        style = MaterialTheme.typography.labelMedium
                    )
                }
                if (preview.status in retryablePreviewStates) {
                    TextButton(onClick = onRetry) { Text("Tap to retry") }
                }
            }
            LivePreviewFrame(
                preview, role, rotationDegrees, showGuides,
                Modifier.weight(1f).fillMaxWidth()
            )
            preview.message?.takeIf { preview.status in retryablePreviewStates }?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    maxLines = 2
                )
            }
        }
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun LivePreviewFrame(
    preview: CameraPreviewUiState,
    role: CameraRole,
    rotationDegrees: Int,
    showGuides: Boolean,
    modifier: Modifier
) {
    BoxWithConstraints(
        modifier.background(Color.Black).border(1.dp, MaterialTheme.colorScheme.outlineVariant),
        contentAlignment = Alignment.Center
    ) {
        preview.player?.let { mediaPlayer ->
            val quarterTurn = rotationDegrees % 180 != 0
            val displayedAspect = if (quarterTurn) 9f / 16f else 16f / 9f
            val containerAspect = maxWidth.value / maxHeight.value
            val displayedWidth = if (containerAspect > displayedAspect) {
                maxHeight * displayedAspect
            } else maxWidth
            val displayedHeight = displayedWidth / displayedAspect
            val sourceWidth = if (quarterTurn) displayedHeight else displayedWidth
            val sourceHeight = if (quarterTurn) displayedWidth else displayedHeight
            AndroidView(
                factory = { context ->
                    (LayoutInflater.from(context).inflate(
                        R.layout.alignment_player_view,
                        null,
                        false
                    ) as PlayerView).apply {
                        useController = false
                        setKeepContentOnPlayerReset(true)
                        resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                        setShutterBackgroundColor(android.graphics.Color.BLACK)
                        player = mediaPlayer
                        contentDescription = "${role.title} live preview"
                    }
                },
                update = { it.player = mediaPlayer },
                onRelease = { it.player = null },
                modifier = Modifier.requiredSize(sourceWidth, sourceHeight).graphicsLayer {
                    rotationZ = rotationDegrees.toFloat()
                }
            )
        } ?: if (preview.status == LivePreviewStatus.CONNECTING ||
            preview.status == LivePreviewStatus.BUFFERING
        ) {
            CircularProgressIndicator()
        } else {
            Text(
                if (preview.status == LivePreviewStatus.PAUSED) "Preview paused" else "No live preview",
                color = Color.White.copy(alpha = .75f)
            )
        }
        if (showGuides) {
            AlignmentGuides(role, rotationDegrees, Modifier.fillMaxSize())
            Text(
                if (role == CameraRole.FACE) {
                    "Keep full body, club and feet inside the guide"
                } else {
                    "Keep body and club inside the guide"
                },
                color = Color.White,
                style = MaterialTheme.typography.labelSmall,
                textAlign = TextAlign.Center,
                modifier = Modifier.align(Alignment.BottomCenter)
                    .padding(8.dp)
                    .background(Color.Black.copy(alpha = .65f), MaterialTheme.shapes.small)
                    .padding(horizontal = 8.dp, vertical = 4.dp)
            )
        }
    }
}

@Composable
private fun AlignmentGuides(
    role: CameraRole,
    rotationDegrees: Int,
    modifier: Modifier = Modifier
) {
    val guide = MaterialTheme.colorScheme.primary.copy(alpha = .82f)
    val secondary = Color.White.copy(alpha = .62f)
    Canvas(modifier) {
        val aspect = if (rotationDegrees % 180 == 0) 16f / 9f else 9f / 16f
        val imageWidth = min(size.width, size.height * aspect)
        val imageHeight = imageWidth / aspect
        val left = (size.width - imageWidth) / 2f
        val top = (size.height - imageHeight) / 2f
        val bounds = Rect(left, top, left + imageWidth, top + imageHeight)
        clipRect(bounds.left, bounds.top, bounds.right, bounds.bottom) {
            val safe = Rect(
                bounds.left + imageWidth * .18f,
                bounds.top + imageHeight * .10f,
                bounds.right - imageWidth * .18f,
                bounds.bottom - imageHeight * .12f
            )
            drawRect(guide, safe.topLeft, safe.size, style = Stroke(2.dp.toPx()))
            val centerX = if (role == CameraRole.FACE) bounds.center.x
                else bounds.left + imageWidth * .46f
            drawLine(guide, Offset(centerX, bounds.top), Offset(centerX, bounds.bottom), 1.5.dp.toPx())
            val headY = bounds.top + imageHeight * .20f
            drawLine(secondary, Offset(safe.left, headY), Offset(safe.right, headY), 1.dp.toPx())
            val feetY = bounds.bottom - imageHeight * .18f
            drawLine(guide, Offset(safe.left, feetY), Offset(safe.right, feetY), 2.dp.toPx())
            if (role == CameraRole.FACE) {
                val backswingY = bounds.top + imageHeight * .32f
                drawLine(
                    secondary,
                    Offset(bounds.left + imageWidth * .08f, backswingY),
                    Offset(bounds.right - imageWidth * .08f, backswingY),
                    1.dp.toPx()
                )
            } else {
                val targetY = bounds.bottom - imageHeight * .24f
                drawLine(
                    secondary,
                    Offset(bounds.left + imageWidth * .06f, targetY),
                    Offset(bounds.right - imageWidth * .06f, targetY - imageHeight * .08f),
                    2.dp.toPx()
                )
            }
        }
    }
}

private val retryablePreviewStates = setOf(
    LivePreviewStatus.STALLED,
    LivePreviewStatus.UNAVAILABLE,
    LivePreviewStatus.ERROR
)

private fun previewStatusText(preview: CameraPreviewUiState, running: Boolean): String = when {
    !running -> "Preview paused"
    preview.status == LivePreviewStatus.IDLE -> "Starting"
    preview.status == LivePreviewStatus.CONNECTING -> "Connecting..."
    preview.status == LivePreviewStatus.BUFFERING -> "Buffering..."
    preview.status == LivePreviewStatus.LIVE -> "LIVE"
    preview.status == LivePreviewStatus.PAUSED -> "Paused"
    preview.status == LivePreviewStatus.STALLED -> "Preview stalled"
    preview.status == LivePreviewStatus.UNAVAILABLE -> "Preview unavailable"
    else -> "Connection lost"
}

@Composable
private fun previewStatusColor(status: LivePreviewStatus): Color = when (status) {
    LivePreviewStatus.LIVE -> MaterialTheme.colorScheme.primary
    LivePreviewStatus.CONNECTING, LivePreviewStatus.BUFFERING -> MaterialTheme.colorScheme.tertiary
    LivePreviewStatus.IDLE, LivePreviewStatus.PAUSED -> MaterialTheme.colorScheme.onSurfaceVariant
    else -> MaterialTheme.colorScheme.error
}
