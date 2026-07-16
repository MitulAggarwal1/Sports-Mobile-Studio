package com.golfcam.app.ui.screens

import android.content.ContentValues
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.annotation.OptIn
import androidx.compose.ui.graphics.toArgb
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.CanvasOverlay
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.ScaleAndRotateTransformation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import com.golfcam.app.domain.CameraRole
import com.golfcam.app.domain.GolfSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.net.URL
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.hypot

enum class ReviewExportMode { ORIGINAL, ANNOTATED }

data class ReviewExportResult(val saved: List<Uri>, val mode: ReviewExportMode)

class ReviewVideoExporter(private val context: Context) {
    suspend fun export(
        session: GolfSession,
        annotations: List<VideoAnnotation>,
        mode: ReviewExportMode,
        onProgress: (String) -> Unit
    ): ReviewExportResult {
        val videos = listOf(
            Triple(CameraRole.FACE, Uri.parse(session.faceVideoUrl), "face"),
            Triple(CameraRole.DTL, Uri.parse(session.dtlVideoUrl), "dtl")
        )
        val saved = mutableListOf<Uri>()
        val temporaryDirectory = File(context.cacheDir, "review-export").apply { mkdirs() }
        try {
            videos.forEachIndexed { index, (role, input, suffix) ->
                val roleName = if (role == CameraRole.FACE) "Face-On" else "DTL"
                onProgress("${if (mode == ReviewExportMode.ANNOTATED) "Rendering" else "Saving"} $roleName (${index + 1}/2)")
                val galleryName = "GolfCam_${safeName(session.id)}_${suffix}_${mode.name.lowercase()}.mp4"
                val source = if (mode == ReviewExportMode.ANNOTATED) {
                    val output = File(temporaryDirectory, "${session.id}-$suffix-${System.nanoTime()}.mp4")
                    renderAnnotated(input, output, annotations.filter { it.role == role })
                    Uri.fromFile(output)
                } else {
                    input
                }
                saved += copyToGallery(source, galleryName)
                if (mode == ReviewExportMode.ANNOTATED) source.path?.let { File(it).delete() }
            }
            return ReviewExportResult(saved, mode)
        } catch (error: Throwable) {
            saved.forEach { runCatching { context.contentResolver.delete(it, null, null) } }
            throw error
        } finally {
            temporaryDirectory.listFiles()?.forEach(File::delete)
        }
    }

    @OptIn(UnstableApi::class)
    private suspend fun renderAnnotated(
        input: Uri,
        output: File,
        annotations: List<VideoAnnotation>
    ) = withContext(Dispatchers.Main.immediate) {
        output.delete()
        val drawingOverlay = AnnotationCanvasOverlay(annotations)
        val effects = Effects(
            emptyList(),
            listOf(
                ScaleAndRotateTransformation.Builder().setRotationDegrees(90f).build(),
                OverlayEffect(listOf(drawingOverlay))
            )
        )
        val item = EditedMediaItem.Builder(MediaItem.fromUri(input))
            .setEffects(effects)
            .build()

        suspendCancellableCoroutine { continuation ->
            lateinit var transformer: Transformer
            transformer = Transformer.Builder(context)
                .addListener(object : Transformer.Listener {
                    override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                        if (continuation.isActive) continuation.resume(Unit)
                    }

                    override fun onError(
                        composition: Composition,
                        exportResult: ExportResult,
                        exportException: ExportException
                    ) {
                        if (continuation.isActive) continuation.resumeWithException(exportException)
                    }
                })
                .build()
            continuation.invokeOnCancellation { transformer.cancel() }
            transformer.start(item, output.absolutePath)
        }
    }

    private suspend fun copyToGallery(source: Uri, displayName: String): Uri =
        withContext(Dispatchers.IO) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Video.Media.DISPLAY_NAME, displayName)
                    put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                    put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/GolfCam")
                    put(MediaStore.Video.Media.IS_PENDING, 1)
                }
                val resolver = context.contentResolver
                val target = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                    ?: error("Could not create a video in the phone gallery")
                try {
                    openInput(source).use { input ->
                        resolver.openOutputStream(target, "w")?.use { output -> input.copyTo(output) }
                            ?: error("Could not open the gallery video for writing")
                    }
                    values.clear()
                    values.put(MediaStore.Video.Media.IS_PENDING, 0)
                    resolver.update(target, values, null, null)
                    target
                } catch (error: Throwable) {
                    resolver.delete(target, null, null)
                    throw error
                }
            } else {
                @Suppress("DEPRECATION")
                val directory = File(
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES),
                    "GolfCam"
                ).apply { mkdirs() }
                val target = File(directory, displayName)
                openInput(source).use { input -> target.outputStream().use(input::copyTo) }
                MediaScannerConnection.scanFile(context, arrayOf(target.absolutePath), arrayOf("video/mp4"), null)
                Uri.fromFile(target)
            }
        }

    private fun openInput(source: Uri) = when (source.scheme?.lowercase()) {
        "http", "https" -> URL(source.toString()).openStream()
        else -> context.contentResolver.openInputStream(source)
            ?: error("Could not open ${source.lastPathSegment ?: "video"}")
    }

    private fun safeName(value: String): String =
        value.replace(Regex("[^A-Za-z0-9._-]"), "_").take(80)
}

@OptIn(UnstableApi::class)
private class AnnotationCanvasOverlay(
    private val annotations: List<VideoAnnotation>
) : CanvasOverlay(true) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    override fun onDraw(canvas: Canvas, presentationTimeUs: Long) {
        paint.strokeWidth = minOf(canvas.width, canvas.height) / 180f
        annotations.forEach { annotation ->
            paint.color = androidx.compose.ui.graphics.Color(annotation.colorValue.toULong()).toArgb()
            fun x(point: AnnotationPoint) = point.x * canvas.width
            fun y(point: AnnotationPoint) = point.y * canvas.height
            when (annotation.kind) {
                AnnotationKind.FREEHAND -> annotation.points.zipWithNext().forEach { (start, end) ->
                    canvas.drawLine(x(start), y(start), x(end), y(end), paint)
                }
                AnnotationKind.LINE -> if (annotation.points.size >= 2) {
                    canvas.drawLine(
                        x(annotation.points.first()), y(annotation.points.first()),
                        x(annotation.points.last()), y(annotation.points.last()), paint
                    )
                }
                AnnotationKind.CIRCLE -> if (annotation.points.size >= 2) {
                    val center = annotation.points.first()
                    val edge = annotation.points.last()
                    val radius = hypot(x(edge) - x(center), y(edge) - y(center))
                    canvas.drawCircle(x(center), y(center), radius, paint)
                }
            }
        }
    }
}
