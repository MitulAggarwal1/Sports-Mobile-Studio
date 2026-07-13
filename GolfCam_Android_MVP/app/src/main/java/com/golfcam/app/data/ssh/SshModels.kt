package com.golfcam.app.data.ssh

data class SshCommandResult(
    val exitCode: Int,
    val stdout: String,
    val stderr: String,
    val durationMs: Long
)

class SshKeyNotConfiguredException :
    IllegalStateException("SSH key not configured. Import your private key in Settings.")

class HostKeyConfirmationRequiredException(
    val deviceId: String,
    val host: String,
    val fingerprint: String
) : SecurityException("Confirm the SSH host key for $host in Settings.")

class HostKeyChangedException(val deviceName: String) :
    SecurityException("The SSH host key for $deviceName has changed. Connection was blocked.")
