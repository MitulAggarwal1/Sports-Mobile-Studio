package com.golfcam.app.data.swing

import android.graphics.ImageFormat
import android.media.Image
import android.media.ImageReader
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Handler
import android.os.HandlerThread
import com.golfcam.app.domain.LocalVideo
import com.golfcam.app.domain.SwingDetectionEngine
import com.golfcam.app.domain.SwingDetectionException
import com.golfcam.app.domain.SwingDetectionResult
import java.io.File
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class DecodedAnalysisVideo(
    val frames: List<LumaFrame>,
    val sourceDurationSeconds: Double
)

internal fun interface AndroidVideoFrameDecoder {
    suspend fun decode(
        video: LocalVideo,
        parameters: SwingDetectorParameters
    ): DecodedAnalysisVideo
}

class AndroidSwingDetectionEngine private constructor(
    private val parameters: SwingDetectorParameters,
    private val decoder: AndroidVideoFrameDecoder
) : SwingDetectionEngine {
    constructor(parameters: SwingDetectorParameters = SwingDetectorParameters()) :
        this(parameters, MediaCodecVideoFrameDecoder())

    internal constructor(
        decoder: AndroidVideoFrameDecoder,
        parameters: SwingDetectorParameters = SwingDetectorParameters()
    ) : this(parameters, decoder)

    override suspend fun analyze(video: LocalVideo): SwingDetectionResult {
        val source = File(video.path)
        if (!source.isFile || !source.canRead()) {
            throw SwingDetectionException("Video is missing or unreadable: ${video.path}")
        }
        val started = System.nanoTime()
        val decoded = try {
            decoder.decode(video, parameters)
        } catch (error: SwingDetectionException) {
            throw error
        } catch (error: Exception) {
            throw SwingDetectionException("Android media decoder could not analyze the video", error)
        }
        val candidates = withContext(Dispatchers.Default) {
            MotionSwingDetector(parameters).detect(decoded.frames)
        }
        val analysisSeconds = (System.nanoTime() - started) / 1_000_000_000.0
        return SwingDetectionResult(
            candidates = candidates,
            sourceDurationSeconds = decoded.sourceDurationSeconds,
            analysisDurationSeconds = analysisSeconds,
            backend = BACKEND,
            framesAnalyzed = decoded.frames.size,
            sourceVideoId = video.id,
            sourceRecordingStartedAtEpochMillis = video.recordingStartedAtEpochMillis,
            sourceCameraId = video.sourceCameraId
        )
    }

    companion object {
        const val BACKEND = "android-mediacodec"
    }
}

internal class MediaCodecVideoFrameDecoder : AndroidVideoFrameDecoder {
    override suspend fun decode(
        video: LocalVideo,
        parameters: SwingDetectorParameters
    ): DecodedAnalysisVideo = withContext(Dispatchers.Default) {
        decodeBlocking(video, parameters)
    }

    private fun decodeBlocking(
        video: LocalVideo,
        parameters: SwingDetectorParameters
    ): DecodedAnalysisVideo {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        var codecStarted = false
        var imageReader: ImageReader? = null
        var imageThread: HandlerThread? = null
        val imageQueue = ArrayBlockingQueue<Image>(2)
        try {
            extractor.setDataSource(video.path)
            val trackIndex = (0 until extractor.trackCount).firstOrNull { index ->
                extractor.getTrackFormat(index)
                    .getString(MediaFormat.KEY_MIME)
                    ?.startsWith("video/") == true
            } ?: throw SwingDetectionException("Video contains no decodable video track")
            extractor.selectTrack(trackIndex)
            val format = extractor.getTrackFormat(trackIndex)
            val mime = format.getString(MediaFormat.KEY_MIME)
                ?: throw SwingDetectionException("Video track has no MIME type")
            val sourceWidth = format.getInteger(MediaFormat.KEY_WIDTH)
            val sourceHeight = format.getInteger(MediaFormat.KEY_HEIGHT)
            val durationUs = if (format.containsKey(MediaFormat.KEY_DURATION)) {
                format.getLong(MediaFormat.KEY_DURATION)
            } else {
                throw SwingDetectionException("Video track has no source duration")
            }
            if (sourceWidth <= 0 || sourceHeight <= 0 || durationUs <= 0) {
                throw SwingDetectionException("Video track metadata is invalid")
            }

            imageReader = ImageReader.newInstance(
                sourceWidth,
                sourceHeight,
                ImageFormat.YUV_420_888,
                2
            )
            imageThread = HandlerThread("GolfCamSwingDecoder").apply { start() }
            imageReader.setOnImageAvailableListener({ reader ->
                val image = runCatching { reader.acquireNextImage() }.getOrNull()
                if (image != null && !imageQueue.offer(image)) image.close()
            }, Handler(imageThread.looper))

            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(format, imageReader.surface, null, 0)
            codec.start()
            codecStarted = true

            val frames = decodeFrames(
                extractor,
                codec,
                imageQueue,
                sourceWidth,
                sourceHeight,
                parameters,
                durationUs
            )
            if (frames.isEmpty()) {
                throw SwingDetectionException("Android media decoder produced no analysis frames")
            }
            return DecodedAnalysisVideo(frames, durationUs / 1_000_000.0)
        } catch (error: SwingDetectionException) {
            throw error
        } catch (error: Exception) {
            throw SwingDetectionException("Malformed or unsupported video", error)
        } finally {
            imageReader?.setOnImageAvailableListener(null, null)
            while (true) imageQueue.poll()?.close() ?: break
            if (codecStarted) runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
            runCatching { imageReader?.close() }
            imageThread?.quitSafely()
            runCatching { imageThread?.join(2_000) }
        }
    }

    private fun decodeFrames(
        extractor: MediaExtractor,
        codec: MediaCodec,
        imageQueue: ArrayBlockingQueue<Image>,
        sourceWidth: Int,
        sourceHeight: Int,
        parameters: SwingDetectorParameters,
        durationUs: Long
    ): List<LumaFrame> {
        val frames = mutableListOf<LumaFrame>()
        val info = MediaCodec.BufferInfo()
        val sampleIntervalUs = (1_000_000.0 / parameters.analysisFps).roundToInt().toLong()
        val deadlineNanos = System.nanoTime() +
            max(MINIMUM_DECODE_TIMEOUT_SECONDS, durationUs / 1_000_000.0 * 10.0)
                .times(1_000_000_000.0).toLong()
        var nextSampleUs = 0L
        var inputEnded = false
        var outputEnded = false
        while (!outputEnded) {
            if (System.nanoTime() > deadlineNanos) {
                throw SwingDetectionException("Android media decoding timed out")
            }
            if (!inputEnded) {
                val inputIndex = codec.dequeueInputBuffer(CODEC_POLL_TIMEOUT_US)
                if (inputIndex >= 0) {
                    val inputBuffer = codec.getInputBuffer(inputIndex)
                        ?: throw SwingDetectionException("Decoder input buffer unavailable")
                    inputBuffer.clear()
                    val sampleSize = extractor.readSampleData(inputBuffer, 0)
                    if (sampleSize < 0) {
                        codec.queueInputBuffer(
                            inputIndex,
                            0,
                            0,
                            0,
                            MediaCodec.BUFFER_FLAG_END_OF_STREAM
                        )
                        inputEnded = true
                    } else {
                        codec.queueInputBuffer(
                            inputIndex,
                            0,
                            sampleSize,
                            extractor.sampleTime,
                            extractor.sampleFlags
                        )
                        extractor.advance()
                    }
                }
            }

            val outputIndex = codec.dequeueOutputBuffer(info, CODEC_POLL_TIMEOUT_US)
            if (outputIndex >= 0) {
                val endOfStream = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                val shouldSample = !endOfStream && info.presentationTimeUs >= nextSampleUs
                codec.releaseOutputBuffer(outputIndex, shouldSample)
                if (shouldSample) {
                    val image = imageQueue.poll(IMAGE_WAIT_SECONDS, TimeUnit.SECONDS)
                        ?: throw SwingDetectionException("Timed out waiting for decoded video frame")
                    image.use {
                        frames += downsampleLuma(
                            it,
                            info.presentationTimeUs / 1_000_000.0,
                            sourceWidth,
                            sourceHeight,
                            parameters.analysisWidth
                        )
                    }
                    while (nextSampleUs <= info.presentationTimeUs) {
                        nextSampleUs += sampleIntervalUs
                    }
                }
                outputEnded = endOfStream
            }
        }
        return frames
    }

    private fun downsampleLuma(
        image: Image,
        mediaTimeSeconds: Double,
        sourceWidth: Int,
        sourceHeight: Int,
        maximumWidth: Int
    ): LumaFrame {
        val crop = image.cropRect
        val inputWidth = minOf(sourceWidth, crop.width())
        val inputHeight = minOf(sourceHeight, crop.height())
        val outputWidth = minOf(inputWidth, maximumWidth)
        val outputHeight = max(1, (inputHeight * outputWidth.toDouble() / inputWidth).roundToInt())
        val plane = image.planes.firstOrNull()
            ?: throw SwingDetectionException("Decoded frame has no luma plane")
        val buffer = plane.buffer.duplicate()
        val pixels = ByteArray(outputWidth * outputHeight)
        for (outputY in 0 until outputHeight) {
            val sourceY = crop.top + outputY * inputHeight / outputHeight
            for (outputX in 0 until outputWidth) {
                val sourceX = crop.left + outputX * inputWidth / outputWidth
                val offset = sourceY * plane.rowStride + sourceX * plane.pixelStride
                if (offset !in 0 until buffer.limit()) {
                    throw SwingDetectionException("Decoded luma plane is truncated")
                }
                pixels[outputY * outputWidth + outputX] = buffer.get(offset)
            }
        }
        return LumaFrame(mediaTimeSeconds, outputWidth, outputHeight, pixels)
    }

    companion object {
        private const val CODEC_POLL_TIMEOUT_US = 10_000L
        private const val IMAGE_WAIT_SECONDS = 5L
        private const val MINIMUM_DECODE_TIMEOUT_SECONDS = 30.0
    }
}
