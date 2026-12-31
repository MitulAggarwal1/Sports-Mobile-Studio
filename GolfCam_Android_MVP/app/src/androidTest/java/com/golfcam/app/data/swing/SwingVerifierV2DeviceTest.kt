package com.golfcam.app.data.swing

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import kotlinx.coroutines.runBlocking

@RunWith(AndroidJUnit4::class)
class SwingVerifierV2DeviceTest {
    @Test fun knownCandidatePreprocessingAndOnnxParity() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        org.junit.Assume.assumeTrue("Frozen device weights and fixtures required",
            context.assets.list("").orEmpty().toSet().containsAll(listOf("swing_verifier_v2.onnx", "verifier_v2_fixtures")))
        assertEquals(SwingVerifierV2.SHA, sha256Hex(context.assets.open("swing_verifier_v2.onnx").use { it.readBytes() }))
        val engine = AndroidSwingVerifierV2(context)
        val status = engine.validateFixtures()
        val report = File(context.filesDir, "debug/swing-verifier-v2-parity.json").readText()
        assertTrue(report, status == "PASS")
        val missing = SwingLabReviewItem("missing", 1L, 0,
            com.golfcam.app.domain.SwingCandidate(1.0,2.0,1.5,.5), "missing",
            "/missing-face.mp4", "/must-not-fallback-to-dtl.mp4", null, null,
            "test", "test", 3.0)
        val result = engine.verify(missing)
        assertNull(result.probability)
        assertTrue(result.error.orEmpty().contains("VERIFIER_ERROR"))
    }
}
