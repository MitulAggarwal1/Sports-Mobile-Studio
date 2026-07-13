package com.golfcam.app.data.ssh

import com.golfcam.app.domain.CameraDevice

class ManualSshTester(private val transport: CameraTransport) {
    suspend fun test(
        device: CameraDevice,
        onAuthenticated: () -> Unit = {}
    ): SshCommandResult =
        transport.open(device).use { session ->
            onAuthenticated()
            session.execute("hostname", 15)
        }
}
