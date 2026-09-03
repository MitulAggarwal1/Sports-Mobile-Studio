package com.golfcam.app.data.swing

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.media.MediaMetadataRetriever
import android.os.Build
import android.util.Log
import com.golfcam.app.domain.LocalVideo
import com.golfcam.app.domain.SwingCandidate
import com.golfcam.app.domain.SwingDetectionException
import java.io.File
import java.io.FileOutputStream
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class AndroidBallStateValidator(private val context: Context) :
    BallStateValidator, OnnxFrameDebugger, AutoCloseable {
    override val version: String = BALL_VALIDATOR_VERSION
    private var detectorKey: Pair<Float, Float>? = null
    private var onnxDetector: OnnxGolfBallDetector? = null

    override suspend fun validate(
        video: LocalVideo,
        candidate: SwingCandidate,
        sourceDurationSeconds: Double,
        configuration: BallValidatorConfiguration
    ): BallStateValidationResult = withContext(Dispatchers.Default) {
        val source = File(video.path)
        if (!source.isFile || !source.canRead()) throw SwingDetectionException(
            "Ball validator source video is missing or unreadable"
        )
        val started = System.nanoTime()
        val windows = ballEvaluationWindows(candidate, sourceDurationSeconds, configuration)
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(source.absolutePath)
            val sourceWidth = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                ?.toIntOrNull()?.takeIf { it > 0 } ?: configuration.analysisWidth
            val sourceHeight = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                ?.toIntOrNull()?.takeIf { it > 0 } ?: configuration.analysisWidth
            val rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
                ?.toFloatOrNull() ?: 0f
            val decodeWidth = if (configuration.backend == GolfBallDetectorBackend.ONNX_YOLO) {
                sourceWidth
            } else configuration.analysisWidth
            val extractionStart = System.nanoTime()
            val pre = windows.preSampleSeconds.mapNotNull {
                decodeBitmap(retriever, it, decodeWidth, sourceWidth, sourceHeight, rotation)
            }
            val post = windows.postSampleSeconds.mapNotNull {
                decodeBitmap(retriever, it, decodeWidth, sourceWidth, sourceHeight, rotation)
            }
            val extractionMilliseconds = elapsedMilliseconds(extractionStart)
            if (pre.isEmpty() || post.isEmpty()) {
                recycle(pre + post)
                throw SwingDetectionException("Ball validator could not decode evaluation frames")
            }
            try {
                when (configuration.backend) {
                    GolfBallDetectorBackend.ONNX_YOLO -> validateOnnx(
                        pre, post, configuration, started, extractionMilliseconds
                    )
                    GolfBallDetectorBackend.LEGACY_BRIGHT_BLOB -> validateLegacy(pre, post, configuration, started)
                }
            } finally { recycle(pre + post) }
        } catch (error: SwingDetectionException) {
            throw error
        } catch (error: GolfBallModelException) {
            throw SwingDetectionException("ONNX golf ball detector unavailable: ${error.message}", error)
        } catch (error: Exception) {
            throw SwingDetectionException("Ball state validation failed for this video", error)
        } finally { runCatching { retriever.release() } }
    }

    override suspend fun debugOnnxFrame(
        video: LocalVideo,
        timestampSeconds: Double,
        configuration: BallValidatorConfiguration,
        ignoreRoi: Boolean
    ): OnnxFrameDebugReport = withContext(Dispatchers.Default) {
        val source = File(video.path)
        if (!source.isFile || !source.canRead()) throw SwingDetectionException(
            "ONNX debug source video is missing or unreadable"
        )
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(source.absolutePath)
            val width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                ?.toIntOrNull()?.takeIf { it > 0 } ?: error("Video width unavailable")
            val height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                ?.toIntOrNull()?.takeIf { it > 0 } ?: error("Video height unavailable")
            val rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
                ?.toFloatOrNull() ?: 0f
            val frame = decodeBitmap(retriever, timestampSeconds, width, width, height, rotation)
                ?: throw SwingDetectionException("Could not decode representative ONNX debug frame")
            try {
                val inferenceRoi = if (ignoreRoi) null else configuration.roi
                val inference = detector(configuration).debugInference(frame, inferenceRoi)
                val directory = saveDebugFrames(
                    frame, inference.preparedInput, video.id,
                    if (ignoreRoi) "full" else "roi", configuration.roi
                )
                val decode = inference.decode
                val roiPixels = roiBounds(configuration.roi, frame.width, frame.height)
                val insideRoi = filterGolfBallDetectionsByCenter(
                    inference.allDetections, configuration.roi
                )
                OnnxFrameDebugReport(
                    timestampSeconds, ignoreRoi, frame.width, frame.height,
                    roiPixels, inference.preparedInput.transform, inference.preparedInput.shape,
                    inference.preparedInput.minimum, inference.preparedInput.maximum,
                    inference.preparedInput.mean, inference.outputShape,
                    decode.maximumRawConfidence, decode.topRawPredictions,
                    decode.topThresholdPredictions, decode.boxesBeforeNms,
                    inference.allDetections.size,
                    inference.allDetections, insideRoi, inference.roiDetections,
                    inference.roiDetections.firstOrNull(), inference.model, inference.timing,
                    directory.absolutePath
                )
            } finally { frame.recycle() }
        } catch (error: SwingDetectionException) {
            throw error
        } catch (error: Exception) {
            throw SwingDetectionException("ONNX frame debug failed: ${error.message}", error)
        } finally { retriever.release() }
    }

    private fun saveDebugFrames(
        frame: Bitmap,
        input: YoloInput,
        videoId: String,
        mode: String,
        searchRoi: NormalizedRoi
    ): File {
        val root = requireNotNull(context.getExternalFilesDir(null)) { "External debug storage unavailable" }
        val safeId = videoId.replace(Regex("[^A-Za-z0-9_.-]"), "_").take(80)
        val directory = File(root, "onnx_debug/${safeId}_$mode").apply { mkdirs() }
        listOf("original_frame.png", "roi_crop.png", "letterboxed_640.png").forEach {
            File(directory, it).delete()
        }
        savePng(frame, File(directory, "original_frame.png"))
        val t = input.transform
        val cropBounds = roiBounds(searchRoi, frame.width, frame.height)
        val crop = Bitmap.createBitmap(
            frame, cropBounds.left, cropBounds.top,
            cropBounds.right - cropBounds.left, cropBounds.bottom - cropBounds.top
        )
        try { savePng(crop, File(directory, "roi_crop.png")) } finally { crop.recycle() }
        val letterbox = Bitmap.createBitmap(t.inputSize, t.inputSize, Bitmap.Config.ARGB_8888)
        letterbox.setPixels(input.letterboxedPixels, 0, t.inputSize, 0, 0, t.inputSize, t.inputSize)
        try { savePng(letterbox, File(directory, "letterboxed_640.png")) }
        finally { letterbox.recycle() }
        return directory
    }

    private fun savePng(bitmap: Bitmap, destination: File) {
        FileOutputStream(destination).use { output ->
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) { "Could not save debug PNG" }
        }
    }

    private suspend fun validateOnnx(
        pre: List<Bitmap>,
        post: List<Bitmap>,
        configuration: BallValidatorConfiguration,
        started: Long,
        extractionMilliseconds: Double
    ): BallStateValidationResult {
        val detector = detector(configuration)
        val timings = mutableListOf<GolfBallFrameTiming>()
        suspend fun inference(bitmap: Bitmap): OnnxFrameDebugInference {
            val inference = detector.debugInference(bitmap, configuration.roi)
            timings += inference.timing
            return inference
        }
        val preInferences = pre.map { inference(it) }
        val postInferences = post.map { inference(it) }
        val preDetections = preInferences.map { it.roiDetections }
        val postDetections = postInferences.map { it.roiDetections }
        val temporalStart = System.nanoTime()
        val preSelected = selectTemporallyConsistentDetections(
            preDetections, pre.first().width, pre.first().height,
            configuration.maximumPositionJitterPixels
        )
        val postSelected = selectTemporallyConsistentDetections(
            postDetections, post.first().width, post.first().height,
            configuration.maximumPositionJitterPixels
        )
        fun observe(detection: GolfBallDetection?, bitmap: Bitmap): BallObservation =
            detection?.let {
                BallObservation(
                    true, it.confidence, it.centerX * bitmap.width, it.centerY * bitmap.height,
                    (it.boundingBox.right - it.boundingBox.left) * bitmap.width,
                    it.boundingBox, GolfBallDetectorBackend.ONNX_YOLO
                )
            } ?: BallObservation(false, 0f, backend = GolfBallDetectorBackend.ONNX_YOLO)
        val analyzed = LumaBallStateAnalyzer(configuration).validateObservations(
            preSelected.mapIndexed { index, detection -> observe(detection, pre[index]) },
            postSelected.mapIndexed { index, detection -> observe(detection, post[index]) },
            0.0,
            GolfBallDetectorBackend.ONNX_YOLO, timings
        )
        val temporalMilliseconds = elapsedMilliseconds(temporalStart)
        val representativeIndex = preInferences.size / 2
        val representative = preInferences[representativeIndex]
        val result = analyzed.copy(
            processingDurationSeconds = elapsedSeconds(started),
            extractionMilliseconds = extractionMilliseconds,
            temporalAggregationMilliseconds = temporalMilliseconds,
            representativeFullFrameDetections = representative.allDetections,
            representativeInsideRoiDetections = representative.roiDetections,
            representativeSelectedDetection = preSelected[representativeIndex]
        )
        Log.d(
            "GolfCamBallDetector",
            "backend=ONNX_YOLO frames=${timings.size} " +
                "preprocessMs=${timings.sumOf { it.preprocessMilliseconds }} " +
                "inferenceMs=${timings.sumOf { it.inferenceMilliseconds }} " +
                "postprocessMs=${timings.sumOf { it.postprocessMilliseconds }} " +
                "roiFilterMs=${timings.sumOf { it.roiFilteringMilliseconds }} " +
                "extractionMs=$extractionMilliseconds temporalMs=$temporalMilliseconds " +
                "viewTotalMs=${result.processingDurationSeconds * 1000.0}"
        )
        return result
    }

    private fun validateLegacy(
        pre: List<Bitmap>, post: List<Bitmap>, configuration: BallValidatorConfiguration, started: Long
    ): BallStateValidationResult {
        val analyzer = LumaBallStateAnalyzer(configuration)
        return analyzer.validateObservations(
            pre.map { analyzer.detect(it.toLumaFrame()) },
            post.map { analyzer.detect(it.toLumaFrame()) },
            elapsedSeconds(started), GolfBallDetectorBackend.LEGACY_BRIGHT_BLOB
        )
    }

    @Synchronized private fun detector(configuration: BallValidatorConfiguration): OnnxGolfBallDetector {
        val key = configuration.minimumDetectionConfidence to configuration.nmsIouThreshold
        if (detectorKey != key) {
            onnxDetector?.close()
            onnxDetector = null
            detectorKey = key
        }
        return onnxDetector ?: OnnxGolfBallDetector(
            AssetGolfBallModelLoader(context.applicationContext), key.first, key.second
        ).also { onnxDetector = it }
    }

    private fun decodeBitmap(
        retriever: MediaMetadataRetriever,
        timestampSeconds: Double,
        analysisWidth: Int,
        sourceWidth: Int,
        sourceHeight: Int,
        rotation: Float
    ): Bitmap? {
        val outputWidth = minOf(sourceWidth, analysisWidth)
        val outputHeight = max(1, (sourceHeight * outputWidth.toDouble() / sourceWidth).roundToInt())
        val timeUs = (timestampSeconds * 1_000_000.0).roundToLong()
        val source = (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            retriever.getScaledFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST, outputWidth, outputHeight)
        } else retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST)) ?: return null
        val oriented = if (rotation == 0f) source else Bitmap.createBitmap(
            source, 0, 0, source.width, source.height,
            Matrix().apply { postRotate(rotation) }, true
        ).also { if (it !== source) source.recycle() }
        val finalWidth = minOf(oriented.width, analysisWidth)
        val finalHeight = max(1, (oriented.height * finalWidth.toDouble() / oriented.width).roundToInt())
        return if (oriented.width == finalWidth && oriented.height == finalHeight) oriented
        else Bitmap.createScaledBitmap(oriented, finalWidth, finalHeight, true).also { oriented.recycle() }
    }

    private fun Bitmap.toLumaFrame(): LumaFrame {
        val argb = IntArray(width * height)
        getPixels(argb, 0, width, 0, 0, width, height)
        return LumaFrame(0.0, width, height, ByteArray(argb.size).also { luma ->
            argb.forEachIndexed { index, color ->
                val red = color shr 16 and 0xff
                val green = color shr 8 and 0xff
                val blue = color and 0xff
                luma[index] = ((77 * red + 150 * green + 29 * blue) shr 8).toByte()
            }
        })
    }

    private fun recycle(bitmaps: List<Bitmap>) = bitmaps.forEach { if (!it.isRecycled) it.recycle() }
    private fun elapsedSeconds(started: Long) = (System.nanoTime() - started) / 1_000_000_000.0
    private fun elapsedMilliseconds(started: Long) = (System.nanoTime() - started) / 1_000_000.0

    @Synchronized override fun close() {
        onnxDetector?.close()
        onnxDetector = null
    }
}
