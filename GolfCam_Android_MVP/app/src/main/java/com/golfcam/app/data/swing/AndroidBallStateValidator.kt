package com.golfcam.app.data.swing

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.os.Build
import com.golfcam.app.domain.LocalVideo
import com.golfcam.app.domain.SwingCandidate
import com.golfcam.app.domain.SwingDetectionException
import java.io.File
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class AndroidBallStateValidator : BallStateValidator {
    override val version: String = BALL_VALIDATOR_VERSION

    override suspend fun validate(
        video: LocalVideo,
        candidate: SwingCandidate,
        sourceDurationSeconds: Double,
        configuration: BallValidatorConfiguration
    ): BallStateValidationResult = withContext(Dispatchers.Default) {
        val source = File(video.path)
        if (!source.isFile || !source.canRead()) {
            throw SwingDetectionException("Ball validator source video is missing or unreadable")
        }
        val started = System.nanoTime()
        val windows = ballEvaluationWindows(candidate, sourceDurationSeconds, configuration)
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(source.absolutePath)
            val sourceWidth = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                ?.toIntOrNull()?.takeIf { it > 0 } ?: configuration.analysisWidth
            val sourceHeight = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                ?.toIntOrNull()?.takeIf { it > 0 } ?: configuration.analysisWidth
            val pre = windows.preSampleSeconds.mapNotNull { timestamp ->
                decodeLuma(
                    retriever,
                    timestamp,
                    configuration.analysisWidth,
                    sourceWidth,
                    sourceHeight
                )
            }
            val post = windows.postSampleSeconds.mapNotNull { timestamp ->
                decodeLuma(
                    retriever,
                    timestamp,
                    configuration.analysisWidth,
                    sourceWidth,
                    sourceHeight
                )
            }
            if (pre.isEmpty() || post.isEmpty()) {
                throw SwingDetectionException("Ball validator could not decode evaluation frames")
            }
            val elapsed = (System.nanoTime() - started) / 1_000_000_000.0
            LumaBallStateAnalyzer(configuration).validate(pre, post, elapsed)
        } catch (error: SwingDetectionException) {
            throw error
        } catch (error: Exception) {
            throw SwingDetectionException("Ball state validation failed for this video", error)
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun decodeLuma(
        retriever: MediaMetadataRetriever,
        timestampSeconds: Double,
        analysisWidth: Int,
        sourceWidth: Int,
        sourceHeight: Int
    ): LumaFrame? {
        val outputWidth = minOf(sourceWidth, analysisWidth)
        val outputHeight = max(1, (sourceHeight * outputWidth.toDouble() / sourceWidth).roundToInt())
        val timeUs = (timestampSeconds * 1_000_000.0).roundToLong()
        val source = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            retriever.getScaledFrameAtTime(
                timeUs,
                MediaMetadataRetriever.OPTION_CLOSEST,
                outputWidth,
                outputHeight
            )
        } else {
            retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST)
        } ?: return null
        val scaled = if (source.width == outputWidth && source.height == outputHeight) source
            else Bitmap.createScaledBitmap(source, outputWidth, outputHeight, true)
        if (scaled !== source) source.recycle()
        return try {
            val argb = IntArray(outputWidth * outputHeight)
            scaled.getPixels(argb, 0, outputWidth, 0, 0, outputWidth, outputHeight)
            val luma = ByteArray(argb.size)
            argb.forEachIndexed { index, color ->
                val red = color shr 16 and 0xff
                val green = color shr 8 and 0xff
                val blue = color and 0xff
                luma[index] = ((77 * red + 150 * green + 29 * blue) shr 8).toByte()
            }
            LumaFrame(timestampSeconds, outputWidth, outputHeight, luma)
        } finally {
            scaled.recycle()
        }
    }
}
