package com.golfcam.app.data.swing

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import com.golfcam.app.domain.CameraRole
import com.golfcam.app.domain.CameraTrimWindow
import com.golfcam.app.domain.TrimmedCameraVideo
import com.golfcam.app.domain.TwoCameraTrimPlan
import com.golfcam.app.domain.TwoCameraTrimResult
import java.io.File
import java.nio.ByteBuffer
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.max

interface Mp4MetadataReader {
    fun durationSeconds(source: File): Double
}

class AndroidMp4MetadataReader : Mp4MetadataReader {
    override fun durationSeconds(source: File): Double {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(source.absolutePath)
            val durations = (0 until extractor.trackCount).mapNotNull { track ->
                val format = extractor.getTrackFormat(track)
                if (format.containsKey(MediaFormat.KEY_DURATION)) {
                    format.getLong(MediaFormat.KEY_DURATION)
                } else {
                    null
                }
            }
            return (durations.maxOrNull()
                ?: throw Mp4TrimmingException("MP4 contains no track duration")) / 1_000_000.0
        } catch (error: Mp4TrimmingException) {
            throw error
        } catch (error: Exception) {
            throw Mp4TrimmingException("Could not read MP4 metadata: ${source.name}", error)
        } finally {
            extractor.release()
        }
    }
}

data class Mp4TrimmedClip(
    val actualStartSeconds: Double,
    val actualEndSeconds: Double,
    val outputDurationSeconds: Double
)

fun interface Mp4ClipTrimmer {
    fun trim(source: File, output: File, requestedStartSeconds: Double, requestedEndSeconds: Double):
        Mp4TrimmedClip
}

class Mp4TrimmingException(message: String, cause: Throwable? = null) :
    IllegalStateException(message, cause)

class AndroidMp4ClipTrimmer : Mp4ClipTrimmer {
    override fun trim(
        source: File,
        output: File,
        requestedStartSeconds: Double,
        requestedEndSeconds: Double
    ): Mp4TrimmedClip {
        require(source.isFile) { "Source MP4 is missing: ${source.name}" }
        require(requestedStartSeconds >= 0.0 && requestedEndSeconds > requestedStartSeconds)
        require(!output.exists()) { "Refusing to overwrite existing output: ${output.name}" }

        val requestedStartUs = (requestedStartSeconds * 1_000_000.0).toLong()
        val requestedEndUs = (requestedEndSeconds * 1_000_000.0).toLong()
        val actualStartUs = previousVideoSyncTime(source, requestedStartUs)
        val extractor = MediaExtractor()
        var muxer: MediaMuxer? = null
        var muxerStarted = false
        try {
            extractor.setDataSource(source.absolutePath)
            val trackMap = mutableMapOf<Int, Int>()
            var maximumBufferSize = DEFAULT_BUFFER_SIZE
            var orientationDegrees: Int? = null
            for (track in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(track)
                val mime = format.getString(MediaFormat.KEY_MIME).orEmpty()
                if (!mime.startsWith("video/") && !mime.startsWith("audio/")) continue
                extractor.selectTrack(track)
                maximumBufferSize = max(
                    maximumBufferSize,
                    format.getIntegerOrNull(MediaFormat.KEY_MAX_INPUT_SIZE) ?: 0
                )
                if (mime.startsWith("video/")) {
                    orientationDegrees = format.getIntegerOrNull(MediaFormat.KEY_ROTATION)
                }
                if (muxer == null) {
                    output.parentFile?.mkdirs()
                    muxer = MediaMuxer(
                        output.absolutePath,
                        MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4
                    )
                }
                trackMap[track] = checkNotNull(muxer).addTrack(format)
            }
            val activeMuxer = muxer ?: throw Mp4TrimmingException("MP4 has no audio/video tracks")
            orientationDegrees?.takeIf { it != 0 }?.let(activeMuxer::setOrientationHint)
            activeMuxer.start()
            muxerStarted = true
            extractor.seekTo(actualStartUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)

            val buffer = ByteBuffer.allocateDirect(maximumBufferSize)
            val info = MediaCodec.BufferInfo()
            var lastWrittenTimeUs = actualStartUs
            var samplesWritten = 0
            while (true) {
                val track = extractor.sampleTrackIndex
                val sampleTimeUs = extractor.sampleTime
                if (track < 0 || sampleTimeUs < 0 || sampleTimeUs > requestedEndUs) break
                if (sampleTimeUs < actualStartUs || track !in trackMap) {
                    extractor.advance()
                    continue
                }
                buffer.clear()
                val size = extractor.readSampleData(buffer, 0)
                if (size < 0) break
                info.set(
                    0,
                    size,
                    sampleTimeUs - actualStartUs,
                    muxerBufferFlags(extractor.sampleFlags)
                )
                activeMuxer.writeSampleData(checkNotNull(trackMap[track]), buffer, info)
                lastWrittenTimeUs = max(lastWrittenTimeUs, sampleTimeUs)
                samplesWritten++
                extractor.advance()
            }
            if (samplesWritten == 0) throw Mp4TrimmingException("Trim range contains no samples")
            activeMuxer.stop()
            muxerStarted = false
            val actualStart = actualStartUs / 1_000_000.0
            val actualEnd = lastWrittenTimeUs / 1_000_000.0
            return Mp4TrimmedClip(actualStart, actualEnd, actualEnd - actualStart)
        } catch (error: Mp4TrimmingException) {
            output.delete()
            throw error
        } catch (error: Exception) {
            output.delete()
            throw Mp4TrimmingException("MP4 trim failed for ${source.name}", error)
        } finally {
            if (muxerStarted) runCatching { muxer?.stop() }
            runCatching { muxer?.release() }
            extractor.release()
        }
    }

    private fun previousVideoSyncTime(source: File, requestedStartUs: Long): Long {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(source.absolutePath)
            val videoTrack = (0 until extractor.trackCount).firstOrNull { track ->
                extractor.getTrackFormat(track).getString(MediaFormat.KEY_MIME)
                    ?.startsWith("video/") == true
            } ?: throw Mp4TrimmingException("MP4 contains no video track")
            extractor.selectTrack(videoTrack)
            extractor.seekTo(requestedStartUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            return extractor.sampleTime.takeIf { it >= 0 }
                ?: throw Mp4TrimmingException("No keyframe exists before the trim start")
        } finally {
            extractor.release()
        }
    }

    private fun MediaFormat.getIntegerOrNull(key: String): Int? =
        if (containsKey(key)) getInteger(key) else null

    private fun muxerBufferFlags(extractorFlags: Int): Int {
        var codecFlags = 0
        if (extractorFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) {
            codecFlags = codecFlags or MediaCodec.BUFFER_FLAG_KEY_FRAME
        }
        if (extractorFlags and MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME != 0) {
            codecFlags = codecFlags or MediaCodec.BUFFER_FLAG_PARTIAL_FRAME
        }
        return codecFlags
    }

    companion object {
        private const val DEFAULT_BUFFER_SIZE = 2 * 1024 * 1024
    }
}

class TwoCameraTrimProcessor(
    private val clipTrimmer: Mp4ClipTrimmer = AndroidMp4ClipTrimmer(),
    private val pairIdProvider: () -> String = { UUID.randomUUID().toString().take(8) },
    private val nanoTime: () -> Long = System::nanoTime
) {
    suspend fun createTrimmedPair(
        captureId: String,
        faceOnSource: File,
        dtlSource: File,
        plan: TwoCameraTrimPlan
    ): TwoCameraTrimResult = withContext(Dispatchers.IO) {
        require(faceOnSource.isFile) { "Face-On source video is missing" }
        require(dtlSource.isFile) { "DTL source video is missing" }
        val started = nanoTime()
        val outputDirectory = File(faceOnSource.parentFile, "processed").apply {
            check(isDirectory || mkdirs()) { "Could not create processed output directory" }
        }
        val suffix = collisionSafeSuffix(outputDirectory, captureId, plan)
        val faceFinal = File(outputDirectory, "face_trimmed_$suffix.mp4")
        val dtlFinal = File(outputDirectory, "dtl_trimmed_$suffix.mp4")
        val facePart = File(outputDirectory, ".${faceFinal.name}.part")
        val dtlPart = File(outputDirectory, ".${dtlFinal.name}.part")
        var faceClip: Mp4TrimmedClip? = null
        var dtlClip: Mp4TrimmedClip? = null
        try {
            faceClip = trimCamera(faceOnSource, facePart, plan.faceOnTrim, "Face-On")
            dtlClip = trimCamera(dtlSource, dtlPart, plan.dtlTrim, "DTL")
            check(facePart.renameTo(faceFinal)) { "Could not finalize Face-On trimmed output" }
            if (!dtlPart.renameTo(dtlFinal)) {
                faceFinal.delete()
                error("Could not finalize DTL trimmed output")
            }
        } catch (error: Throwable) {
            facePart.delete()
            dtlPart.delete()
            faceFinal.delete()
            dtlFinal.delete()
            throw error
        }
        val elapsed = (nanoTime() - started) / 1_000_000_000.0
        TwoCameraTrimResult(
            plan = plan,
            selectedCandidate = plan.canonicalWindow.candidate,
            faceOnOutput = output(CameraRole.FACE, faceFinal, plan.faceOnTrim, checkNotNull(faceClip)),
            dtlOutput = output(CameraRole.DTL, dtlFinal, plan.dtlTrim, checkNotNull(dtlClip)),
            processingDurationSeconds = elapsed
        )
    }

    private fun trimCamera(
        source: File,
        output: File,
        window: CameraTrimWindow,
        label: String
    ): Mp4TrimmedClip = try {
        clipTrimmer.trim(source, output, window.localStartSeconds, window.localEndSeconds)
    } catch (error: Throwable) {
        throw Mp4TrimmingException("$label trimming failed: ${error.message}", error)
    }

    private fun output(
        camera: CameraRole,
        file: File,
        window: CameraTrimWindow,
        clip: Mp4TrimmedClip
    ) = TrimmedCameraVideo(
        camera,
        file.absolutePath,
        window.localStartSeconds,
        window.localEndSeconds,
        clip.actualStartSeconds,
        clip.actualEndSeconds,
        clip.outputDurationSeconds
    )

    private fun collisionSafeSuffix(
        directory: File,
        captureId: String,
        plan: TwoCameraTrimPlan
    ): String {
        val safeCapture = captureId.replace(Regex("[^A-Za-z0-9_-]"), "_").take(40)
        val candidate = plan.canonicalWindow.candidate
        val range = String.format(
            Locale.US,
            "%d-%d",
            (candidate.startSeconds * 1_000).toLong(),
            (candidate.endSeconds * 1_000).toLong()
        )
        var suffix = "$safeCapture-s$range-${pairIdProvider()}"
        var collision = 1
        while (File(directory, "face_trimmed_$suffix.mp4").exists() ||
            File(directory, "dtl_trimmed_$suffix.mp4").exists()
        ) {
            suffix = "$safeCapture-s$range-${pairIdProvider()}-$collision"
            collision++
        }
        return suffix
    }
}
