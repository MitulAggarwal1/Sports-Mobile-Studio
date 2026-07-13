package com.golfcam.app.data.ssh

import android.content.Context

class HostKeyStore(context: Context) {
    private val preferences = context.getSharedPreferences("ssh_host_keys", Context.MODE_PRIVATE)

    fun approvedFingerprint(deviceId: String): String? =
        preferences.getString(deviceId, null)

    fun approve(deviceId: String, fingerprint: String) {
        preferences.edit().putString(deviceId, fingerprint).apply()
    }

    fun clear() = preferences.edit().clear().apply()
}
