package com.golfcam.app.data.swing

import com.golfcam.app.domain.SwingCandidate
import com.golfcam.app.domain.SwingDetectionEngine
import com.golfcam.app.domain.SwingDetectionResult
import com.golfcam.app.data.golfCamMoshi
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.Instant
import java.util.zip.GZIPInputStream
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class SwingVerifierV2Test {
    private val deployed = "2026-09-05T10:00:00Z"
    private val generated = "2026-09-05T11:00:00Z"
    private val inferred = "2026-09-05T11:01:00Z"
    private val labeled = "2026-09-05T11:02:00Z"
    private fun item(index: Int = 0, label: SwingLabDeveloperLabel? = null) = SwingLabReviewItem(
        "capture", Instant.parse(generated).toEpochMilli(), index, SwingCandidate(2.0,4.0,3.0,.8),
        "identity", "/face.mp4", "/never-read-dtl.mp4", null, null,
        SWING_LAB_DETECTOR_VERSION, SWING_LAB_DETECTOR_CONFIGURATION, 10.0, label = label,
        analysisTimestamp = generated, firstLabeledAt = if (label != null) labeled else null)
    private fun prediction(item: SwingLabReviewItem, p: Double) = SwingVerifierPrediction(
        stableSwingVerifierCandidateId(item), item.captureId, probability = p,
        predictedClass = SwingVerifierV2.predicted(p), inferenceTimestamp = inferred,
        candidateGeneratedAt = generated, deploymentTimestamp = deployed, cohort = "PROSPECTIVE",
        labelExistedAtInference = false, timing = VerifierTiming(), parityStatus = "PASS")

    @Test fun modelShaIsExact() {
        org.junit.Assume.assumeTrue("Frozen swing weights withheld", File("src/debug/assets/swing_verifier_v2.onnx").exists())
        assertEquals(SwingVerifierV2.SHA, sha256Hex(File("src/debug/assets/swing_verifier_v2.onnx").readBytes()))
    }
    @Test fun timestampsMatchTrainingAndClampBoundaries() {
        val times = swingVerifierV2Times(2.0, 4.0, 10.0)
        assertEquals(10, times.size)
        assertEquals(1.7, times.first(), 0.0)
        assertEquals(4.5, times.last(), 1e-12)
        assertEquals(inclusiveSwingVerifierTimes(1.7,4.5,10), times)
        assertEquals(0.0, swingVerifierV2Times(.1,9.9,10.0).first(), 0.0)
        assertEquals(10.0, swingVerifierV2Times(.1,9.9,10.0).last(), 0.0)
        assertTrue(times.zipWithNext().all { it.second > it.first })
    }
    @Test fun geometryUsesTruncationAndTiesToEven() {
        assertEquals(VerifierGeometry(221,193,201,176,20,8), verifierGeometry(221,193))
        assertEquals(VerifierGeometry(223,193,203,176,22,8), verifierGeometry(223,193))
        assertEquals(VerifierGeometry(193,221,176,201,8,20), verifierGeometry(193,221))
    }
    @Test fun rgbNormalizationAndChwLayout() {
        val red = verifierPreprocessFrame(ArgbImage(200,200,IntArray(40000) { 0xffff0000.toInt() }))
        assertEquals(76800, red.size)
        assertEquals((1f-.485f)/.229f, red[0], 1e-6f)
        assertEquals(-.456f/.224f, red[25600], 1e-6f)
        assertEquals(-.406f/.225f, red[51200], 1e-6f)
        assertArrayEquals(longArrayOf(1,10,3,160,160), SwingVerifierV2.shape)
    }
    @Test fun sigmoidOnceAndThresholdFixed() {
        assertEquals(.5, SwingVerifierV2.probability(0.0), 0.0)
        assertEquals("SWING", SwingVerifierV2.predicted(.5))
        assertEquals("NOT_SWING", SwingVerifierV2.predicted(.49999))
        assertEquals(0.0, SwingVerifierV2.probability(-1000.0), 0.0)
        assertEquals(1.0, SwingVerifierV2.probability(1000.0), 0.0)
    }
    @Test fun cacheIndependentOfHumanLabelButSensitiveToVersions() {
        val sample = item()
        val id = stableSwingVerifierCandidateId(sample)
        assertEquals(id, stableSwingVerifierCandidateId(sample.copy(label = SwingLabDeveloperLabel.NOT_A_SWING)))
        assertNotEquals(SwingVerifierV2.key(id), SwingVerifierV2.key(id, sha = "other"))
        assertNotEquals(SwingVerifierV2.key(id), SwingVerifierV2.key(id, preprocessing = "other"))
        assertNotEquals(SwingVerifierV2.key(id), SwingVerifierV2.key(id, sampling = "other"))
    }
    @Test fun prospectiveRequiresNewCaptureAndGenerationBeforeFirstLabel() {
        assertEquals("PROSPECTIVE", verifierCohort(item(), deployed))
        assertEquals("RETROSPECTIVE", verifierCohort(item().copy(capturedAtMillis = 1), deployed))
        assertEquals("RETROSPECTIVE", verifierCohort(item().copy(analysisTimestamp = deployed), deployed))
        assertEquals("RETROSPECTIVE", verifierCohort(item(label = SwingLabDeveloperLabel.REAL_SWING), deployed))
    }
    @Test fun confusionMatrixAndChronologyExclusions() {
        val items = listOf(item(0,SwingLabDeveloperLabel.REAL_SWING), item(1,SwingLabDeveloperLabel.PRACTICE_SWING),
            item(2,SwingLabDeveloperLabel.NOT_A_SWING), item(3,SwingLabDeveloperLabel.NOT_A_SWING),
            item(4,SwingLabDeveloperLabel.PARTIAL_SWING), item(5,SwingLabDeveloperLabel.BAD_DETECTION))
        val predictions = items.mapIndexed { i, sample -> prediction(sample, if (i%2==0) .9 else .1) }
        val report = evaluatePersistedVerifier(items,predictions,"PROSPECTIVE")
        assertEquals(4,report.eligibleCandidates)
        assertEquals(listOf(1,1,1,1),listOf(report.tp,report.tn,report.fp,report.fn))
        assertEquals(.5,report.accuracy,0.0)
        assertEquals(2,report.errors.size)
        assertEquals(0,evaluatePersistedVerifier(items,predictions.map { it.copy(inferenceTimestamp=labeled) },"PROSPECTIVE").eligibleCandidates)
        assertEquals(0,evaluatePersistedVerifier(items,predictions.map { it.copy(error="decode failed",predictedClass="VERIFIER_ERROR",probability=null) },"PROSPECTIVE").eligibleCandidates)
        assertEquals(0,evaluatePersistedVerifier(items,predictions.map { it.copy(labelExistedAtInference=true) },"PROSPECTIVE").eligibleCandidates)
    }
    @Test fun allPythonOracleTensorsMatchIncludingFrameOrder() {
        val root = File("src/debug/assets/verifier_v2_fixtures")
        @Suppress("UNCHECKED_CAST")
        org.junit.Assume.assumeTrue("Recoverable image fixtures withheld", root.exists())
        val refs = golfCamMoshi.adapter(Map::class.java).fromJson(File(root,"references.json").readText())!!["fixtures"] as List<Map<String,Any>>
        for (ref in refs) {
            val directory = File(root,ref["candidateId"] as String)
            val expectedBytes = GZIPInputStream(File(directory,"tensor.f32.gz").inputStream()).use { it.readBytes() }
            val actual = FloatArray(768000)
            @Suppress("UNCHECKED_CAST")
            val geometries = ref["geometries"] as List<Map<String,Double>>
            for (index in 0..9) {
                val rgb = GZIPInputStream(File(directory,"frame_${index.toString().padStart(3,'0')}.rgb.gz").inputStream()).use { it.readBytes() }
                val width=geometries[index].getValue("decodedWidth").toInt()
                val height=geometries[index].getValue("decodedHeight").toInt()
                val pixels=IntArray(width*height) { p -> 0xff000000.toInt() or ((rgb[p*3].toInt() and 255) shl 16) or ((rgb[p*3+1].toInt() and 255) shl 8) or (rgb[p*3+2].toInt() and 255) }
                verifierPreprocessFrame(ArgbImage(width,height,pixels)).copyInto(actual,index*76800)
            }
            val actualBytes=ByteBuffer.allocate(actual.size*4).order(ByteOrder.LITTLE_ENDIAN).also { it.asFloatBuffer().put(actual) }.array()
            assertEquals(ref["candidateId"].toString(), sha256Hex(expectedBytes), sha256Hex(actualBytes))
        }
    }
    @Test fun historicalPredictionSurvivesLabelChangesAndReload() = runTest {
        val sample = item()
        val analysis = SwingLabCachedAnalysis(sample.captureId,sample.capturedAtMillis,sample.faceVideoIdentity,null,
            sample.facePath,null,null,null,sample.detectorVersion,sample.detectorConfiguration,10.0,
            listOf(sample.candidate),generated,1.0,"test",10)
        val store = InMemorySwingLabBatchStore(SwingLabBatchDataset(analyses=listOf(analysis),verifierDeploymentTimestamp=deployed))
        var calls=0
        var now=inferred
        val engine=object:SwingVerifierEngine {
            override suspend fun verify(item:SwingLabReviewItem):VerifierInference { calls++; return VerifierInference(.9,parityStatus="PASS") }
            override suspend fun validateFixtures()="PASS"
        }
        val controller=SwingDetectionLabController(SwingLabVideoImporter { error("unused") },
            object:SwingDetectionEngine { override suspend fun analyze(video:com.golfcam.app.domain.LocalVideo):SwingDetectionResult = error("unused") },
            object:SwingLabLabelStore { override suspend fun save(record:SwingLabLabelRecord) {} },
            batchStore=store, now={now},swingVerifier=engine)
        controller.startReview(false)
        controller.verifyCurrentReviewItem()
        val frozen=store.load().verifierPredictions.single()
        now=labeled
        controller.labelCurrentReviewItem(SwingLabDeveloperLabel.REAL_SWING)
        controller.startReview(false)
        controller.verifyCurrentReviewItem()
        now="2026-09-05T12:00:00Z"
        controller.labelCurrentReviewItem(SwingLabDeveloperLabel.PRACTICE_SWING)
        assertEquals(1,calls)
        assertEquals(frozen,store.load().verifierPredictions.single())
        assertEquals(labeled,store.load().decisions.single().firstLabeledAt)
        val adapter = golfCamMoshi.adapter(SwingLabBatchDataset::class.java)
        val reloaded = adapter.fromJson(adapter.toJson(store.load()))!!
        assertEquals(frozen, reloaded.verifierPredictions.single())
        assertEquals(labeled, reloaded.decisions.single().firstLabeledAt)
    }

    @Test fun oldLabelsRetainOriginalTimeDuringMigration() {
        val decision = SwingLabReviewDecision("capture","face",0,1.0,2.0,1.5,.5,"REAL_SWING","v1","config",deployed)
        val adapter = golfCamMoshi.adapter(SwingLabReviewDecision::class.java)
        val mapAdapter = golfCamMoshi.adapter(Map::class.java)
        val fields = mapAdapter.fromJson(adapter.toJson(decision))!!.toMutableMap()
        fields.remove("firstLabeledAt")
        assertEquals(deployed, adapter.fromJson(mapAdapter.toJson(fields))!!.firstLabeledAt)
    }
}
