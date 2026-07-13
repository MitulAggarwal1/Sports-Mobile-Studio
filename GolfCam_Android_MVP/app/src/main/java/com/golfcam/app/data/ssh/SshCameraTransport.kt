package com.golfcam.app.data.ssh

import android.util.Base64
import com.golfcam.app.domain.CameraDevice
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import net.schmizz.sshj.SSHClient
import net.schmizz.sshj.DefaultConfig
import net.schmizz.sshj.common.Buffer
import net.schmizz.sshj.transport.verification.HostKeyVerifier
import java.io.File
import java.net.InetAddress
import java.security.MessageDigest
import java.security.PublicKey
import java.util.concurrent.TimeUnit

class SshCameraTransport(
    private val privateKeyStore: PrivateKeyStore,
    private val hostKeyStore: HostKeyStore
) : CameraTransport {
    override suspend fun open(device: CameraDevice): CameraTransportSession = withContext(Dispatchers.IO) {
        if (!privateKeyStore.isConfigured()) throw SshKeyNotConfiguredException()
        runCatching { InetAddress.getByName(device.host) }.getOrElse {
            throw IllegalStateException(
                "Could not reach the discovered camera address. Confirm the phone and cameras are on the same network, then retry discovery.",
                it
            )
        }
        SshCryptoProvider.prepare()
        val config = DefaultConfig()
        val cryptoDiagnostics = SshCryptoProvider.configure(config)
        val client = SSHClient(config)
        var negotiatedKex: String? = null
        client.transport.addAlgorithmsVerifier { algorithms ->
            negotiatedKex = algorithms.keyExchangeAlgorithm
            true
        }
        client.apply {
            connectTimeout = 15_000
            timeout = 120_000
        }
        var observedFingerprint: String? = null
        var keyChanged = false
        client.addHostKeyVerifier(object : HostKeyVerifier {
            override fun verify(hostname: String, port: Int, key: PublicKey): Boolean {
                val fingerprint = fingerprint(key)
                observedFingerprint = fingerprint
                val approved = hostKeyStore.approvedFingerprint(device.id)
                keyChanged = approved != null && approved != fingerprint
                return approved == fingerprint
            }

            override fun findExistingAlgorithms(hostname: String, port: Int): MutableList<String> =
                mutableListOf()
        })
        try {
            client.connect(device.host, device.port)
        } catch (error: Throwable) {
            client.close()
            if (keyChanged) throw HostKeyChangedException(device.displayName)
            observedFingerprint?.let {
                throw HostKeyConfirmationRequiredException(device.id, device.host, it)
            }
            throw error
        }
        try {
            privateKeyStore.withDecryptedFile { keyFile ->
                client.authPublickey(device.username, client.loadKeys(keyFile.absolutePath))
            }
        } catch (error: Throwable) {
            client.close()
            throw IllegalStateException("SSH authentication failed for ${device.displayName}. Check the imported private key.", error)
        }
        SshCameraSession(device, client, cryptoDiagnostics, negotiatedKex)
    }

    private fun fingerprint(key: PublicKey): String {
        val sshPublicKeyBlob = Buffer.PlainBuffer().putPublicKey(key).compactData
        val digest = MessageDigest.getInstance("SHA-256").digest(sshPublicKeyBlob)
        return "SHA256:" + Base64.encodeToString(digest, Base64.NO_WRAP or Base64.NO_PADDING)
    }
}

private class SshCameraSession(
    override val device: CameraDevice,
    private val client: SSHClient,
    override val cryptoDiagnostics: SshCryptoDiagnostics,
    override val negotiatedKex: String?
) : CameraTransportSession {
    override suspend fun execute(command: String, timeoutSeconds: Long): SshCommandResult =
        withContext(Dispatchers.IO) {
            val started = System.currentTimeMillis()
            client.startSession().use { session ->
                session.exec(command).use { running ->
                    coroutineScope {
                        val stdout = async(Dispatchers.IO) { running.inputStream.bufferedReader().readText() }
                        val stderr = async(Dispatchers.IO) { running.errorStream.bufferedReader().readText() }
                        running.join(timeoutSeconds, TimeUnit.SECONDS)
                        if (running.exitStatus == null) {
                            running.close()
                            error("SSH command timed out after $timeoutSeconds seconds.")
                        }
                        SshCommandResult(
                            running.exitStatus,
                            stdout.await(),
                            stderr.await(),
                            System.currentTimeMillis() - started
                        )
                    }
                }
            }
        }

    override suspend fun download(remotePath: String, destinationPart: File) =
        withContext(Dispatchers.IO) {
            destinationPart.parentFile?.mkdirs()
            client.newSFTPClient().use { sftp ->
                sftp.get(remotePath, destinationPart.absolutePath)
            }
        }

    override fun close() {
        runCatching { client.disconnect() }
        runCatching { client.close() }
    }
}
