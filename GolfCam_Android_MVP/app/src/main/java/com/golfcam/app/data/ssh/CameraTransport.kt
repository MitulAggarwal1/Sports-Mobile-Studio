package com.golfcam.app.data.ssh

import com.golfcam.app.domain.CameraDevice
import java.io.Closeable
import java.io.File

interface CameraTransport {
    suspend fun open(device: CameraDevice): CameraTransportSession
}

interface CameraTransportSession : Closeable {
    val device: CameraDevice
    val cryptoDiagnostics: SshCryptoDiagnostics? get() = null
    val negotiatedKex: String? get() = null
    suspend fun execute(command: String, timeoutSeconds: Long): SshCommandResult
    suspend fun download(remotePath: String, destinationPart: File)
}
