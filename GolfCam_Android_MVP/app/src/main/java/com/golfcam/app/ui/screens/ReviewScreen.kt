package com.golfcam.app.ui.screens

import android.Manifest
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.TextView
import android.widget.Toast
import android.view.Gravity
import androidx.annotation.OptIn
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.golfcam.app.domain.CameraRole
import com.golfcam.app.domain.GolfSession
import com.golfcam.app.R
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val REVIEW_LOG_TAG = "GolfCamReview"
private const val REVIEW_TITLE_TAG = "golfcam_review_title"
private const val REVIEW_MAXIMISE_TAG = "golfcam_review_maximise"

@OptIn(UnstableApi::class)
@kotlin.OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReviewScreen(session: GolfSession, onBack: () -> Unit) {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val isPortrait = configuration.orientation == Configuration.ORIENTATION_PORTRAIT
    val debugLogging = remember(context) {
        context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
    }
    val bindings = remember(session.id, session.faceVideoUrl, session.dtlVideoUrl) {
        ReviewMediaBindings.from(session)
    }
    val facePlayer = remember { ExoPlayer.Builder(context).build() }
    val dtlPlayer = remember { ExoPlayer.Builder(context).build() }
    val exporter = remember(context) { ReviewVideoExporter(context.applicationContext) }
    val scope = rememberCoroutineScope()
    var playing by rememberSaveable(session.id) { mutableStateOf(false) }
    var speed by rememberSaveable(session.id) { mutableFloatStateOf(1f) }
    var facePosition by rememberSaveable(session.id) { mutableLongStateOf(0L) }
    var dtlPosition by rememberSaveable(session.id) { mutableLongStateOf(0L) }
    var faceImpact by rememberSaveable(session.id) { mutableStateOf<Long?>(null) }
    var dtlImpact by rememberSaveable(session.id) { mutableStateOf<Long?>(null) }
    var syncOffset by rememberSaveable(session.id) { mutableLongStateOf(0L) }
    var syncApplied by rememberSaveable(session.id) { mutableStateOf(false) }
    var faceViewport by rememberSaveable(session.id, stateSaver = VideoViewportSaver) {
        mutableStateOf(VideoViewport())
    }
    var dtlViewport by rememberSaveable(session.id, stateSaver = VideoViewportSaver) {
        mutableStateOf(VideoViewport())
    }
    var annotations by rememberSaveable(session.id, stateSaver = VideoAnnotationsSaver) {
        mutableStateOf(emptyList())
    }
    var showAnnotationTools by rememberSaveable(session.id) { mutableStateOf(false) }
    var drawingTool by rememberSaveable(session.id) {
        mutableStateOf<AnnotationKind?>(AnnotationKind.FREEHAND)
    }
    var drawingColorValue by rememberSaveable(session.id) {
        mutableLongStateOf(Color.Yellow.value.toLong())
    }
    var layoutMode by rememberSaveable(session.id) { mutableStateOf(ReviewLayoutMode.SPLIT) }
    var showAdvanced by rememberSaveable(session.id) { mutableStateOf(false) }
    var linkedScrubbing by rememberSaveable(session.id) { mutableStateOf(true) }
    var showSpeedMenu by remember { mutableStateOf(false) }
    var showExportChoices by rememberSaveable(session.id) { mutableStateOf(false) }
    var exportRunning by remember { mutableStateOf(false) }
    var exportStatus by remember { mutableStateOf("") }
    var pendingExport by remember { mutableStateOf<ReviewExportMode?>(null) }

    fun startExport(mode: ReviewExportMode) {
        if (exportRunning) return
        showExportChoices = false
        exportRunning = true
        scope.launch {
            runCatching {
                exporter.export(session, annotations, mode) { exportStatus = it }
            }.onSuccess { result ->
                Toast.makeText(
                    context,
                    "Saved ${result.saved.size} ${if (mode == ReviewExportMode.ANNOTATED) "annotated" else "original"} videos to Movies/GolfCam",
                    Toast.LENGTH_LONG
                ).show()
            }.onFailure { error ->
                Toast.makeText(context, "Save failed: ${error.message}", Toast.LENGTH_LONG).show()
            }
            exportRunning = false
            exportStatus = ""
        }
    }

    val storagePermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        val requested = pendingExport
        pendingExport = null
        if (granted && requested != null) startExport(requested)
        else if (!granted) Toast.makeText(context, "Storage permission is required to save videos", Toast.LENGTH_LONG).show()
    }

    fun requestExport(mode: ReviewExportMode) {
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            pendingExport = mode
            storagePermissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        } else {
            startExport(mode)
        }
    }

    DisposableEffect(session.id, bindings) {
        facePlayer.setMediaItem(MediaItem.fromUri(bindings.faceUri))
        dtlPlayer.setMediaItem(MediaItem.fromUri(bindings.dtlUri))
        facePlayer.setPlaybackSpeed(speed)
        dtlPlayer.setPlaybackSpeed(speed)
        facePlayer.prepare()
        dtlPlayer.prepare()
        if (facePosition > 0) facePlayer.seekTo(facePosition)
        if (dtlPosition > 0) dtlPlayer.seekTo(dtlPosition)
        facePlayer.playWhenReady = playing
        dtlPlayer.playWhenReady = playing
        onDispose {
            facePlayer.release()
            dtlPlayer.release()
        }
    }

    DisposableEffect(facePlayer, dtlPlayer, debugLogging) {
        val faceListener = videoSizeLogger("Face-On", debugLogging)
        val dtlListener = videoSizeLogger("DTL", debugLogging)
        facePlayer.addListener(faceListener)
        dtlPlayer.addListener(dtlListener)
        onDispose {
            facePlayer.removeListener(faceListener)
            dtlPlayer.removeListener(dtlListener)
        }
    }

    LaunchedEffect(facePlayer, dtlPlayer) {
        while (true) {
            facePosition = facePlayer.currentPosition
            dtlPosition = dtlPlayer.currentPosition
            delay(33)
        }
    }

    LaunchedEffect(
        configuration.screenWidthDp,
        configuration.screenHeightDp,
        configuration.orientation,
        layoutMode,
        debugLogging
    ) {
        if (debugLogging) {
            Log.d(
                REVIEW_LOG_TAG,
                "screen=${configuration.screenWidthDp}x${configuration.screenHeightDp}dp " +
                    "orientation=${if (isPortrait) "portrait" else "landscape"} " +
                    "layout=$layoutMode resizeMode=FIT"
            )
        }
    }

    fun pauseBoth() {
        facePlayer.pause()
        dtlPlayer.pause()
        playing = false
    }

    fun playBoth() {
        if (syncApplied) {
            dtlPlayer.seekTo((facePlayer.currentPosition + syncOffset).coerceAtLeast(0))
        }
        facePlayer.play()
        dtlPlayer.play()
        playing = true
    }

    fun step(player: ExoPlayer, frames: Int) {
        pauseBoth()
        player.seekTo(
            (player.currentPosition + frames * 1000L / session.fps).coerceAtLeast(0)
        )
    }

    fun stepBoth(frames: Int) {
        step(facePlayer, frames)
        step(dtlPlayer, frames)
    }

    fun setSharedSpeed(value: Float) {
        speed = value
        facePlayer.setPlaybackSpeed(value)
        dtlPlayer.setPlaybackSpeed(value)
    }

    fun restartBoth() {
        facePlayer.seekTo(0L)
        dtlPlayer.seekTo(0L)
        facePosition = 0L
        dtlPosition = 0L
    }

    fun seekFromSlider(role: CameraRole, positionMs: Long) {
        val targets = reviewSeekTargets(
            movedRole = role,
            requestedMs = positionMs,
            currentFaceMs = facePlayer.currentPosition,
            currentDtlMs = dtlPlayer.currentPosition,
            linked = linkedScrubbing,
            syncOffsetMs = if (syncApplied) syncOffset else 0L
        )
        if (role == CameraRole.FACE || linkedScrubbing) {
            facePlayer.seekTo(targets.faceMs)
            facePosition = targets.faceMs
        }
        if (role == CameraRole.DTL || linkedScrubbing) {
            dtlPlayer.seekTo(targets.dtlMs)
            dtlPosition = targets.dtlMs
        }
    }

    fun updateViewport(role: CameraRole, value: VideoViewport) {
        if (role == CameraRole.FACE) faceViewport = value else dtlViewport = value
    }

    val maximiseFace = { layoutMode = ReviewLayoutMode.FACE_FULLSCREEN }
    val maximiseDtl = { layoutMode = ReviewLayoutMode.DTL_FULLSCREEN }
    val restoreSplit = { layoutMode = ReviewLayoutMode.SPLIT }

    if (showAdvanced) {
        ModalBottomSheet(onDismissRequest = { showAdvanced = false }) {
            AdvancedReviewControls(
                faceImpact = faceImpact,
                dtlImpact = dtlImpact,
                syncApplied = syncApplied,
                zoom = maxOf(faceViewport.zoom, dtlViewport.zoom),
                onSetFaceImpact = { faceImpact = facePlayer.currentPosition },
                onSetDtlImpact = { dtlImpact = dtlPlayer.currentPosition },
                onApplySync = {
                    val face = faceImpact
                    val dtl = dtlImpact
                    if (face != null && dtl != null) {
                        syncOffset = dtl - face
                        syncApplied = true
                    }
                },
                onClear = {
                    syncApplied = false
                    faceImpact = null
                    dtlImpact = null
                    syncOffset = 0
                },
                onZoomOut = {
                    faceViewport = faceViewport.withZoom(faceViewport.zoom - .25f)
                    dtlViewport = dtlViewport.withZoom(dtlViewport.zoom - .25f)
                },
                onZoomIn = {
                    faceViewport = faceViewport.withZoom(faceViewport.zoom + .25f)
                    dtlViewport = dtlViewport.withZoom(dtlViewport.zoom + .25f)
                }
            )
        }
    }

    if (showExportChoices) {
        ModalBottomSheet(onDismissRequest = { showExportChoices = false }) {
            ReviewExportChoices(
                hasAnnotations = annotations.isNotEmpty(),
                onOriginal = { requestExport(ReviewExportMode.ORIGINAL) },
                onAnnotated = { requestExport(ReviewExportMode.ANNOTATED) }
            )
        }
    }

    if (exportRunning) {
        AlertDialog(
            onDismissRequest = {},
            confirmButton = {},
            icon = { CircularProgressIndicator() },
            title = { Text("Saving videos") },
            text = { Text(exportStatus.ifBlank { "Preparing export…" }) }
        )
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .windowInsetsPadding(WindowInsets.safeDrawing)
    ) {
        CompactReviewTopBar(
            layoutMode = layoutMode,
            onBack = onBack,
            onRestoreSplit = restoreSplit
        )

        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            if (debugLogging) {
                LaunchedEffect(maxWidth, maxHeight, layoutMode) {
                    Log.d(
                        REVIEW_LOG_TAG,
                        "reviewContent=${maxWidth}x${maxHeight} mode=$layoutMode"
                    )
                }
            }
            when (reviewArrangement(layoutMode, isPortrait)) {
                ReviewArrangement.SIDE_BY_SIDE -> Row(
                    Modifier.fillMaxSize().padding(horizontal = 4.dp, vertical = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    VideoPanel(
                        title = "Face-On",
                        role = CameraRole.FACE,
                        player = facePlayer,
                        positionMs = facePosition,
                        fps = session.fps,
                        viewport = faceViewport,
                        annotations = annotations,
                        drawingTool = if (showAnnotationTools) drawingTool else null,
                        drawingColor = Color(drawingColorValue.toULong()),
                        onViewportChange = { updateViewport(CameraRole.FACE, it) },
                        onAnnotationAdded = { annotations = annotations + it },
                        onStep = { step(facePlayer, it) },
                        onSeek = { seekFromSlider(CameraRole.FACE, it) },
                        onMaximise = maximiseFace,
                        debugLogging = debugLogging,
                        modifier = Modifier.weight(1f).fillMaxHeight()
                    )
                    VideoPanel(
                        title = "Down-the-Line",
                        role = CameraRole.DTL,
                        player = dtlPlayer,
                        positionMs = dtlPosition,
                        fps = session.fps,
                        viewport = dtlViewport,
                        annotations = annotations,
                        drawingTool = if (showAnnotationTools) drawingTool else null,
                        drawingColor = Color(drawingColorValue.toULong()),
                        onViewportChange = { updateViewport(CameraRole.DTL, it) },
                        onAnnotationAdded = { annotations = annotations + it },
                        onStep = { step(dtlPlayer, it) },
                        onSeek = { seekFromSlider(CameraRole.DTL, it) },
                        onMaximise = maximiseDtl,
                        debugLogging = debugLogging,
                        modifier = Modifier.weight(1f).fillMaxHeight()
                    )
                }

                ReviewArrangement.STACKED -> Column(
                    Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 4.dp, vertical = 2.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    VideoPanel(
                        title = "Face-On",
                        role = CameraRole.FACE,
                        player = facePlayer,
                        positionMs = facePosition,
                        fps = session.fps,
                        viewport = faceViewport,
                        annotations = annotations,
                        drawingTool = if (showAnnotationTools) drawingTool else null,
                        drawingColor = Color(drawingColorValue.toULong()),
                        onViewportChange = { updateViewport(CameraRole.FACE, it) },
                        onAnnotationAdded = { annotations = annotations + it },
                        onStep = { step(facePlayer, it) },
                        onSeek = { seekFromSlider(CameraRole.FACE, it) },
                        onMaximise = maximiseFace,
                        debugLogging = debugLogging,
                        modifier = Modifier.fillMaxWidth(),
                        portraitVideo = true
                    )
                    VideoPanel(
                        title = "Down-the-Line",
                        role = CameraRole.DTL,
                        player = dtlPlayer,
                        positionMs = dtlPosition,
                        fps = session.fps,
                        viewport = dtlViewport,
                        annotations = annotations,
                        drawingTool = if (showAnnotationTools) drawingTool else null,
                        drawingColor = Color(drawingColorValue.toULong()),
                        onViewportChange = { updateViewport(CameraRole.DTL, it) },
                        onAnnotationAdded = { annotations = annotations + it },
                        onStep = { step(dtlPlayer, it) },
                        onSeek = { seekFromSlider(CameraRole.DTL, it) },
                        onMaximise = maximiseDtl,
                        debugLogging = debugLogging,
                        modifier = Modifier.fillMaxWidth(),
                        portraitVideo = true
                    )
                }

                ReviewArrangement.SINGLE -> {
                    val showFace = layoutMode == ReviewLayoutMode.FACE_FULLSCREEN
                    VideoPanel(
                        title = if (showFace) "Face-On" else "Down-the-Line",
                        role = if (showFace) CameraRole.FACE else CameraRole.DTL,
                        player = if (showFace) facePlayer else dtlPlayer,
                        positionMs = if (showFace) facePosition else dtlPosition,
                        fps = session.fps,
                        viewport = if (showFace) faceViewport else dtlViewport,
                        annotations = annotations,
                        drawingTool = if (showAnnotationTools) drawingTool else null,
                        drawingColor = Color(drawingColorValue.toULong()),
                        onViewportChange = { value ->
                            updateViewport(if (showFace) CameraRole.FACE else CameraRole.DTL, value)
                        },
                        onAnnotationAdded = { annotations = annotations + it },
                        onStep = { frames -> step(if (showFace) facePlayer else dtlPlayer, frames) },
                        onSeek = {
                            seekFromSlider(if (showFace) CameraRole.FACE else CameraRole.DTL, it)
                        },
                        onMaximise = restoreSplit,
                        debugLogging = debugLogging,
                        modifier = Modifier.fillMaxSize(),
                        maximised = true
                    )
                }
            }
        }

        if (showAnnotationTools) {
            AnnotationToolbar(
                drawingTool = drawingTool,
                selectedColor = Color(drawingColorValue.toULong()),
                hasAnnotations = annotations.isNotEmpty(),
                onTool = { drawingTool = it },
                onColor = { drawingColorValue = it.value.toLong() },
                onUndo = { if (annotations.isNotEmpty()) annotations = annotations.dropLast(1) },
                onClear = { annotations = emptyList() },
                onResetZoom = {
                    faceViewport = VideoViewport()
                    dtlViewport = VideoViewport()
                }
            )
        }

        SharedReviewToolbar(
            playing = playing,
            speed = speed,
            layoutMode = layoutMode,
            showSpeedMenu = showSpeedMenu,
            onTogglePlayback = { if (playing) pauseBoth() else playBoth() },
            onRestartBoth = ::restartBoth,
            onStepBack = { stepBoth(-1) },
            onStepForward = { stepBoth(1) },
            onToggleSpeedMenu = { showSpeedMenu = !showSpeedMenu },
            onDismissSpeedMenu = { showSpeedMenu = false },
            onSpeed = {
                setSharedSpeed(it)
                showSpeedMenu = false
            },
            onSync = {
                val face = faceImpact
                val dtl = dtlImpact
                if (face != null && dtl != null) {
                    syncOffset = dtl - face
                    syncApplied = true
                } else {
                    showAdvanced = true
                }
            },
            syncApplied = syncApplied,
            linkedScrubbing = linkedScrubbing,
            onToggleLinkedScrubbing = { linkedScrubbing = !linkedScrubbing },
            onMaximiseFace = maximiseFace,
            onMaximiseDtl = maximiseDtl,
            onRestoreSplit = restoreSplit,
            annotationToolsVisible = showAnnotationTools,
            onAnnotations = { showAnnotationTools = !showAnnotationTools },
            onSave = { showExportChoices = true },
            onAdvanced = { showAdvanced = true }
        )
    }
}

@Composable
private fun CompactReviewTopBar(
    layoutMode: ReviewLayoutMode,
    onBack: () -> Unit,
    onRestoreSplit: () -> Unit
) {
    Surface(tonalElevation = 2.dp) {
        Row(
            Modifier.fillMaxWidth().height(48.dp).padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back")
            }
            Text(
                "Swing Review",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(Modifier.weight(1f))
            if (layoutMode != ReviewLayoutMode.SPLIT) {
                TextButton(onClick = onRestoreSplit) {
                    Icon(Icons.Default.ViewColumn, "Restore split view")
                    Spacer(Modifier.width(6.dp))
                    Text("Split view")
                }
            } else {
                Text(
                    "FACE-ON  •  DTL",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(end = 12.dp)
                )
            }
        }
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun VideoPanel(
    title: String,
    role: CameraRole,
    player: ExoPlayer,
    positionMs: Long,
    fps: Int,
    viewport: VideoViewport,
    annotations: List<VideoAnnotation>,
    drawingTool: AnnotationKind?,
    drawingColor: Color,
    onViewportChange: (VideoViewport) -> Unit,
    onAnnotationAdded: (VideoAnnotation) -> Unit,
    onStep: (Int) -> Unit,
    onSeek: (Long) -> Unit,
    onMaximise: () -> Unit,
    debugLogging: Boolean,
    modifier: Modifier,
    portraitVideo: Boolean = false,
    maximised: Boolean = false
) {
    val duration = player.duration.takeIf { it > 0 } ?: 1L
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Box(
            Modifier
                .then(
                    if (portraitVideo) Modifier.fillMaxWidth().aspectRatio(16f / 9f)
                    else Modifier.weight(1f).fillMaxWidth()
                )
                .clip(RoundedCornerShape(8.dp))
                .clipToBounds()
                .background(Color.Black)
                .onSizeChanged { size ->
                    if (debugLogging) {
                        Log.d(
                            REVIEW_LOG_TAG,
                            "$title surface=${size.width}x${size.height}px mode=" +
                                if (maximised) "fullscreen" else "panel"
                        )
                    }
                }
        ) {
            AndroidView(
                factory = { viewContext ->
                    (LayoutInflater.from(viewContext).inflate(
                        R.layout.review_player_view,
                        FrameLayout(viewContext),
                        false
                    ) as PlayerView).apply {
                        this.player = player
                        layoutParams = FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT)
                        addReviewOverlay(title)
                        applyUprightVideoTransform(viewport)
                    }
                },
                update = { view ->
                    view.player = player
                    view.applyUprightVideoTransform(viewport)
                    view.findViewWithTag<TextView>(REVIEW_TITLE_TAG)?.text = title
                    view.findViewWithTag<ImageButton>(REVIEW_MAXIMISE_TAG)?.apply {
                        visibility = View.GONE
                    }
                },
                modifier = Modifier.fillMaxSize()
            )
            VideoInteractionLayer(
                role = role,
                viewport = viewport,
                annotations = annotations,
                drawingTool = drawingTool,
                drawingColor = drawingColor,
                onViewportChange = onViewportChange,
                onAnnotationAdded = onAnnotationAdded,
                modifier = Modifier.fillMaxSize()
            )
            IconButton(
                onClick = onMaximise,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(4.dp)
                    .background(Color.Black.copy(alpha = .55f), CircleShape)
            ) {
                Icon(
                    if (maximised) Icons.Default.ViewColumn else Icons.Default.Fullscreen,
                    if (maximised) "Restore split view" else "Maximise $title",
                    tint = Color.White
                )
            }
        }

        Row(
            Modifier.fillMaxWidth().height(50.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = { onStep(-1) }) {
                Icon(Icons.Default.SkipPrevious, "$title back one frame")
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.Center) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(
                        formatReviewTime(positionMs),
                        style = MaterialTheme.typography.labelSmall
                    )
                    Text(
                        "Frame ${positionMs * fps / 1000}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Slider(
                    value = positionMs.coerceIn(0L, duration).toFloat(),
                    onValueChange = { onSeek(it.toLong()) },
                    valueRange = 0f..duration.toFloat(),
                    modifier = Modifier.fillMaxWidth().height(28.dp)
                )
            }
            IconButton(onClick = { onStep(1) }) {
                Icon(Icons.Default.SkipNext, "$title forward one frame")
            }
        }
    }
}

@Composable
private fun SharedReviewToolbar(
    playing: Boolean,
    speed: Float,
    layoutMode: ReviewLayoutMode,
    showSpeedMenu: Boolean,
    onTogglePlayback: () -> Unit,
    onRestartBoth: () -> Unit,
    onStepBack: () -> Unit,
    onStepForward: () -> Unit,
    onToggleSpeedMenu: () -> Unit,
    onDismissSpeedMenu: () -> Unit,
    onSpeed: (Float) -> Unit,
    onSync: () -> Unit,
    syncApplied: Boolean,
    linkedScrubbing: Boolean,
    onToggleLinkedScrubbing: () -> Unit,
    onMaximiseFace: () -> Unit,
    onMaximiseDtl: () -> Unit,
    onRestoreSplit: () -> Unit,
    annotationToolsVisible: Boolean,
    onAnnotations: () -> Unit,
    onSave: () -> Unit,
    onAdvanced: () -> Unit
) {
    Surface(tonalElevation = 4.dp) {
        Row(
            Modifier
                .fillMaxWidth()
                .height(52.dp)
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            FilledTonalButton(onClick = onTogglePlayback, contentPadding = PaddingValues(12.dp)) {
                Icon(if (playing) Icons.Default.Pause else Icons.Default.PlayArrow, null)
                Spacer(Modifier.width(4.dp))
                Text(if (playing) "Pause" else "Play both")
            }
            TextButton(onClick = onRestartBoth, modifier = Modifier.heightIn(min = 48.dp)) {
                Icon(Icons.Default.Replay, null)
                Spacer(Modifier.width(4.dp))
                Text("Start")
            }
            IconButton(onClick = onStepBack) {
                Icon(Icons.Default.FastRewind, "Both videos back one frame")
            }
            IconButton(onClick = onStepForward) {
                Icon(Icons.Default.FastForward, "Both videos forward one frame")
            }
            Box {
                TextButton(onClick = onToggleSpeedMenu, modifier = Modifier.heightIn(min = 48.dp)) {
                    Icon(Icons.Default.Speed, null)
                    Spacer(Modifier.width(4.dp))
                    Text("${formatSpeed(speed)}×")
                }
                DropdownMenu(expanded = showSpeedMenu, onDismissRequest = onDismissSpeedMenu) {
                    listOf(.25f, .5f, 1f).forEach { value ->
                        DropdownMenuItem(
                            text = { Text("${formatSpeed(value)}×") },
                            onClick = { onSpeed(value) },
                            leadingIcon = {
                                if (speed == value) Icon(Icons.Default.Check, null)
                            }
                        )
                    }
                }
            }
            TextButton(onClick = onSync, modifier = Modifier.heightIn(min = 48.dp)) {
                Icon(Icons.Default.Sync, null)
                Spacer(Modifier.width(4.dp))
                Text(if (syncApplied) "Synced" else "Sync")
            }
            TextButton(
                onClick = onToggleLinkedScrubbing,
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Icon(
                    if (linkedScrubbing) Icons.Default.LinkOff else Icons.Default.Link,
                    null
                )
                Spacer(Modifier.width(4.dp))
                Text(if (linkedScrubbing) "Separate" else "Link sliders")
            }
            if (layoutMode == ReviewLayoutMode.SPLIT) {
                IconButton(onClick = onMaximiseFace) {
                    Icon(Icons.Default.Fullscreen, "Maximise Face-On")
                }
                IconButton(onClick = onMaximiseDtl) {
                    Icon(Icons.Default.Fullscreen, "Maximise DTL")
                }
            } else {
                IconButton(onClick = onRestoreSplit) {
                    Icon(Icons.Default.ViewColumn, "Restore split view")
                }
            }
            TextButton(onClick = onAnnotations, modifier = Modifier.heightIn(min = 48.dp)) {
                Icon(Icons.Default.Edit, null)
                Spacer(Modifier.width(4.dp))
                Text(if (annotationToolsVisible) "Done drawing" else "Annotate")
            }
            TextButton(onClick = onSave, modifier = Modifier.heightIn(min = 48.dp)) {
                Icon(Icons.Default.SaveAlt, null)
                Spacer(Modifier.width(4.dp))
                Text("Save")
            }
            TextButton(onClick = onAdvanced, modifier = Modifier.heightIn(min = 48.dp)) {
                Icon(Icons.Default.Tune, null)
                Spacer(Modifier.width(4.dp))
                Text("Advanced")
            }
        }
    }
}

@Composable
private fun ReviewExportChoices(
    hasAnnotations: Boolean,
    onOriginal: () -> Unit,
    onAnnotated: () -> Unit
) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("Save to phone", style = MaterialTheme.typography.headlineSmall)
        Text(
            "Both Face-On and DTL videos will be added to Movies/GolfCam.",
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        FilledTonalButton(onClick = onOriginal, modifier = Modifier.fillMaxWidth()) {
            Icon(Icons.Default.VideoFile, null)
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                Text("Save originals")
                Text("Exact MP4 files; no re-encoding", style = MaterialTheme.typography.bodySmall)
            }
        }
        Button(onClick = onAnnotated, modifier = Modifier.fillMaxWidth()) {
            Icon(Icons.Default.Draw, null)
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                Text("Save annotated copies")
                Text(
                    if (hasAnnotations) "Upright copies with drawings burned in"
                    else "Upright rendered copies (no drawings yet)",
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }
        Text(
            "The app's stored originals are never changed.",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun AdvancedReviewControls(
    faceImpact: Long?,
    dtlImpact: Long?,
    syncApplied: Boolean,
    zoom: Float,
    onSetFaceImpact: () -> Unit,
    onSetDtlImpact: () -> Unit,
    onApplySync: () -> Unit,
    onClear: () -> Unit,
    onZoomOut: () -> Unit,
    onZoomIn: () -> Unit
) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("Advanced review", style = MaterialTheme.typography.titleMedium)
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            ImpactControl(
                "Face-On impact", faceImpact, onSetFaceImpact, Modifier.weight(1f)
            )
            ImpactControl(
                "DTL impact", dtlImpact, onSetDtlImpact, Modifier.weight(1f)
            )
        }
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            FilledTonalButton(
                onClick = onApplySync,
                enabled = faceImpact != null && dtlImpact != null
            ) {
                Icon(Icons.Default.Sync, null)
                Spacer(Modifier.width(6.dp))
                Text(if (syncApplied) "Synced" else "Apply sync")
            }
            TextButton(onClick = onClear) { Text("Clear markers") }
            Spacer(Modifier.weight(1f))
            Text("Zoom", style = MaterialTheme.typography.labelLarge)
            IconButton(onClick = onZoomOut) {
                Icon(Icons.Default.Remove, "Zoom out")
            }
            Text("${"%.2f".format(zoom)}×")
            IconButton(onClick = onZoomIn) {
                Icon(Icons.Default.Add, "Zoom in")
            }
        }
    }
}

@Composable
private fun ImpactControl(
    title: String,
    impactMs: Long?,
    onSet: () -> Unit,
    modifier: Modifier
) {
    ElevatedCard(modifier) {
        Row(
            Modifier.fillMaxWidth().padding(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.labelLarge)
                Text(
                    impactMs?.let(::formatReviewTime) ?: "Not set",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Button(onClick = onSet) { Text("Set") }
        }
    }
}

private fun formatReviewTime(milliseconds: Long): String =
    "%d:%05.2f".format(milliseconds / 60_000, (milliseconds % 60_000) / 1000f)

private fun formatSpeed(speed: Float): String =
    if (speed == 1f) "1.0" else speed.toString()

private fun PlayerView.addReviewOverlay(title: String) {
    val density = resources.displayMetrics.density
    val horizontalPadding = (10 * density).toInt()
    val verticalPadding = (5 * density).toInt()
    val touchTarget = (48 * density).toInt()
    addView(
        TextView(context).apply {
            tag = REVIEW_TITLE_TAG
            text = title
            setTextColor(android.graphics.Color.WHITE)
            textSize = 13f
            setPadding(horizontalPadding, verticalPadding, horizontalPadding, verticalPadding)
            setBackgroundColor(0x99000000.toInt())
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.START
            )
        }
    )
    addView(
        ImageButton(context).apply {
            tag = REVIEW_MAXIMISE_TAG
            setImageResource(R.drawable.ic_fullscreen)
            imageTintList = android.content.res.ColorStateList.valueOf(android.graphics.Color.WHITE)
            setBackgroundColor(0x73000000)
            layoutParams = FrameLayout.LayoutParams(
                touchTarget,
                touchTarget,
                Gravity.TOP or Gravity.END
            )
        }
    )
}

private data class ReviewSurfaceTransformState(
    var viewport: VideoViewport,
    val listener: View.OnLayoutChangeListener
)

@OptIn(UnstableApi::class)
private fun PlayerView.applyUprightVideoTransform(viewport: VideoViewport) {
    val existing = getTag(R.id.review_surface_transform) as? ReviewSurfaceTransformState
    val state = existing ?: run {
        lateinit var created: ReviewSurfaceTransformState
        val listener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            post { updateUprightVideoTransform(created.viewport) }
        }
        created = ReviewSurfaceTransformState(viewport, listener)
        setTag(R.id.review_surface_transform, created)
        addOnLayoutChangeListener(listener)
        videoSurfaceView?.addOnLayoutChangeListener(listener)
        created
    }
    state.viewport = viewport
    if (width > 0 && height > 0 && videoSurfaceView?.width != 0) {
        updateUprightVideoTransform(state.viewport)
    } else {
        post { updateUprightVideoTransform(state.viewport) }
    }
}

@OptIn(UnstableApi::class)
private fun PlayerView.updateUprightVideoTransform(viewport: VideoViewport) {
    val surface = videoSurfaceView ?: return
    if (width <= 0 || height <= 0 || surface.width <= 0 || surface.height <= 0) return
    val videoSize = player?.videoSize
    val scales = rotatedSurfaceFitScales(
        containerWidth = width,
        containerHeight = height,
        surfaceWidth = surface.width,
        surfaceHeight = surface.height,
        videoWidth = videoSize?.width?.takeIf { it > 0 } ?: 16,
        videoHeight = videoSize?.height?.takeIf { it > 0 } ?: 9,
        zoom = viewport.zoom
    )
    val pan = viewportPixels(viewport, width.toFloat(), height.toFloat())
    surface.pivotX = surface.width / 2f
    surface.pivotY = surface.height / 2f
    surface.rotation = 90f
    surface.scaleX = scales.scaleX
    surface.scaleY = scales.scaleY
    surface.translationX = pan.panX
    surface.translationY = pan.panY
}

private fun videoSizeLogger(label: String, enabled: Boolean): Player.Listener =
    object : Player.Listener {
        override fun onVideoSizeChanged(videoSize: VideoSize) {
            if (enabled) {
                Log.d(
                    REVIEW_LOG_TAG,
                    "$label video=${videoSize.width}x${videoSize.height}px resizeMode=FIT"
                )
            }
        }
    }
