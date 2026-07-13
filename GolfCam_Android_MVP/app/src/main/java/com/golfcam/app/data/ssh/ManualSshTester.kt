package com.golfcam.app.data.ssh

import com.golfcam.app.domain.CameraDevice

class ManualSshTester(private val transport: CameraTransport) {
    data class Result(
        val command: SshCommandResult,
        val crypto: SshCryptoDiagnostics?,
        val negotiatedKex: String?
    )

    suspend fun test(
        device: CameraDevice,
        onAuthenticated: (SshCryptoDiagnostics?, String?) -> Unit = { _, _ -> }
    ): Result =
        transport.open(device).use { session ->
            onAuthenticated(session.cryptoDiagnostics, session.negotiatedKex)
            Result(
                command = session.execute("hostname", 15),
                crypto = session.cryptoDiagnostics,
                negotiatedKex = session.negotiatedKex
            )
        }
}
