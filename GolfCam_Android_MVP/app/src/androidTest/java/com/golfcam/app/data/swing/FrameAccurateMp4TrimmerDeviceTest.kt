package com.golfcam.app.data.swing

import android.media.MediaExtractor
import android.media.MediaFormat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.golfcam.app.domain.TrimBackend
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest
import kotlin.math.abs
import kotlin.math.min
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FrameAccurateMp4TrimmerDeviceTest {
    @Test
    fun physicalLaterSwingStartsNearRequestedFrameAndOutputIsPlayable() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val configuredPath = InstrumentationRegistry.getArguments()
            .getString("golfcamSourcePath")
        val source = configuredPath?.let(::File) ?: newestLongCapture(context.filesDir)
        require(source?.isFile == true) {
            "Provide -e golfcamSourcePath <face.mp4>, or download a capture longer than 7.83 s"
        }
        val sourceMetadata = videoMetadata(source)
        require(sourceMetadata.durationSeconds > REQUESTED_START_SECONDS + 0.5) {
            "Physical regression source must extend beyond $REQUESTED_START_SECONDS seconds"
        }
        val requestedEnd = min(REQUESTED_END_SECONDS, sourceMetadata.durationSeconds)
        val sourceHash = sha256(source)
        val sourceModified = source.lastModified()
        val output = File(context.cacheDir, "frame-accurate-device-test-${System.nanoTime()}.mp4")

        try {
            val result = AndroidFrameAccurateMp4ClipTrimmer(context).trim(
                source,
                output,
                REQUESTED_START_SECONDS,
                requestedEnd
            )
            val outputMetadata = videoMetadata(output)
            val oneFrame = 1.0 / sourceMetadata.frameRate

            assertEquals(TrimBackend.FRAME_ACCURATE, result.backend)
            assertTrue(result.actualStartSeconds > 7.0)
            assertTrue(abs(result.actualStartSeconds - REQUESTED_START_SECONDS) <= oneFrame + 1e-3)
            assertTrue(
                abs(result.outputDurationSeconds - (requestedEnd - REQUESTED_START_SECONDS)) <=
                    oneFrame * 2 + 0.1
            )
            assertTrue(outputMetadata.videoSampleReadable)
            assertTrue(abs(sourceMetadata.displayAspectRatio - outputMetadata.displayAspectRatio) < 0.02)
            assertEquals(sourceMetadata.rotationDegrees, outputMetadata.rotationDegrees)
            assertEquals(sourceHash, sha256(source))
            assertEquals(sourceModified, source.lastModified())
        } finally {
            output.delete()
        }
    }

    private fun newestLongCapture(filesDir: File): File? =
        File(filesDir, "captures").listFiles().orEmpty()
            .map { File(it, "face.mp4") }
            .filter(File::isFile)
            .sortedByDescending(File::lastModified)
            .firstOrNull {
                runCatching {
                    videoMetadata(it).durationSeconds > REQUESTED_START_SECONDS + 0.5
                }.getOrDefault(false)
            }

    private fun videoMetadata(file: File): VideoMetadata {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
            val track = (0 until extractor.trackCount).firstOrNull { index ->
                extractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME)
                    ?.startsWith("video/") == true
            } ?: error("${file.name} contains no video track")
            val format = extractor.getTrackFormat(track)
            val width = format.getInteger(MediaFormat.KEY_WIDTH)
            val height = format.getInteger(MediaFormat.KEY_HEIGHT)
            val rotation = if (format.containsKey(MediaFormat.KEY_ROTATION)) {
                format.getInteger(MediaFormat.KEY_ROTATION)
            } else {
                0
            }
            val frameRate = if (format.containsKey(MediaFormat.KEY_FRAME_RATE)) {
                format.getInteger(MediaFormat.KEY_FRAME_RATE).toDouble()
            } else {
                30.0
            }
            val duration = format.getLong(MediaFormat.KEY_DURATION) / 1_000_000.0
            extractor.selectTrack(track)
            // MediaExtractor copies a whole compressed sample, including for this readability check.
            val sampleBytes = if (android.os.Build.VERSION.SDK_INT >= 28) {
                extractor.sampleSize
            } else if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
                format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE).toLong()
            } else {
                // Legacy MP4 extractors may omit the size hint. Allow one uncompressed RGBA frame.
                width.toLong() * height * 4
            }
            require(sampleBytes in 1..Int.MAX_VALUE.toLong()) { "Invalid video sample size: $sampleBytes" }
            val buffer = java.nio.ByteBuffer.allocateDirect(sampleBytes.toInt())
            val readable = extractor.readSampleData(buffer, 0) > 0
            val displayWidth = if (rotation % 180 == 0) width else height
            val displayHeight = if (rotation % 180 == 0) height else width
            return VideoMetadata(
                duration,
                frameRate,
                displayWidth.toDouble() / displayHeight,
                readable,
                rotation
            )
        } finally {
            extractor.release()
        }
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private data class VideoMetadata(
        val durationSeconds: Double,
        val frameRate: Double,
        val displayAspectRatio: Double,
        val videoSampleReadable: Boolean,
        val rotationDegrees: Int
    )

    companion object {
        private const val REQUESTED_START_SECONDS = 7.33
        private const val REQUESTED_END_SECONDS = 10.33
    }
}
