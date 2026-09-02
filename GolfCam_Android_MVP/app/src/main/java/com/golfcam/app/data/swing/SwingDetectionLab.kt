package com.golfcam.app.data.swing

import com.golfcam.app.domain.LocalVideo
import com.golfcam.app.domain.SwingCandidate
import com.golfcam.app.domain.SwingDetectionEngine
import com.golfcam.app.domain.SwingDetectionResult
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.time.Instant
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class SwingLabVideo(
    val id: String,
    val displayName: String,
    val localPath: String,
    val byteCount: Long,
    val mimeType: String?,
    val savedCapture: SwingLabSavedCapture? = null
)

data class SwingLabSavedCapture(
    val captureId: String,
    val capturedAtMillis: Long,
    val facePath: String?,
    val dtlPath: String?,
    val faceAvailable: Boolean,
    val dtlAvailable: Boolean,
    val faceBytes: Long,
    val dtlBytes: Long,
    val faceDurationSeconds: Double? = null,
    val faceRecordingStartedAtSeconds: Double? = null,
    val dtlRecordingStartedAtSeconds: Double? = null
)

enum class SwingLabDeveloperLabel(val displayName: String) {
    REAL_SWING("Real swing"),
    PRACTICE_SWING("Practice swing"),
    NOT_A_SWING("Not a swing"),
    CONTAINS_UNDETECTED_SWING("No swing detected, but video contains a swing")
}

data class SwingLabLabelRecord(
    val videoId: String,
    val videoDisplayName: String,
    val candidateStartSeconds: Double?,
    val candidateEndSeconds: Double?,
    val peakMotionSeconds: Double?,
    val score: Double?,
    val label: String,
    val detectorVersion: String,
    val detectorConfiguration: String,
    val createdAt: String
)

fun interface SwingLabLabelStore {
    suspend fun save(record: SwingLabLabelRecord)
}

fun interface SwingLabVideoImporter {
    suspend fun import(sourceId: String): SwingLabVideo
}

data class SwingLabPreview(
    val candidateIndex: Int,
    val localPath: String,
    val startSeconds: Double,
    val endSeconds: Double
)

data class SwingDetectionLabState(
    val savedCaptures: List<SwingLabSavedCapture> = emptyList(),
    val pickerOpen: Boolean = false,
    val importing: Boolean = false,
    val selectedVideo: SwingLabVideo? = null,
    val running: Boolean = false,
    val result: SwingDetectionResult? = null,
    val error: String? = null,
    val labels: Map<Int, SwingLabDeveloperLabel> = emptyMap(),
    val containsUndetectedSwing: Boolean = false,
    val preview: SwingLabPreview? = null
)

class SwingDetectionLabController(
    private val importer: SwingLabVideoImporter,
    private val detectionEngine: SwingDetectionEngine,
    private val labelStore: SwingLabLabelStore,
    private val now: () -> String = { Instant.now().toString() }
) {
    private val _state = MutableStateFlow(SwingDetectionLabState())
    val state = _state.asStateFlow()

    fun setSavedCaptures(captures: List<SwingLabSavedCapture>) {
        _state.update {
            it.copy(savedCaptures = captures.sortedByDescending(SwingLabSavedCapture::capturedAtMillis))
        }
    }

    fun selectSavedCapture(captureId: String) {
        val capture = _state.value.savedCaptures.firstOrNull { it.captureId == captureId } ?: return
        if (!capture.faceAvailable || capture.facePath == null) {
            _state.update {
                it.copy(
                    selectedVideo = null,
                    result = null,
                    labels = emptyMap(),
                    containsUndetectedSwing = false,
                    preview = null,
                    error = "Face-On video is missing or unreadable for this capture"
                )
            }
            return
        }
        _state.update {
            it.copy(
                selectedVideo = SwingLabVideo(
                    id = capture.captureId,
                    displayName = capture.captureId,
                    localPath = capture.facePath,
                    byteCount = capture.faceBytes,
                    mimeType = "video/mp4",
                    savedCapture = capture
                ),
                result = null,
                error = null,
                labels = emptyMap(),
                containsUndetectedSwing = false,
                preview = null
            )
        }
    }

    fun beginVideoSelection() {
        if (!_state.value.running && !_state.value.importing) {
            _state.update { it.copy(pickerOpen = true, error = null) }
        }
    }

    fun cancelVideoSelection() {
        _state.update { it.copy(pickerOpen = false) }
    }

    suspend fun acceptVideo(sourceId: String?) {
        if (sourceId == null) {
            cancelVideoSelection()
            return
        }
        _state.update { it.copy(pickerOpen = false, importing = true, error = null) }
        runCatching { importer.import(sourceId) }
            .onSuccess { video ->
                _state.update {
                    it.copy(
                        pickerOpen = false,
                        importing = false,
                        selectedVideo = video,
                        running = false,
                        result = null,
                        error = null,
                        labels = emptyMap(),
                        containsUndetectedSwing = false,
                        preview = null
                    )
                }
            }
            .onFailure { error ->
                _state.update {
                    it.copy(importing = false, error = error.message ?: "Video import failed")
                }
            }
    }

    suspend fun analyze() {
        val video = _state.value.selectedVideo ?: return
        if (_state.value.running || _state.value.importing) return
        _state.update {
            it.copy(running = true, result = null, error = null, labels = emptyMap(),
                containsUndetectedSwing = false, preview = null)
        }
        runCatching {
            detectionEngine.analyze(LocalVideo(id = video.id, path = video.localPath))
                .let { result ->
                    if (video.savedCapture?.faceRecordingStartedAtSeconds == null) result
                    else result.copy(
                        sourceRecordingStartedAtSeconds =
                            video.savedCapture.faceRecordingStartedAtSeconds
                    )
                }
        }.onSuccess { result ->
            _state.update { it.copy(running = false, result = result) }
        }.onFailure { error ->
            _state.update {
                it.copy(running = false, error = error.message ?: "Swing detection failed")
            }
        }
    }

    fun previewCandidate(candidateIndex: Int) {
        val current = _state.value
        val video = current.selectedVideo ?: return
        val result = current.result ?: return
        val candidate = result.candidates.getOrNull(candidateIndex) ?: return
        val bounds = swingLabPreviewBounds(candidate, result.sourceDurationSeconds)
        _state.update {
            it.copy(
                preview = SwingLabPreview(
                    candidateIndex,
                    video.localPath,
                    bounds.first,
                    bounds.second
                )
            )
        }
    }

    fun closePreview() {
        _state.update { it.copy(preview = null) }
    }

    suspend fun labelCandidate(candidateIndex: Int, label: SwingLabDeveloperLabel) {
        require(label != SwingLabDeveloperLabel.CONTAINS_UNDETECTED_SWING)
        val current = _state.value
        val video = current.selectedVideo ?: return
        val result = current.result ?: return
        val candidate = result.candidates.getOrNull(candidateIndex) ?: return
        runCatching { labelStore.save(labelRecord(video, result, candidate, label)) }
            .onSuccess {
                _state.update {
                    it.copy(labels = it.labels + (candidateIndex to label), error = null)
                }
            }
            .onFailure { error ->
                _state.update { it.copy(error = error.message ?: "Could not save label") }
            }
    }

    suspend fun labelUndetectedSwing() {
        val current = _state.value
        val video = current.selectedVideo ?: return
        val result = current.result ?: return
        runCatching {
            labelStore.save(
                labelRecord(
                    video,
                    result,
                    candidate = null,
                    SwingLabDeveloperLabel.CONTAINS_UNDETECTED_SWING
                )
            )
        }.onSuccess {
            _state.update { it.copy(containsUndetectedSwing = true, error = null) }
        }.onFailure { error ->
            _state.update { it.copy(error = error.message ?: "Could not save label") }
        }
    }

    fun resultJson(): String? {
        val current = _state.value
        val video = current.selectedVideo ?: return null
        val result = current.result ?: return null
        return swingLabResultJson(video, result, current.labels, current.containsUndetectedSwing)
    }

    private fun labelRecord(
        video: SwingLabVideo,
        result: SwingDetectionResult,
        candidate: SwingCandidate?,
        label: SwingLabDeveloperLabel
    ) = SwingLabLabelRecord(
        videoId = video.id,
        videoDisplayName = video.displayName,
        candidateStartSeconds = candidate?.startSeconds,
        candidateEndSeconds = candidate?.endSeconds,
        peakMotionSeconds = candidate?.peakMotionSeconds,
        score = candidate?.score,
        label = label.name,
        detectorVersion = SWING_LAB_DETECTOR_VERSION,
        detectorConfiguration = SWING_LAB_DETECTOR_CONFIGURATION,
        createdAt = now()
    )
}

fun swingLabPreviewBounds(
    candidate: SwingCandidate,
    sourceDurationSeconds: Double,
    preRollSeconds: Double = 0.5,
    postRollSeconds: Double = 0.8
): Pair<Double, Double> {
    require(sourceDurationSeconds >= 0.0)
    val start = (candidate.startSeconds - preRollSeconds).coerceAtLeast(0.0)
    val end = (candidate.endSeconds + postRollSeconds).coerceAtMost(sourceDurationSeconds)
    return start.coerceAtMost(end) to end
}

class SwingLabImportCache(private val cacheDirectory: File) {
    fun import(displayName: String, mimeType: String?, input: InputStream): SwingLabVideo {
        require(isSupportedSwingLabVideo(displayName, mimeType)) {
            "Unsupported video type. Select a locally readable video file."
        }
        cacheDirectory.mkdirs()
        val temporary = File.createTempFile("import-", ".video", cacheDirectory)
        return try {
            val digest = MessageDigest.getInstance("SHA-256")
            var byteCount = 0L
            temporary.outputStream().buffered().use { output ->
                input.use { source ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    while (true) {
                        val count = source.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                        digest.update(buffer, 0, count)
                        byteCount += count
                    }
                }
            }
            require(byteCount > 0) { "Selected video is empty" }
            val id = digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
            val extension = displayName.substringAfterLast('.', "mp4")
                .lowercase(Locale.US).takeIf { it in SUPPORTED_VIDEO_EXTENSIONS } ?: "mp4"
            val destination = File(cacheDirectory, "selected-$id.$extension")
            cacheDirectory.listFiles()?.filter { it != temporary && it != destination }
                ?.forEach(File::delete)
            if (destination.exists()) destination.delete()
            require(temporary.renameTo(destination)) { "Could not prepare selected video" }
            SwingLabVideo(id, displayName, destination.absolutePath, byteCount, mimeType)
        } catch (error: Throwable) {
            temporary.delete()
            throw error
        }
    }

    fun clear() {
        cacheDirectory.listFiles()?.forEach(File::delete)
    }
}

fun isSupportedSwingLabVideo(displayName: String, mimeType: String?): Boolean {
    if (mimeType?.startsWith("video/", ignoreCase = true) == true) return true
    return displayName.substringAfterLast('.', "").lowercase(Locale.US) in SUPPORTED_VIDEO_EXTENSIONS
}

const val SWING_LAB_DETECTOR_VERSION = "android-motion-v1"
const val SWING_LAB_DETECTOR_CONFIGURATION =
    "width=320,fps=10,blur=2,pixelDiff=20,smoothing=0.3,motion=0.015," +
        "minRegion=0.5,maxRegion=5.0,mergeGap=0.5,scoreSaturation=0.12,roi=full"

private val SUPPORTED_VIDEO_EXTENSIONS = setOf("mp4", "m4v", "mov", "3gp", "webm", "mkv")

fun swingLabResultJson(
    video: SwingLabVideo,
    result: SwingDetectionResult,
    labels: Map<Int, SwingLabDeveloperLabel>,
    containsUndetectedSwing: Boolean
): String = buildString {
    fun escaped(value: String) = value.replace("\\", "\\\\").replace("\"", "\\\"")
    append("{\n  \"videoId\": \"").append(escaped(video.id)).append("\",")
    append("\n  \"displayName\": \"").append(escaped(video.displayName)).append("\",")
    append("\n  \"detectorVersion\": \"").append(SWING_LAB_DETECTOR_VERSION).append("\",")
    append("\n  \"detectorConfiguration\": \"")
        .append(escaped(SWING_LAB_DETECTOR_CONFIGURATION)).append("\",")
    append("\n  \"backend\": \"").append(escaped(result.backend)).append("\",")
    append("\n  \"sourceDurationSeconds\": ").append(result.sourceDurationSeconds).append(',')
    append("\n  \"analysisDurationSeconds\": ").append(result.analysisDurationSeconds).append(',')
    append("\n  \"processingRatio\": ").append(result.processingRatio).append(',')
    append("\n  \"framesAnalyzed\": ").append(result.framesAnalyzed).append(',')
    append("\n  \"containsUndetectedSwing\": ").append(containsUndetectedSwing).append(',')
    append("\n  \"candidates\": [")
    result.candidates.forEachIndexed { index, candidate ->
        if (index > 0) append(',')
        append("\n    {\"startSeconds\": ").append(candidate.startSeconds)
        append(", \"endSeconds\": ").append(candidate.endSeconds)
        append(", \"peakMotionSeconds\": ").append(candidate.peakMotionSeconds)
        append(", \"score\": ").append(candidate.score)
        labels[index]?.let { append(", \"label\": \"").append(it.name).append('"') }
        append('}')
    }
    append("\n  ]\n}")
}
