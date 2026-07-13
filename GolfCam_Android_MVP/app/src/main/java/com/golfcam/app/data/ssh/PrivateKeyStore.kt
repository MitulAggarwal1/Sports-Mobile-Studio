package com.golfcam.app.data.ssh

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class PrivateKeyStore(private val context: Context) {
    private val encryptedFile = File(context.filesDir, "secure/ssh_identity.enc")

    fun isConfigured(): Boolean = encryptedFile.isFile && encryptedFile.length() > 16

    fun import(keyBytes: ByteArray) {
        require(keyBytes.size in 64..64_000) { "The selected file does not look like an SSH private key." }
        val textPrefix = keyBytes.take(80).toByteArray().toString(Charsets.UTF_8)
        require(textPrefix.contains("PRIVATE KEY")) { "Select an OpenSSH private key, not the .pub file." }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val encrypted = cipher.doFinal(keyBytes)
        encryptedFile.parentFile?.mkdirs()
        encryptedFile.outputStream().use {
            it.write(cipher.iv.size)
            it.write(cipher.iv)
            it.write(encrypted)
        }
        keyBytes.fill(0)
    }

    fun withDecryptedFile(block: (File) -> Unit) {
        if (!isConfigured()) throw SshKeyNotConfiguredException()
        val bytes = encryptedFile.readBytes()
        val ivSize = bytes.first().toInt()
        require(ivSize in 12..16) { "Stored SSH key is invalid." }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(
            Cipher.DECRYPT_MODE,
            getOrCreateKey(),
            GCMParameterSpec(128, bytes.copyOfRange(1, 1 + ivSize))
        )
        val clear = cipher.doFinal(bytes.copyOfRange(1 + ivSize, bytes.size))
        val temporary = File.createTempFile("golfcam_identity_", ".key", context.cacheDir)
        try {
            temporary.writeBytes(clear)
            block(temporary)
        } finally {
            clear.fill(0)
            temporary.delete()
        }
    }

    fun remove() {
        encryptedFile.delete()
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        if (store.containsAlias(KEY_ALIAS)) store.deleteEntry(KEY_ALIAS)
    }

    private fun getOrCreateKey(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(
                KeyGenParameterSpec.Builder(
                    KEY_ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
                ).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .build()
            )
            generateKey()
        }
    }

    private companion object {
        const val KEY_ALIAS = "golfcam_ssh_key_encryption"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}
