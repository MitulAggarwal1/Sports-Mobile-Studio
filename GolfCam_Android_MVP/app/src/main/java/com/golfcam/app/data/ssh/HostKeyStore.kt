package com.golfcam.app.data.ssh

import android.content.Context

class HostKeyStore(context: Context) {
    private val preferences = context.getSharedPreferences("ssh_host_keys", Context.MODE_PRIVATE)

    fun approvedFingerprint(host: String, port: Int): String? =
        preferences.getString(key(host, port), null)

    fun approve(host: String, port: Int, fingerprint: String) {
        preferences.edit().putString(key(host, port), fingerprint).apply()
    }

    fun clear() = preferences.edit().clear().apply()

    private fun key(host: String, port: Int) = "${host.lowercase()}:$port"
}
