package com.golfcam.app.data.swing

import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ColorSpace
import android.media.MediaMetadataRetriever
import android.os.Build
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.time.Instant
import kotlin.math.abs
import kotlin.math.roundToLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

fun createSwingVerifierEngine(context: Context): SwingVerifierEngine? = if ("swing_verifier_v2.onnx" in context.assets.list("").orEmpty()) AndroidSwingVerifierV2(context) else null

internal fun decodeVerifierJpeg(bytes: ByteArray): Bitmap = requireNotNull(BitmapFactory.decodeByteArray(
    bytes, 0, bytes.size, BitmapFactory.Options().apply {
        inPreferredConfig = Bitmap.Config.ARGB_8888
        inPreferredColorSpace = ColorSpace.get(ColorSpace.Named.SRGB)
        inScaled = false
    })) { "Frame RGB decode failed" }

internal fun Bitmap.verifierImage(): ArgbImage {
    val pixels = IntArray(width * height)
    getPixels(pixels, 0, width, 0, 0, width, height)
    return ArgbImage(width, height, pixels)
}

internal class VerifierOrt(context: Context) : AutoCloseable {
    private val environment = OrtEnvironment.getEnvironment()
    private val session: OrtSession
    init {
        val bytes = context.assets.open("swing_verifier_v2.onnx").use { it.readBytes() }
        check(sha256Hex(bytes) == SwingVerifierV2.SHA) { "Swing Verifier v2 asset SHA-256 mismatch" }
        session = OrtSession.SessionOptions().use { options ->
            options.setIntraOpNumThreads(1)
            options.setInterOpNumThreads(1)
            environment.createSession(bytes, options)
        }
        try {
            check(session.inputNames == setOf("frames") && session.outputNames == setOf("swing_logit")) { "Wrong ONNX names" }
            val input = session.inputInfo.getValue("frames").info as? TensorInfo
            val output = session.outputInfo.getValue("swing_logit").info as? TensorInfo
            check(input?.type == OnnxJavaType.FLOAT && input.shape.contentEquals(SwingVerifierV2.shape)) { "Wrong frames contract" }
            check(output?.type == OnnxJavaType.FLOAT && output.shape.contentEquals(longArrayOf(1))) { "Wrong swing_logit contract" }
        } catch (error: Exception) { session.close(); throw error }
    }
    fun logit(values: FloatArray): Double {
        require(values.size == 10 * 3 * 160 * 160 && values.all { it.isFinite() }) { "Wrong candidate tensor" }
        return OnnxTensor.createTensor(environment, FloatBuffer.wrap(values), SwingVerifierV2.shape).use { input ->
            session.run(mapOf("frames" to input)).use { result ->
                val output = result[0].value as? FloatArray ?: error("Wrong runtime output type")
                check(output.size == 1 && output[0].isFinite()) { "Wrong runtime output" }
                output[0].toDouble()
            }
        }
    }
    override fun close() = session.close()
}

class AndroidSwingVerifierV2(context: Context) : SwingVerifierEngine {
    private val context = context.applicationContext
    private val parityMutex = Mutex()
    private var parity: String? = null
    override suspend fun validateFixtures(): String = parityMutex.withLock {
        withContext(Dispatchers.Default) {
            val report = runVerifierFixtures(context)
            val output = File(context.filesDir, "debug/swing-verifier-v2-parity.json")
            output.parentFile?.mkdirs()
            output.writeText(report.toString(2))
            (if (report.getBoolean("passed")) "PASS" else "FAIL: ${report.optString("error", "fixture mismatch; see parity report")}").also { parity = it }
        }
    }
    override suspend fun verify(item: SwingLabReviewItem): VerifierInference = withContext(Dispatchers.Default) {
        val status = parity ?: validateFixtures()
        if (status != "PASS") return@withContext VerifierInference(error = "Fixture parity not validated: $status", parityStatus = status)
        val total = System.nanoTime()
        var extraction = 0.0
        var preprocessing = 0.0
        var inference = 0.0
        var postprocessing = 0.0
        fun timing() = VerifierTiming(extraction, preprocessing, inference, postprocessing, msSince(total))
        try {
            val source = File(item.facePath) // Deliberately never accesses dtlPath.
            check(source.isFile && source.canRead()) { "Face-On source missing" }
            val values = FloatArray(768000)
            val retriever = MediaMetadataRetriever()
            try {
                var started = System.nanoTime()
                retriever.setDataSource(source.absolutePath)
                val duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toDoubleOrNull()?.div(1000)
                    ?: error("Source duration missing")
                check(abs(duration - item.sourceDurationSeconds) < .1) { "Source duration changed since candidate analysis" }
                val rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toFloatOrNull() ?: 0f
                extraction += msSince(started)
                // The dataset exporter uses the analysis track's microsecond duration, not rounded metadata ms.
                swingVerifierV2Times(item.candidate.startSeconds, item.candidate.endSeconds, item.sourceDurationSeconds).forEachIndexed { index, seconds ->
                    started = System.nanoTime()
                    val raw = retriever.getFrameAtTime((seconds * 1_000_000).roundToLong(), MediaMetadataRetriever.OPTION_CLOSEST)
                        ?: error("Frame extraction failed at $seconds")
                    extraction += msSince(started)
                    started = System.nanoTime()
                    try {
                        val prepared = prepareSwingVerifierExportFrame(raw, rotation)
                        val encoded = try { ByteArrayOutputStream().use { stream ->
                            check(prepared.compress(Bitmap.CompressFormat.JPEG, 88, stream)) { "JPEG encoding failed" }
                            stream.toByteArray()
                        } } finally { if (prepared !== raw) prepared.recycle() }
                        val decoded = decodeVerifierJpeg(encoded)
                        try { verifierPreprocessFrame(decoded.verifierImage()).copyInto(values, index * 76800) }
                        finally { decoded.recycle() }
                    } finally { raw.recycle() }
                    preprocessing += msSince(started)
                }
            } finally { retriever.release() }
            val start = System.nanoTime()
            val logit = VerifierOrt(context).use { it.logit(values) }
            inference = msSince(start) // Includes session creation and model contract/hash checks.
            val post = System.nanoTime()
            val p = SwingVerifierV2.probability(logit)
            postprocessing = msSince(post)
            VerifierInference(p, timing = timing(), parityStatus = status)
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) { VerifierInference(error = "VERIFIER_ERROR: ${error.message}", timing = timing(), parityStatus = status) }
    }
}

private fun msSince(start: Long) = (System.nanoTime() - start) / 1_000_000.0
private fun floatBytes(values: FloatArray): ByteArray = ByteBuffer.allocate(values.size * 4)
    .order(ByteOrder.LITTLE_ENDIAN).also { it.asFloatBuffer().put(values) }.array()

/** Original JPEG end-to-end check plus lossless decoded-RGB oracle to isolate JPEG differences. */
fun runVerifierFixtures(context: Context): JSONObject {
    val rows = JSONArray()
    val report = JSONObject().put("modelSha256", SwingVerifierV2.SHA)
        .put("preprocessingVersion", SwingVerifierV2.PREPROCESSING).put("samplingVersion", SwingVerifierV2.SAMPLING)
        .put("timestamp", Instant.now().toString()).put("device", "${Build.MANUFACTURER} ${Build.MODEL}")
        .put("sdk", Build.VERSION.SDK_INT).put("evidence", "RETROSPECTIVE_FIXTURES_ONLY")
        .put("fixtures", rows).put("passed", false)
    try {
        val refs = JSONObject(context.assets.open("verifier_v2_fixtures/references.json").bufferedReader().use { it.readText() }).getJSONArray("fixtures")
        VerifierOrt(context).use { engine ->
            for (i in 0 until refs.length()) {
                val ref = refs.getJSONObject(i)
                val id = ref.getString("candidateId")
                val row = JSONObject().put("candidateId", id).put("humanLabel", ref.getString("humanLabel"))
                rows.put(row)
                val failures = mutableListOf<String>()
                val prefix = "verifier_v2_fixtures/$id/"
                // AAPT expands .gz source assets and removes the suffix in the APK.
                val expectedBytes = context.assets.open(prefix + "tensor.f32").use { it.readBytes() }
                check(sha256Hex(expectedBytes) == ref.getString("tensorSha256")) { "Reference tensor checksum mismatch" }
                val expected = FloatArray(expectedBytes.size / 4)
                ByteBuffer.wrap(expectedBytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(expected)
                val actual = FloatArray(768000)
                val oracle = FloatArray(768000)
                val geometryRows = JSONArray()
                val times = inclusiveSwingVerifierTimes(ref.getDouble("paddedStart"), ref.getDouble("paddedEnd"), 10)
                if (times.indices.any { abs(times[it] - ref.getJSONArray("timestamps").getDouble(it)) > 1e-12 }) failures += "timestamps"
                row.put("timestamps", JSONArray(times))
                for (frame in 0..9) {
                    val name = "frame_${frame.toString().padStart(3, '0')}"
                    val bitmap = decodeVerifierJpeg(context.assets.open(prefix + "$name.jpg").use { it.readBytes() })
                    val g = verifierGeometry(bitmap.width, bitmap.height)
                    val geometry = JSONObject().put("decodedWidth", g.decodedWidth).put("decodedHeight", g.decodedHeight)
                        .put("resizedWidth", g.resizedWidth).put("resizedHeight", g.resizedHeight).put("cropLeft", g.cropLeft).put("cropTop", g.cropTop)
                    geometryRows.put(geometry)
                    val refG = ref.getJSONArray("geometries").getJSONObject(frame)
                    if (geometry.keys().asSequence().any { geometry.getInt(it) != refG.getInt(it) }) failures += "frame $frame geometry"
                    try { verifierPreprocessFrame(bitmap.verifierImage()).copyInto(actual, frame * 76800) } finally { bitmap.recycle() }
                    val rgb = context.assets.open(prefix + "$name.rgb").use { it.readBytes() }
                    val pixels = IntArray(g.decodedWidth * g.decodedHeight) { pixel ->
                        0xff000000.toInt() or ((rgb[pixel*3].toInt() and 255) shl 16) or
                            ((rgb[pixel*3+1].toInt() and 255) shl 8) or (rgb[pixel*3+2].toInt() and 255)
                    }
                    verifierPreprocessFrame(ArgbImage(g.decodedWidth, g.decodedHeight, pixels)).copyInto(oracle, frame * 76800)
                }
                val oracleError = oracle.indices.maxOf { abs(oracle[it] - expected[it]).toDouble() }
                val tensorError = actual.indices.maxOf { abs(actual[it] - expected[it]).toDouble() }
                val meanError = actual.indices.sumOf { abs(actual[it] - expected[it]).toDouble() } / actual.size
                val selected = JSONArray()
                val referenceSelected = ref.getJSONArray("selected")
                for (s in 0 until referenceSelected.length()) {
                    val value = referenceSelected.getJSONObject(s)
                    val index = value.getInt("index")
                    selected.put(JSONObject().put("index", index).put("expected", value.getDouble("value")).put("actual", actual[index].toDouble()))
                }
                val p = SwingVerifierV2.probability(engine.logit(actual))
                val probabilityError = abs(p - ref.getDouble("swingProbability"))
                val oracleProbability = SwingVerifierV2.probability(engine.logit(oracle))
                if (oracleError > 1e-6) failures += "lossless RGB preprocessing"
                // JPEG decoders can differ by a few uint8 levels; end-to-end tolerance remains strict.
                if (tensorError > .06 || meanError > .006) failures += "JPEG tensor"
                if (probabilityError > 1e-3 || abs(oracleProbability - ref.getDouble("swingProbability")) > 1e-3) failures += "ONNX probability"
                row.put("decodedAndResizedGeometry", geometryRows).put("tensorShape", JSONArray(listOf(1,10,3,160,160)))
                    .put("tensorMin", actual.min().toDouble()).put("tensorMax", actual.max().toDouble()).put("tensorMean", actual.map { it.toDouble() }.average())
                    .put("selectedValues", selected).put("tensorSha256", sha256Hex(floatBytes(actual)))
                    .put("oracleTensorSha256", sha256Hex(floatBytes(oracle))).put("referenceTensorSha256", ref.getString("tensorSha256"))
                    .put("oracleMaxError", oracleError).put("jpegTensorMaxError", tensorError).put("jpegTensorMeanError", meanError)
                    .put("pythonProbability", ref.getDouble("swingProbability")).put("androidProbability", p)
                    .put("absoluteProbabilityDifference", probabilityError).put("oracleProbability", oracleProbability)
                    .put("failures", JSONArray(failures)).put("passed", failures.isEmpty())
            }
        }
        report.put("passed", rows.length() >= 4 && (0 until rows.length()).all { rows.getJSONObject(it).getBoolean("passed") })
    } catch (error: Exception) { report.put("error", "${error.javaClass.simpleName}: ${error.message}") }
    return report
}
