package com.golfcam.app.data.settings

import android.content.Context
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.golfCamDataStore by preferencesDataStore("golfcam_settings")

class SettingsRepository(private val context: Context) {
    val settings: Flow<GolfCamSettings> = context.golfCamDataStore.data.map { p ->
        GolfCamSettings(
            operatingMode = runCatching {
                OperatingMode.valueOf(p[Keys.MODE] ?: OperatingMode.DEMO.name)
            }.getOrDefault(OperatingMode.DEMO),
            face = CameraEndpoint(
                p[Keys.FACE_HOST] ?: "",
                p[Keys.FACE_PORT] ?: 22,
                p[Keys.FACE_USER] ?: "golf",
                p[Keys.FACE_MANUAL_HOST] ?: ""
            ),
            dtl = CameraEndpoint(
                p[Keys.DTL_HOST] ?: "",
                p[Keys.DTL_PORT] ?: 22,
                p[Keys.DTL_USER] ?: "golf",
                p[Keys.DTL_MANUAL_HOST] ?: ""
            ),
            recordingDurationSeconds = (p[Keys.DURATION] ?: 10).coerceIn(3, 60)
        )
    }

    suspend fun save(value: GolfCamSettings) {
        context.golfCamDataStore.edit { p ->
            p[Keys.MODE] = value.operatingMode.name
            value.face.host.trim().takeIf { it.isNotBlank() }?.let { p[Keys.FACE_HOST] = it }
            p[Keys.FACE_PORT] = value.face.port
            p[Keys.FACE_USER] = value.face.username.trim()
            if (value.face.manualHost.isBlank()) p.remove(Keys.FACE_MANUAL_HOST)
            else p[Keys.FACE_MANUAL_HOST] = value.face.manualHost.trim()
            value.dtl.host.trim().takeIf { it.isNotBlank() }?.let { p[Keys.DTL_HOST] = it }
            p[Keys.DTL_PORT] = value.dtl.port
            p[Keys.DTL_USER] = value.dtl.username.trim()
            if (value.dtl.manualHost.isBlank()) p.remove(Keys.DTL_MANUAL_HOST)
            else p[Keys.DTL_MANUAL_HOST] = value.dtl.manualHost.trim()
            p[Keys.DURATION] = value.recordingDurationSeconds
        }
    }

    suspend fun restoreDefaults() {
        context.golfCamDataStore.edit { it.clear() }
    }

    suspend fun cacheDiscoveredAddresses(faceIp: String, dtlIp: String) {
        context.golfCamDataStore.edit { p ->
            p[Keys.FACE_HOST] = faceIp
            p[Keys.DTL_HOST] = dtlIp
        }
    }

    suspend fun clearCachedAddresses() {
        context.golfCamDataStore.edit { p ->
            p.remove(Keys.FACE_HOST)
            p.remove(Keys.DTL_HOST)
        }
    }

    private object Keys {
        val MODE = stringPreferencesKey("mode")
        val FACE_HOST = stringPreferencesKey("face_host")
        val FACE_PORT = intPreferencesKey("face_port")
        val FACE_USER = stringPreferencesKey("face_user")
        val FACE_MANUAL_HOST = stringPreferencesKey("face_manual_host")
        val DTL_HOST = stringPreferencesKey("dtl_host")
        val DTL_PORT = intPreferencesKey("dtl_port")
        val DTL_USER = stringPreferencesKey("dtl_user")
        val DTL_MANUAL_HOST = stringPreferencesKey("dtl_manual_host")
        val DURATION = intPreferencesKey("duration")
    }
}
