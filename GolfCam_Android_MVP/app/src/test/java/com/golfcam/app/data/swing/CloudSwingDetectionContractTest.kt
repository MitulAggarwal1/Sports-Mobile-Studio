package com.golfcam.app.data.swing

import com.golfcam.app.data.golfCamMoshi
import com.golfcam.app.domain.LocalVideo
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class CloudSwingDetectionContractTest {
    @Test
    fun completedCloudResponseParsesAndMapsToDomainModel() = runTest {
        val json = """
            {
              "jobId": "job-123",
              "status": "completed",
              "result": {
                "candidates": [{
                  "startSeconds": 1.8,
                  "endSeconds": 4.0,
                  "peakMotionSeconds": 2.9,
                  "score": 0.72
                }],
                "sourceDurationSeconds": 9.596,
                "analysisDurationSeconds": 1.42,
                "backend": "cloud-v1",
                "framesAnalyzed": 96
              }
            }
        """.trimIndent()
        val response = checkNotNull(
            golfCamMoshi.adapter(CloudSwingAnalysisResponse::class.java).fromJson(json)
        )
        val engine = CloudSwingDetectionEngine { response }

        val result = engine.analyze(LocalVideo("capture-1", "/not/read/by/transport.mp4"))

        assertEquals("job-123", response.jobId)
        assertEquals("cloud-v1", result.backend)
        assertEquals(9.596, result.sourceDurationSeconds, 0.0)
        assertEquals(1.8, result.candidates.single().startSeconds, 0.0)
        assertEquals(4.0, result.candidates.single().endSeconds, 0.0)
    }
}
