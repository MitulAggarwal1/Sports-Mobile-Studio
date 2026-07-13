package com.golfcam.app.data

import com.golfcam.app.data.settings.GolfCamSettings
import com.golfcam.app.data.ssh.CameraTransport
import com.golfcam.app.data.ssh.CameraTransportSession
import com.golfcam.app.domain.*
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import java.io.File
import java.time.Instant
import java.time.format.DateTimeFormatter

class SshCameraRepository(
    private val capturesRoot: File,
    private val settings: GolfCamSettings,
    private val transport: CameraTransport
) : CameraRepository {
    override suspend fun discover(): List<CameraUnit> = cameraStatuses().map { status ->
        CameraUnit(
            role = status.device.role,
            displayName = status.device.displayName,
            host = status.device.host,
            batteryPercent = -1,
            connected = status.connectionState == CameraConnectionState.Connected,
            cameraDetected = status.cameraDetected,
            ready = status.ready,
            errorMessage = (status.connectionState as? CameraConnectionState.Failed)?.message
        )
    }

    override suspend fun cameraStatuses(): List<CameraStatus> = coroutineScope {
        settings.devices().map { device ->
            async { checkDevice(device) }
        }.map { it.await() }
    }

    private suspend fun checkDevice(device: CameraDevice): CameraStatus = runCatching {
        transport.open(device).use { session -> readiness(session) }
    }.getOrElse {
        CameraStatus(device, CameraConnectionState.Failed(it.message ?: "Connection failed"))
    }

    private suspend fun readiness(session: CameraTransportSession): CameraStatus {
        val result = session.execute(READINESS_COMMAND, 20)
        if (result.exitCode != 0) {
            return CameraStatus(
                session.device,
                CameraConnectionState.Failed(result.stderr.ifBlank { "Readiness check failed" })
            )
        }
        val values = result.stdout.lineSequence()
            .mapNotNull { line -> line.split('=', limit = 2).takeIf { it.size == 2 } }
            .associate { it[0] to it[1] }
        return CameraStatus(
            device = session.device,
            connectionState = CameraConnectionState.Connected,
            hostname = values["HOSTNAME"],
            cameraDetected = values["CAMERA"] == "yes",
            toolsAvailable = values["TOOLS"] == "yes",
            directoryWritable = values["WRITABLE"] == "yes",
            storageAvailableBytes = values["AVAILABLE_KB"]?.toLongOrNull()?.times(1024)
        )
    }

    override suspend fun startRecording(
        durationSeconds: Int,
        onProgress: (CaptureProgress) -> Unit
    ): GolfSession = coroutineScope {
        val devices = settings.devices()
        val connectionAttempts = devices.map { device ->
            async { runCatching { transport.open(device) } }
        }.map { it.await() }
        val connectionFailure = connectionAttempts.firstOrNull { it.isFailure }?.exceptionOrNull()
        if (connectionFailure != null) {
            connectionAttempts.mapNotNull { it.getOrNull() }.forEach { it.close() }
            throw connectionFailure
        }
        val opened = connectionAttempts.map { it.getOrThrow() }
        try {
            val readiness = opened.map { async { readiness(it) } }.map { it.await() }
            val notReady = readiness.filterNot { it.ready }
            if (notReady.isNotEmpty()) {
                error(notReady.joinToString("; ") { "${it.device.displayName}: not ready" })
            }

            onProgress(CaptureProgress.PREPARING)
            val cleanup = opened.map { session ->
                async { session.execute(CLEAN_COMMAND, 15).requireSuccess(session.device) }
            }
            cleanup.forEach { it.await() }

            onProgress(CaptureProgress.RECORDING)
            val milliseconds = durationSeconds.coerceIn(3, 60) * 1000L
            val commands = opened.map { session ->
                async {
                    session.execute(recordCommand(milliseconds), (durationSeconds + 40).toLong())
                        .requireSuccess(session.device)
                        .also { validateRemoteSize(it, session.device) }
                }
            }
            commands.forEach { it.await() }

            onProgress(CaptureProgress.PROCESSING)
            val captureId = DateTimeFormatter.ISO_INSTANT.format(Instant.now())
                .replace(":", "-")
            val captureDirectory = File(capturesRoot, captureId).apply { mkdirs() }
            val facePart = File(captureDirectory, "face.mp4.part")
            val dtlPart = File(captureDirectory, "dtl.mp4.part")
            val destinations = mapOf(CameraRole.FACE to facePart, CameraRole.DTL to dtlPart)

            onProgress(CaptureProgress.DOWNLOADING)
            try {
                opened.map { session ->
                    async { session.download(REMOTE_MP4, destinations.getValue(session.device.role)) }
                }.forEach { it.await() }
                val face = finalizeDownload(facePart)
                val dtl = finalizeDownload(dtlPart)
                GolfSession(
                    id = captureId,
                    faceVideoUrl = face.toURI().toString(),
                    dtlVideoUrl = dtl.toURI().toString(),
                    fps = 30
                )
            } catch (error: Throwable) {
                facePart.delete()
                dtlPart.delete()
                File(captureDirectory, "face.mp4").delete()
                File(captureDirectory, "dtl.mp4").delete()
                captureDirectory.delete()
                throw error
            }
        } finally {
            opened.forEach { it.close() }
        }
    }

    private fun finalizeDownload(part: File): File {
        require(part.isFile && part.length() >= MINIMUM_MP4_BYTES) {
            "Downloaded video is missing or too small."
        }
        val final = File(part.parentFile, part.name.removeSuffix(".part"))
        check(part.renameTo(final)) { "Could not finalize downloaded video." }
        return final
    }

    private fun validateRemoteSize(result: com.golfcam.app.data.ssh.SshCommandResult, device: CameraDevice) {
        val size = result.stdout.lineSequence().lastOrNull()?.trim()?.toLongOrNull()
        require(size != null && size >= MINIMUM_MP4_BYTES) {
            "${device.displayName} produced an invalid MP4."
        }
    }

    private fun com.golfcam.app.data.ssh.SshCommandResult.requireSuccess(device: CameraDevice) =
        apply {
            check(exitCode == 0) {
                "${device.displayName} failed: ${stderr.takeLast(600).ifBlank { "command exited $exitCode" }}"
            }
        }

    private fun recordCommand(durationMs: Long) = """
        rpicam-vid -n -t $durationMs --width 1280 --height 720 --framerate 30 --bitrate 8000000 -o /home/golf/swing.h264 &&
        test -s /home/golf/swing.h264 &&
        ffmpeg -y -framerate 30 -i /home/golf/swing.h264 -c:v copy -movflags +faststart /home/golf/swing.mp4 &&
        test -s /home/golf/swing.mp4 &&
        stat -c %s /home/golf/swing.mp4
    """.trimIndent().replace("\n", " ")

    private companion object {
        const val REMOTE_MP4 = "/home/golf/swing.mp4"
        const val MINIMUM_MP4_BYTES = 100_000L
        const val CLEAN_COMMAND =
            "pkill -x rpicam-vid 2>/dev/null || true; rm -f /home/golf/swing.h264 /home/golf/swing.mp4"
        const val READINESS_COMMAND =
            "printf 'HOSTNAME=%s\\n' \"\$(hostname)\"; " +
            "rpicam-vid --list-cameras 2>&1 | grep -qi imx708 && echo CAMERA=yes || echo CAMERA=no; " +
            "command -v rpicam-vid >/dev/null && command -v ffmpeg >/dev/null && echo TOOLS=yes || echo TOOLS=no; " +
            "test -w /home/golf && echo WRITABLE=yes || echo WRITABLE=no; " +
            "df -Pk /home/golf | awk 'NR==2 {print \"AVAILABLE_KB=\" \$4}'"
    }
}
