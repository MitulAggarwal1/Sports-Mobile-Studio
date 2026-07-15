package com.golfcam.app.data

import com.golfcam.app.domain.GolfSession
import java.io.File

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

        return LocalCapture(
            id = directory.name,
            capturedAtMillis = maxOf(directory.lastModified(), face.lastModified(), dtl.lastModified()),
            faceBytes = face.length(),
            dtlBytes = dtl.length(),
            session = GolfSession(
                id = directory.name,
                faceVideoUrl = face.toURI().toString(),
                dtlVideoUrl = dtl.toURI().toString()
            )
        )
    }
}
