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
                p[Keys.FACE_HOST] ?: "golfcam1.local",
                p[Keys.FACE_PORT] ?: 22,
                p[Keys.FACE_USER] ?: "golf"
            ),
            dtl = CameraEndpoint(
                p[Keys.DTL_HOST] ?: "golfcam2.local",
                p[Keys.DTL_PORT] ?: 22,
                p[Keys.DTL_USER] ?: "golf"
            ),
            recordingDurationSeconds = (p[Keys.DURATION] ?: 10).coerceIn(3, 60)
        )
    }

    suspend fun save(value: GolfCamSettings) {
        context.golfCamDataStore.edit { p ->
            p[Keys.MODE] = value.operatingMode.name
            p[Keys.FACE_HOST] = value.face.host.trim()
            p[Keys.FACE_PORT] = value.face.port
            p[Keys.FACE_USER] = value.face.username.trim()
            p[Keys.DTL_HOST] = value.dtl.host.trim()
            p[Keys.DTL_PORT] = value.dtl.port
            p[Keys.DTL_USER] = value.dtl.username.trim()
            p[Keys.DURATION] = value.recordingDurationSeconds
        }
    }

    suspend fun restoreDefaults() {
        context.golfCamDataStore.edit { it.clear() }
    }

    private object Keys {
        val MODE = stringPreferencesKey("mode")
        val FACE_HOST = stringPreferencesKey("face_host")
        val FACE_PORT = intPreferencesKey("face_port")
        val FACE_USER = stringPreferencesKey("face_user")
        val DTL_HOST = stringPreferencesKey("dtl_host")
        val DTL_PORT = intPreferencesKey("dtl_port")
        val DTL_USER = stringPreferencesKey("dtl_user")
        val DURATION = intPreferencesKey("duration")
    }
}
