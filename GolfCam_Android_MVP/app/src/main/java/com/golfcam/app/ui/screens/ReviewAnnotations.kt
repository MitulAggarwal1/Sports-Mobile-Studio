package com.golfcam.app.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import com.golfcam.app.domain.CameraRole
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

private const val UPRIGHT_VIDEO_ASPECT = 9f / 16f

data class VideoViewport(
    val zoom: Float = 1f,
    val panXFraction: Float = 0f,
    val panYFraction: Float = 0f
) {
    fun withZoom(value: Float): VideoViewport {
        val clamped = value.coerceIn(1f, 4f)
        return if (clamped == 1f) VideoViewport() else copy(zoom = clamped)
    }
}

val VideoViewportSaver = listSaver<VideoViewport, Float>(
    save = { listOf(it.zoom, it.panXFraction, it.panYFraction) },
    restore = { VideoViewport(it[0], it[1], it[2]) }
)

data class ViewportPixels(val panX: Float, val panY: Float)

data class VideoContentBounds(
    val left: Float,
    val top: Float,
    val width: Float,
    val height: Float
) {
    val centerX: Float get() = left + width / 2f
    val centerY: Float get() = top + height / 2f
}

fun uprightVideoContentBounds(containerWidth: Float, containerHeight: Float): VideoContentBounds {
    if (containerWidth <= 0f || containerHeight <= 0f) {
        return VideoContentBounds(0f, 0f, 0f, 0f)
    }
    val width = min(containerWidth, containerHeight * UPRIGHT_VIDEO_ASPECT)
    val height = width / UPRIGHT_VIDEO_ASPECT
    return VideoContentBounds(
        left = (containerWidth - width) / 2f,
        top = (containerHeight - height) / 2f,
        width = width,
        height = height
    )
}

fun viewportPixels(
    viewport: VideoViewport,
    containerWidth: Float,
    containerHeight: Float
): ViewportPixels {
    val bounds = uprightVideoContentBounds(containerWidth, containerHeight)
    val maxPanX = max(0f, (bounds.width * viewport.zoom - containerWidth) / 2f)
    val maxPanY = max(0f, (bounds.height * viewport.zoom - containerHeight) / 2f)
    return ViewportPixels(
        panX = viewport.panXFraction.coerceIn(-1f, 1f) * maxPanX,
        panY = viewport.panYFraction.coerceIn(-1f, 1f) * maxPanY
    )
}

fun transformedViewport(
    current: VideoViewport,
    gestureZoom: Float,
    gesturePanX: Float,
    gesturePanY: Float,
    centroidX: Float,
    centroidY: Float,
    containerWidth: Float,
    containerHeight: Float
): VideoViewport {
    if (containerWidth <= 0f || containerHeight <= 0f) return current
    val oldZoom = current.zoom.coerceIn(1f, 4f)
    val newZoom = (oldZoom * gestureZoom).coerceIn(1f, 4f)
    if (newZoom == 1f) return VideoViewport()

    val bounds = uprightVideoContentBounds(containerWidth, containerHeight)
    val oldPixels = viewportPixels(current.copy(zoom = oldZoom), containerWidth, containerHeight)
    val ratio = newZoom / oldZoom
    val requestedX = centroidX - bounds.centerX -
        (centroidX - bounds.centerX - oldPixels.panX) * ratio + gesturePanX
    val requestedY = centroidY - bounds.centerY -
        (centroidY - bounds.centerY - oldPixels.panY) * ratio + gesturePanY
    val maxPanX = max(0f, (bounds.width * newZoom - containerWidth) / 2f)
    val maxPanY = max(0f, (bounds.height * newZoom - containerHeight) / 2f)
    return VideoViewport(
        zoom = newZoom,
        panXFraction = if (maxPanX == 0f) 0f else (requestedX / maxPanX).coerceIn(-1f, 1f),
        panYFraction = if (maxPanY == 0f) 0f else (requestedY / maxPanY).coerceIn(-1f, 1f)
    )
}

enum class AnnotationKind(val label: String) {
    FREEHAND("Pen"), LINE("Line"), CIRCLE("Circle")
}

data class AnnotationPoint(val x: Float, val y: Float)

data class VideoAnnotation(
    val role: CameraRole,
    val kind: AnnotationKind,
    val colorValue: Long,
    val points: List<AnnotationPoint>
)

val VideoAnnotationsSaver = listSaver<List<VideoAnnotation>, String>(
    save = { annotations -> annotations.map(::encodeAnnotation) },
    restore = { values -> values.mapNotNull(::decodeAnnotation) }
)

@Composable
fun VideoInteractionLayer(
    role: CameraRole,
    viewport: VideoViewport,
    annotations: List<VideoAnnotation>,
    drawingTool: AnnotationKind?,
    drawingColor: Color,
    onViewportChange: (VideoViewport) -> Unit,
    onAnnotationAdded: (VideoAnnotation) -> Unit,
    modifier: Modifier = Modifier
) {
    var draft by remember(role, drawingTool) { mutableStateOf<VideoAnnotation?>(null) }
    val latestViewport by rememberUpdatedState(viewport)
    val latestTool by rememberUpdatedState(drawingTool)
    val latestColor by rememberUpdatedState(drawingColor)
    val latestViewportChange by rememberUpdatedState(onViewportChange)
    val latestAnnotationAdded by rememberUpdatedState(onAnnotationAdded)
    val interactionModifier = Modifier.pointerInput(role) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            var usedMultipleFingers = false
            latestTool?.let { tool ->
                screenToAnnotationPoint(down.position, latestViewport, size)?.let { point ->
                    draft = VideoAnnotation(
                        role = role,
                        kind = tool,
                        colorValue = latestColor.value.toLong(),
                        points = listOf(point)
                    )
                }
            }

            do {
                val event = awaitPointerEvent()
                val pressed = event.changes.filter { it.pressed }
                if (pressed.size >= 2) {
                    usedMultipleFingers = true
                    draft = null
                    val centroid = event.calculateCentroid(useCurrent = true)
                    val pan = event.calculatePan()
                    val zoom = event.calculateZoom()
                    latestViewportChange(
                        transformedViewport(
                            current = latestViewport,
                            gestureZoom = zoom,
                            gesturePanX = pan.x,
                            gesturePanY = pan.y,
                            centroidX = centroid.x,
                            centroidY = centroid.y,
                            containerWidth = size.width.toFloat(),
                            containerHeight = size.height.toFloat()
                        )
                    )
                    event.changes.forEach { it.consume() }
                } else if (pressed.size == 1 && !usedMultipleFingers) {
                    val change = pressed.first()
                    val tool = latestTool
                    if (tool == null) {
                        val delta = change.position - change.previousPosition
                        latestViewportChange(
                            transformedViewport(
                                current = latestViewport,
                                gestureZoom = 1f,
                                gesturePanX = delta.x,
                                gesturePanY = delta.y,
                                centroidX = change.position.x,
                                centroidY = change.position.y,
                                containerWidth = size.width.toFloat(),
                                containerHeight = size.height.toFloat()
                            )
                        )
                    } else {
                        screenToAnnotationPoint(change.position, latestViewport, size)?.let { point ->
                            draft = draft?.let { current ->
                                when (current.kind) {
                                    AnnotationKind.FREEHAND -> current.copy(points = current.points + point)
                                    AnnotationKind.LINE, AnnotationKind.CIRCLE ->
                                        current.copy(points = listOf(current.points.first(), point))
                                }
                            }
                        }
                    }
                    change.consume()
                }
            } while (event.changes.any { it.pressed })

            if (!usedMultipleFingers) {
                draft?.takeIf { annotationIsVisible(it) }?.let(latestAnnotationAdded)
            }
            draft = null
        }
    }

    Canvas(modifier.fillMaxSize().then(interactionModifier)) {
        val visible = annotations.asSequence().filter { it.role == role }.toList()
        (visible + listOfNotNull(draft)).forEach { annotation ->
            drawVideoAnnotation(annotation, viewport)
        }
    }
}

@Composable
fun AnnotationToolbar(
    drawingTool: AnnotationKind?,
    selectedColor: Color,
    hasAnnotations: Boolean,
    onTool: (AnnotationKind?) -> Unit,
    onColor: (Color) -> Unit,
    onUndo: () -> Unit,
    onClear: () -> Unit,
    onResetZoom: () -> Unit
) {
    val colors = listOf(Color.Yellow, Color.Red, Color.Green, Color.Cyan, Color.White)
    Surface(tonalElevation = 3.dp) {
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            FilterChip(
                selected = drawingTool == null,
                onClick = { onTool(null) },
                label = { Text("Navigate") }
            )
            AnnotationKind.entries.forEach { tool ->
                FilterChip(
                    selected = drawingTool == tool,
                    onClick = { onTool(tool) },
                    label = { Text(tool.label) }
                )
            }
            Spacer(Modifier.width(6.dp))
            colors.forEach { color ->
                Surface(
                    onClick = { onColor(color) },
                    shape = CircleShape,
                    color = color,
                    border = if (color == selectedColor) {
                        androidx.compose.foundation.BorderStroke(3.dp, MaterialTheme.colorScheme.primary)
                    } else androidx.compose.foundation.BorderStroke(1.dp, Color.Gray),
                    modifier = Modifier.size(30.dp)
                ) {}
            }
            TextButton(onClick = onUndo, enabled = hasAnnotations) { Text("Undo") }
            TextButton(onClick = onClear, enabled = hasAnnotations) { Text("Clear") }
            TextButton(onClick = onResetZoom) { Text("Reset zoom") }
        }
    }
}

private fun screenToAnnotationPoint(
    screen: Offset,
    viewport: VideoViewport,
    canvasSize: androidx.compose.ui.unit.IntSize
): AnnotationPoint? {
    val width = canvasSize.width.toFloat()
    val height = canvasSize.height.toFloat()
    val bounds = uprightVideoContentBounds(width, height)
    if (bounds.width <= 0f || bounds.height <= 0f) return null
    val pan = viewportPixels(viewport, width, height)
    val unzoomedX = bounds.centerX + (screen.x - bounds.centerX - pan.panX) / viewport.zoom
    val unzoomedY = bounds.centerY + (screen.y - bounds.centerY - pan.panY) / viewport.zoom
    val x = (unzoomedX - bounds.left) / bounds.width
    val y = (unzoomedY - bounds.top) / bounds.height
    if (x !in 0f..1f || y !in 0f..1f) return null
    return AnnotationPoint(x, y)
}

private fun annotationIsVisible(annotation: VideoAnnotation): Boolean = when (annotation.kind) {
    AnnotationKind.FREEHAND -> annotation.points.size > 1
    AnnotationKind.LINE, AnnotationKind.CIRCLE -> annotation.points.size == 2 &&
        (abs(annotation.points[0].x - annotation.points[1].x) > .005f ||
            abs(annotation.points[0].y - annotation.points[1].y) > .005f)
}

private fun encodeAnnotation(annotation: VideoAnnotation): String = buildString {
    append(annotation.role.name).append('|')
    append(annotation.kind.name).append('|')
    append(annotation.colorValue).append('|')
    append(annotation.points.joinToString(";") { "${it.x},${it.y}" })
}

private fun decodeAnnotation(value: String): VideoAnnotation? = runCatching {
    val parts = value.split('|', limit = 4)
    VideoAnnotation(
        role = CameraRole.valueOf(parts[0]),
        kind = AnnotationKind.valueOf(parts[1]),
        colorValue = parts[2].toLong(),
        points = parts[3].split(';').filter(String::isNotBlank).map { encodedPoint ->
            val point = encodedPoint.split(',', limit = 2)
            AnnotationPoint(point[0].toFloat(), point[1].toFloat())
        }
    )
}.getOrNull()

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawVideoAnnotation(
    annotation: VideoAnnotation,
    viewport: VideoViewport
) {
    if (annotation.points.isEmpty()) return
    val bounds = uprightVideoContentBounds(size.width, size.height)
    val pan = viewportPixels(viewport, size.width, size.height)
    fun mapped(point: AnnotationPoint): Offset {
        val baseX = bounds.left + point.x * bounds.width
        val baseY = bounds.top + point.y * bounds.height
        return Offset(
            x = bounds.centerX + (baseX - bounds.centerX) * viewport.zoom + pan.panX,
            y = bounds.centerY + (baseY - bounds.centerY) * viewport.zoom + pan.panY
        )
    }
    val color = Color(annotation.colorValue.toULong())
    val strokeWidth = 4.dp.toPx()
    when (annotation.kind) {
        AnnotationKind.FREEHAND -> annotation.points.zipWithNext().forEach { (start, end) ->
            drawLine(color, mapped(start), mapped(end), strokeWidth)
        }
        AnnotationKind.LINE -> if (annotation.points.size >= 2) {
            drawLine(color, mapped(annotation.points.first()), mapped(annotation.points.last()), strokeWidth)
        }
        AnnotationKind.CIRCLE -> if (annotation.points.size >= 2) {
            val center = mapped(annotation.points.first())
            val edge = mapped(annotation.points.last())
            drawCircle(
                color = color,
                radius = hypot(edge.x - center.x, edge.y - center.y),
                center = center,
                style = Stroke(strokeWidth)
            )
        }
    }
}
