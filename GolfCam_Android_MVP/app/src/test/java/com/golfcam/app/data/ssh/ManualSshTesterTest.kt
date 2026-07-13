package com.golfcam.app.data.ssh

import com.golfcam.app.domain.CameraDevice
import com.golfcam.app.domain.CameraRole
import com.golfcam.app.data.settings.CameraEndpoint
import com.golfcam.app.data.settings.GolfCamSettings
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class ManualSshTesterTest {
    @Test
    fun manualAddressTakesPriorityOverAutomaticallyCachedAddress() {
        val settings = GolfCamSettings(
            face = CameraEndpoint(
                host = "192.168.10.20",
                manualHost = "192.168.10.44"
            )
        )

        assertEquals("192.168.10.44", settings.devices().first().host)
    }

    @Test
    fun connectsOnlyToManualIpAndRunsOnlyHostname() = kotlinx.coroutines.test.runTest {
        val opened = mutableListOf<String>()
        val commands = mutableListOf<String>()
        val transport = object : CameraTransport {
            override suspend fun open(device: CameraDevice): CameraTransportSession {
                opened += device.host
                return object : CameraTransportSession {
                    override val device = device
                    override suspend fun execute(command: String, timeoutSeconds: Long): SshCommandResult {
                        commands += command
                        return SshCommandResult(0, "golfcam1\n", "", 4)
                    }
                    override suspend fun download(remotePath: String, destinationPart: File) =
                        error("Download must not be called")
                    override fun close() = Unit
                }
            }
        }
        val device = CameraDevice(
            "face", "GolfCam Face-On", CameraRole.FACE, "192.168.10.44"
        )

        val result = ManualSshTester(transport).test(device)

        assertEquals(listOf("192.168.10.44"), opened)
        assertEquals(listOf("hostname"), commands)
        assertEquals(0, result.command.exitCode)
        assertTrue(result.command.stdout.contains("golfcam1"))
    }
}
