package com.golfcam.app.data.swing

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import java.nio.FloatBuffer
import java.security.MessageDigest

class GolfBallModelException(message: String, cause: Throwable? = null) : Exception(message, cause)

fun requireGolfBallModelBytes(bytes: ByteArray?): ByteArray =
    bytes?.takeIf { it.isNotEmpty() }
        ?: throw GolfBallModelException("Golf ball ONNX model is missing or empty")

fun sha256Hex(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256")
    .digest(bytes).joinToString("") { "%02x".format(it) }

interface GolfBallDetector {
    suspend fun detect(frame: Bitmap, roi: NormalizedRoi?): List<GolfBallDetection>
}

interface GolfBallModelLoader { fun load(): ByteArray }

data class GolfBallModelMetadata(
    val assetBytes: Int,
    val sha256: String,
    val inputName: String,
    val inputType: String,
    val inputShape: LongArray,
    val outputName: String,
    val outputType: String,
    val outputShape: LongArray
)

data class OnnxFrameDebugInference(
    val preparedInput: YoloInput,
    val outputShape: LongArray,
    val decode: YoloDecodeDiagnostics,
    val allDetections: List<GolfBallDetection>,
    val roiDetections: List<GolfBallDetection>,
    val timing: GolfBallFrameTiming,
    val model: GolfBallModelMetadata
)

class AssetGolfBallModelLoader(private val context: Context) : GolfBallModelLoader {
    override fun load(): ByteArray = try {
        requireGolfBallModelBytes(context.assets.open("golfball_v1.onnx").use { it.readBytes() })
    } catch (error: GolfBallModelException) {
        throw error
    } catch (error: Exception) {
        throw GolfBallModelException("Golf ball ONNX model is missing or unreadable", error)
    }
}

class OnnxGolfBallDetector(
    private val modelLoader: GolfBallModelLoader,
    private val minimumConfidence: Float,
    private val nmsIouThreshold: Float
) : GolfBallDetector, AutoCloseable {
    private val environment: OrtEnvironment = OrtEnvironment.getEnvironment()
    private val session: OrtSession
    private val inputName: String
    val modelMetadata: GolfBallModelMetadata
    @Volatile var lastTiming: GolfBallFrameTiming? = null
        private set

    init {
        try {
            val modelBytes = modelLoader.load()
            session = OrtSession.SessionOptions().use {
                environment.createSession(modelBytes, it)
            }
            inputName = session.inputNames.singleOrNull()
                ?: throw GolfBallModelException("Golf ball model must have exactly one input")
            val inputInfo = session.inputInfo.getValue(inputName).info as? TensorInfo
                ?: throw GolfBallModelException("Golf ball model input is not a tensor")
            val inputShape = inputInfo.shape
            if (!inputShape.contentEquals(longArrayOf(1, 3, 640, 640))) {
                throw GolfBallModelException(
                    "Golf ball model input must be [1,3,640,640], got ${inputShape.contentToString()}"
                )
            }
            val outputEntry = session.outputInfo.entries.singleOrNull()
                ?: throw GolfBallModelException("Golf ball model must have exactly one output")
            val outputInfo = outputEntry.value.info as? TensorInfo
                ?: throw GolfBallModelException("Golf ball model output is not a tensor")
            val outputShape = outputInfo.shape
                ?: throw GolfBallModelException("Golf ball model must have exactly one output")
            if (!outputShape.contentEquals(longArrayOf(1, 5, 8400))) {
                throw GolfBallModelException(
                    "Golf ball model output must be [1,5,8400], got ${outputShape.contentToString()}"
                )
            }
            modelMetadata = GolfBallModelMetadata(
                modelBytes.size,
                sha256Hex(modelBytes),
                inputName, inputInfo.type.toString(), inputShape,
                outputEntry.key, outputInfo.type.toString(), outputShape
            )
            Log.d(
                "GolfCamBallDetector",
                "modelBytes=${modelMetadata.assetBytes} sha256=${modelMetadata.sha256} " +
                    "input=${modelMetadata.inputName}/${modelMetadata.inputType}/" +
                    modelMetadata.inputShape.contentToString() + " output=${modelMetadata.outputName}/" +
                    modelMetadata.outputType + "/" + modelMetadata.outputShape.contentToString()
            )
        } catch (error: GolfBallModelException) {
            throw error
        } catch (error: Exception) {
            throw GolfBallModelException("Unable to initialize golf ball ONNX model", error)
        }
    }

    override suspend fun detect(frame: Bitmap, roi: NormalizedRoi?): List<GolfBallDetection> {
        val inference = debugInference(frame, roi)
        val timing = inference.timing
        return inference.roiDetections.map {
            it.copy(
                preprocessMilliseconds = timing.preprocessMilliseconds,
                inferenceMilliseconds = timing.inferenceMilliseconds,
                postprocessMilliseconds = timing.postprocessMilliseconds,
                totalMilliseconds = timing.totalMilliseconds
            )
        }
    }

    suspend fun debugInference(frame: Bitmap, roi: NormalizedRoi?): OnnxFrameDebugInference {
        val totalStart = System.nanoTime()
        val preprocessStart = totalStart
        val pixels = IntArray(frame.width * frame.height)
        frame.getPixels(pixels, 0, frame.width, 0, 0, frame.width, frame.height)
        val prepared = preprocessGolfBallOnnxFullFrame(
            ArgbImage(frame.width, frame.height, pixels), roi
        )
        val preprocessMs = elapsedMilliseconds(preprocessStart)
        val inferenceStart = System.nanoTime()
        val raw: FloatArray
        OnnxTensor.createTensor(
            environment,
            FloatBuffer.wrap(prepared.tensor),
            prepared.shape
        ).use { tensor ->
            session.run(mapOf(inputName to tensor)).use { results ->
                @Suppress("UNCHECKED_CAST")
                val batch = results[0].value as? Array<Array<FloatArray>>
                    ?: throw GolfBallModelException("Golf ball model returned an unsupported tensor value")
                if (batch.size != 1 || batch[0].size != 5 || batch[0].any { it.size != 8400 }) {
                    throw GolfBallModelException("Golf ball model returned an invalid output tensor")
                }
                raw = FloatArray(5 * 8400)
                batch[0].forEachIndexed { channel, values ->
                    values.copyInto(raw, channel * 8400)
                }
            }
        }
        val inferenceMs = elapsedMilliseconds(inferenceStart)
        val postStart = System.nanoTime()
        val decoded = try {
            inspectGolfBallYoloOutput(
                raw, longArrayOf(1, 5, 8400), prepared.transform,
                minimumConfidence, nmsIouThreshold
            )
        } catch (error: IllegalArgumentException) {
            throw GolfBallModelException("Golf ball model output could not be decoded", error)
        }
        val postMs = elapsedMilliseconds(postStart)
        val roiStart = System.nanoTime()
        val roiDetections = filterGolfBallDetectionsByCenter(decoded.detections, roi)
        val roiMs = elapsedMilliseconds(roiStart)
        val totalMs = elapsedMilliseconds(totalStart)
        val timing = GolfBallFrameTiming(preprocessMs, inferenceMs, postMs, totalMs, roiMs)
        lastTiming = timing
        return OnnxFrameDebugInference(
            prepared, longArrayOf(1, 5, 8400), decoded,
            decoded.detections, roiDetections, timing, modelMetadata
        )
    }

    override fun close() {
        session.close()
    }

    private fun elapsedMilliseconds(start: Long) = (System.nanoTime() - start) / 1_000_000.0
}
