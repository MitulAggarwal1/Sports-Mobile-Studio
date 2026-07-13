package com.golfcam.app.data.ssh

import android.os.Build
import net.schmizz.sshj.Config
import net.schmizz.sshj.common.SecurityUtils
import org.bouncycastle.jce.provider.BouncyCastleProvider
import java.security.Security
import javax.crypto.KeyAgreement

data class SshCryptoDiagnostics(
    val androidApiLevel: Int,
    val selectedProvider: String,
    val providerClass: String,
    val providerVersion: String,
    val x25519Available: Boolean,
    val configuredKex: List<String>
)

object SshCryptoProvider {
    private val lock = Any()
    @Volatile private var initialized = false
    @Volatile private var providerDescription = ""
    @Volatile private var providerClass = ""
    @Volatile private var providerVersion = ""
    @Volatile private var x25519Available = false
    @Volatile private var lastDiagnostics: SshCryptoDiagnostics? = null

    fun prepare() {
        ensureBundledProvider()
    }

    fun configure(config: Config): SshCryptoDiagnostics {
        ensureBundledProvider()
        if (!x25519Available) {
            config.keyExchangeFactories = config.keyExchangeFactories.filterNot { factory ->
                val name = factory.name.lowercase()
                name.contains("curve25519") || name.contains("x25519") || name.contains("sntrup")
            }
        }
        return SshCryptoDiagnostics(
            androidApiLevel = Build.VERSION.SDK_INT,
            selectedProvider = providerDescription,
            providerClass = providerClass,
            providerVersion = providerVersion,
            x25519Available = x25519Available,
            configuredKex = config.keyExchangeFactories.map { it.name }
        ).also { lastDiagnostics = it }
    }

    fun diagnostics(): SshCryptoDiagnostics? = lastDiagnostics

    private fun ensureBundledProvider() {
        if (initialized) return
        synchronized(lock) {
            if (initialized) return
            val bundled = BouncyCastleProvider()
            val registered = Security.getProvider(BouncyCastleProvider.PROVIDER_NAME)
            if (registered == null ||
                registered.javaClass.name != bundled.javaClass.name ||
                registered.version != bundled.version
            ) {
                Security.removeProvider(BouncyCastleProvider.PROVIDER_NAME)
                check(Security.insertProviderAt(bundled, 1) > 0) {
                    "Could not register the bundled Bouncy Castle provider."
                }
            }
            val selected = checkNotNull(Security.getProvider(BouncyCastleProvider.PROVIDER_NAME))
            SecurityUtils.setRegisterBouncyCastle(false)
            SecurityUtils.setSecurityProvider(BouncyCastleProvider.PROVIDER_NAME)
            providerDescription = "${selected.name} ${selected.version}"
            providerClass = selected.javaClass.name
            providerVersion = selected.version.toString()
            x25519Available = runCatching {
                KeyAgreement.getInstance("X25519", selected).provider == selected
            }.getOrDefault(false)
            initialized = true
        }
    }
}
