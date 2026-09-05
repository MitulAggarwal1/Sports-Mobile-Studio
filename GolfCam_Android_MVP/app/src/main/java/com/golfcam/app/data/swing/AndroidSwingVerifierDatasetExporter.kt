package com.golfcam.app.data.swing

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.media.MediaMetadataRetriever
import androidx.core.graphics.scale
import com.golfcam.app.data.golfCamMoshi
import java.io.File
import java.io.FileOutputStream
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class AndroidSwingVerifierDatasetExporter(context: Context) : SwingVerifierDatasetExporter {
    private val applicationContext = context.applicationContext
    private val adapter = golfCamMoshi.adapter(SwingVerifierDatasetManifest::class.java).indent("  ")

    override suspend fun export(
        manifest: SwingVerifierDatasetManifest
    ): SwingVerifierExportResult = withContext(Dispatchers.IO) {
        val externalRoot = applicationContext.getExternalFilesDir(null)
            ?: throw IllegalStateException("External app storage is unavailable")
        val exportRoot = File(externalRoot, "swing_verifier_export")
        val datasetRoot = File(exportRoot, "swing-verifier-dataset")
        require(datasetRoot.canonicalFile.parentFile == exportRoot.canonicalFile)
        if (datasetRoot.exists() && !datasetRoot.deleteRecursively()) {
            throw IllegalStateException("Previous swing verifier export could not be replaced")
        }
        check(datasetRoot.mkdirs()) { "Swing verifier export directory could not be created" }

        var framesWritten = 0
        val exportedSamples = manifest.samples.map { sample ->
            if (!sample.includedInBinaryV1 || sample.binaryTarget == null) return@map sample
            val category = sample.binaryTarget.lowercase()
            val relativeDirectory = "$category/${sample.candidateId}"
            val sampleDirectory = File(datasetRoot, relativeDirectory)
            check(sampleDirectory.mkdirs()) { "Could not create $relativeDirectory" }
            val frameFiles = exportFrames(
                sample,
                sampleDirectory,
                manifest.frameCountPerIncludedSample
            ).map { "$relativeDirectory/$it" }
            framesWritten += frameFiles.size
            sample.copy(frameFiles = frameFiles)
        }
        val exportedManifest = manifest.copy(samples = exportedSamples)
        val metadata = File(datasetRoot, "metadata.json")
        metadata.writeText(adapter.toJson(exportedManifest), Charsets.UTF_8)
        SwingVerifierExportResult(
            directoryPath = datasetRoot.absolutePath,
            metadataPath = metadata.absolutePath,
            includedSamples = exportedManifest.includedSampleCount,
            excludedSamples = exportedManifest.excludedSampleCount,
            framesWritten = framesWritten
        )
    }

    private fun exportFrames(
        sample: SwingVerifierSample,
        destination: File,
        frameCount: Int
    ): List<String> {
        val source = File(sample.faceOnPath)
        require(source.isFile && source.canRead()) {
            "Face-On source is unavailable for ${sample.candidateId}"
        }
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(source.absolutePath)
            val rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
                ?.toFloatOrNull() ?: 0f
            deterministicSwingVerifierFrameTimes(sample, frameCount).mapIndexed { index, seconds ->
                val raw = retriever.getFrameAtTime(
                    (seconds * 1_000_000.0).roundToLong(),
                    MediaMetadataRetriever.OPTION_CLOSEST
                ) ?: throw IllegalStateException(
                    "Could not decode frame ${index + 1} for ${sample.candidateId}"
                )
                val prepared = prepareSwingVerifierExportFrame(raw, rotation)
                val name = "frame_${index.toString().padStart(3, '0')}.jpg"
                try {
                    FileOutputStream(File(destination, name)).use { output ->
                        check(prepared.compress(Bitmap.CompressFormat.JPEG, 88, output)) {
                            "Could not encode $name"
                        }
                    }
                } finally {
                    if (prepared !== raw) prepared.recycle()
                    raw.recycle()
                }
                name
            }
        } finally {
            retriever.release()
        }
    }

}

    internal fun prepareSwingVerifierExportFrame(source: Bitmap, rotation: Float): Bitmap {
        val oriented = if (rotation == 0f) source else Bitmap.createBitmap(
            source, 0, 0, source.width, source.height,
            Matrix().apply { postRotate(rotation) }, true
        )
        val targetWidth = minOf(384, oriented.width)
        val targetHeight = max(1, (oriented.height * targetWidth.toDouble() / oriented.width).roundToInt())
        if (oriented.width == targetWidth && oriented.height == targetHeight) return oriented
        return oriented.scale(targetWidth, targetHeight).also {
            if (oriented !== source) oriented.recycle()
        }
    }
