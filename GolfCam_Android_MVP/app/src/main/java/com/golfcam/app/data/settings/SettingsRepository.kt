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
                normalizeBaseUrl(p[Keys.FACE_URL] ?: GolfCamSettings.DEFAULT_FACE_URL)
            ),
            dtl = CameraEndpoint(
                normalizeBaseUrl(p[Keys.DTL_URL] ?: GolfCamSettings.DEFAULT_DTL_URL)
            ),
            recordingDurationSeconds = (p[Keys.DURATION] ?: 10).coerceIn(3, 30)
        )
    }

    suspend fun save(value: GolfCamSettings) {
        context.golfCamDataStore.edit { p ->
            p[Keys.MODE] = value.operatingMode.name
            p[Keys.FACE_URL] = normalizeBaseUrl(value.face.baseUrl)
            p[Keys.DTL_URL] = normalizeBaseUrl(value.dtl.baseUrl)
            p[Keys.DURATION] = value.recordingDurationSeconds.coerceIn(3, 30)
        }
    }

    suspend fun restoreDefaults() {
        context.golfCamDataStore.edit { it.clear() }
    }

    private object Keys {
        val MODE = stringPreferencesKey("mode_v2")
        val FACE_URL = stringPreferencesKey("face_base_url")
        val DTL_URL = stringPreferencesKey("dtl_base_url")
        val DURATION = intPreferencesKey("duration")
    }
}

fun normalizeBaseUrl(value: String): String {
    val trimmed = value.trim()
    require(trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
        "Camera URL must start with http:// or https://"
    }
    return trimmed.trimEnd('/')
}
