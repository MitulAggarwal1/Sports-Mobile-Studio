package com.golfcam.app.data

import com.golfcam.app.domain.GolfSession
import com.squareup.moshi.JsonClass
import java.io.File

@JsonClass(generateAdapter = false)
data class CaptureTimingMetadata(
    val faceRecordingStartedAtSeconds: Double? = null,
    val dtlRecordingStartedAtSeconds: Double? = null
)

internal fun saveCaptureTimingMetadata(directory: File, metadata: CaptureTimingMetadata) {
    val target = File(directory, CAPTURE_TIMING_FILE)
    val temporary = File(directory, "$CAPTURE_TIMING_FILE.part")
    temporary.writeText(
        golfCamMoshi.adapter(CaptureTimingMetadata::class.java).toJson(metadata),
        Charsets.UTF_8
    )
    check(temporary.renameTo(target)) { "Could not persist capture timing metadata" }
}

internal fun loadCaptureTimingMetadata(directory: File): CaptureTimingMetadata? {
    val source = File(directory, CAPTURE_TIMING_FILE)
    if (!source.isFile) return null
    return runCatching {
        golfCamMoshi.adapter(CaptureTimingMetadata::class.java)
            .fromJson(source.readText(Charsets.UTF_8))
    }.getOrNull()
}

data class LocalCapture(
    val id: String,
    val capturedAtMillis: Long,
    val faceBytes: Long,
    val dtlBytes: Long,
    val session: GolfSession
) {
    val totalBytes: Long get() = faceBytes + dtlBytes
}

class LocalCaptureBank(private val capturesRoot: File) {
    fun listCaptures(): List<LocalCapture> =
        capturesRoot.listFiles()
            .orEmpty()
            .asSequence()
            .filter(File::isDirectory)
            .mapNotNull(::readCapture)
            .sortedByDescending(LocalCapture::capturedAtMillis)
            .toList()

    private fun readCapture(directory: File): LocalCapture? {
        val face = File(directory, "face.mp4")
        val dtl = File(directory, "dtl.mp4")
        if (!face.isFile || !dtl.isFile) return null
        val timing = loadCaptureTimingMetadata(directory)

        return LocalCapture(
            id = directory.name,
            capturedAtMillis = maxOf(directory.lastModified(), face.lastModified(), dtl.lastModified()),
            faceBytes = face.length(),
            dtlBytes = dtl.length(),
            session = GolfSession(
                id = directory.name,
                faceVideoUrl = face.toURI().toString(),
                dtlVideoUrl = dtl.toURI().toString(),
                faceRecordingStartedAtSeconds = timing?.faceRecordingStartedAtSeconds,
                dtlRecordingStartedAtSeconds = timing?.dtlRecordingStartedAtSeconds
            )
        )
    }
}

private const val CAPTURE_TIMING_FILE = "timing.json"
