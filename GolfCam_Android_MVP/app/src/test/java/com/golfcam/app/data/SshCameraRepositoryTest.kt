package com.golfcam.app.data

import com.golfcam.app.data.settings.GolfCamSettings
import com.golfcam.app.data.ssh.*
import com.golfcam.app.domain.CameraDevice
import com.golfcam.app.domain.CameraRole
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class SshCameraRepositoryTest {
    @Test
    fun successfulCaptureLaunchesBothRecordingsConcurrently() = runTest {
        val starts = mutableMapOf<CameraRole, Long>()
        val transport = FakeTransport(
            record = { device ->
                starts[device.role] = testScheduler.currentTime
                delay(100)
                success("120000")
            }
        )
        val repository = repository(transport)

        val result = repository.startRecording(10)

        assertEquals(starts[CameraRole.FACE], starts[CameraRole.DTL])
        assertTrue(result.faceVideoUrl.endsWith("face.mp4"))
        assertTrue(result.dtlVideoUrl.endsWith("dtl.mp4"))
    }

    @Test
    fun faceFailureStopsCapture() = runTest {
        val repository = repository(FakeTransport(record = {
            if (it.role == CameraRole.FACE) failure("camera stopped") else success("120000")
        }))

        val error = runCatching { repository.startRecording(10) }.exceptionOrNull()

        assertNotNull(error)
        assertTrue(error!!.message.orEmpty().contains("Face-On"))
    }

    @Test
    fun dtlFailureStopsCapture() = runTest {
        val repository = repository(FakeTransport(record = {
            if (it.role == CameraRole.DTL) failure("camera stopped") else success("120000")
        }))

        val error = runCatching { repository.startRecording(10) }.exceptionOrNull()

        assertNotNull(error)
        assertTrue(error!!.message.orEmpty().contains("Down-the-Line"))
    }

    @Test
    fun undersizedRemoteMp4IsRejectedBeforeDownload() = runTest {
        var downloads = 0
        val repository = repository(
            FakeTransport(
                record = { success("99999") },
                download = { _, _ -> downloads++ }
            )
        )

        val error = runCatching { repository.startRecording(10) }.exceptionOrNull()

        assertNotNull(error)
        assertEquals(0, downloads)
    }

    @Test
    fun failedDownloadDeletesPartialFiles() = runTest {
        val root = temporaryRoot()
        val repository = SshCameraRepository(
            root,
            GolfCamSettings(),
            FakeTransport(download = { device, destination ->
                destination.writeBytes(ByteArray(120_000))
                if (device.role == CameraRole.DTL) error("SFTP interrupted")
            })
        )

        val error = runCatching { repository.startRecording(10) }.exceptionOrNull()

        assertNotNull(error)
        assertTrue(root.walkTopDown().none { it.name.endsWith(".part") || it.extension == "mp4" })
    }

    private fun repository(transport: CameraTransport) =
        SshCameraRepository(temporaryRoot(), GolfCamSettings(), transport)

    private fun temporaryRoot() = createTempDir(prefix = "golfcam-test-").apply { deleteOnExit() }

    private fun success(stdout: String = "") = SshCommandResult(0, stdout, "", 1)
    private fun failure(stderr: String) = SshCommandResult(1, "", stderr, 1)

    private class FakeTransport(
        private val record: suspend (CameraDevice) -> SshCommandResult = { SshCommandResult(0, "120000", "", 1) },
        private val download: suspend (CameraDevice, File) -> Unit = { _, file ->
            file.writeBytes(ByteArray(120_000))
        }
    ) : CameraTransport {
        override suspend fun open(device: CameraDevice): CameraTransportSession =
            object : CameraTransportSession {
                override val device = device

                override suspend fun execute(command: String, timeoutSeconds: Long): SshCommandResult =
                    when {
                        command.contains("HOSTNAME=") -> SshCommandResult(
                            0,
                            "HOSTNAME=${device.host.substringBefore('.')}\nCAMERA=yes\nTOOLS=yes\nWRITABLE=yes\nAVAILABLE_KB=500000",
                            "",
                            1
                        )
                        command.contains("rpicam-vid -n") -> record(device)
                        else -> SshCommandResult(0, "", "", 1)
                    }

                override suspend fun download(remotePath: String, destinationPart: File) {
                    download(device, destinationPart)
                }

                override fun close() = Unit
            }
    }
}
