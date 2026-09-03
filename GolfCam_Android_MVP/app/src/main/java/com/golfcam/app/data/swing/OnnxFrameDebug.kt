package com.golfcam.app.data.swing

import com.golfcam.app.domain.LocalVideo

data class OnnxFrameDebugReport(
    val timestampSeconds: Double,
    val ignoreRoi: Boolean,
    val sourceWidth: Int,
    val sourceHeight: Int,
    val searchRoiPixels: PixelRoi,
    val transform: YoloLetterboxTransform,
    val tensorShape: LongArray,
    val tensorMinimum: Float,
    val tensorMaximum: Float,
    val tensorMean: Double,
    val outputShape: LongArray,
    val maximumRawConfidence: Float,
    val topRawPredictions: List<YoloRawPrediction>,
    val topThresholdPredictions: List<YoloRawPrediction>,
    val boxesBeforeNms: Int,
    val boxesAfterNms: Int,
    val fullFrameDetections: List<GolfBallDetection>,
    val insideRoiDetections: List<GolfBallDetection>,
    val retainedDetections: List<GolfBallDetection>,
    val selectedDetection: GolfBallDetection?,
    val model: GolfBallModelMetadata,
    val timing: GolfBallFrameTiming,
    val savedFrameDirectory: String
)

interface OnnxFrameDebugger {
    suspend fun debugOnnxFrame(
        video: LocalVideo,
        timestampSeconds: Double,
        configuration: BallValidatorConfiguration,
        ignoreRoi: Boolean
    ): OnnxFrameDebugReport
}
