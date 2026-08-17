package com.golfcam.app.data.settings

import android.content.Context
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import com.golfcam.app.data.CameraUrls
import com.golfcam.app.domain.CameraRole
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.golfCamDataStore by preferencesDataStore("golfcam_settings")

class SettingsRepository(private val context: Context) {
    val settings: Flow<GolfCamSettings> = context.golfCamDataStore.data.map { p ->
        GolfCamSettings(
            operatingMode = runCatching {
                OperatingMode.valueOf(p[Keys.MODE] ?: OperatingMode.DEMO.name)
            }.getOrDefault(OperatingMode.DEMO),
            face = CameraEndpoint(
                normalizeBaseUrl(p[Keys.FACE_URL] ?: GolfCamSettings.DEFAULT_FACE_URL),
                normalizePreviewRotation(p[Keys.FACE_PREVIEW_ROTATION] ?: 90)
            ),
            dtl = CameraEndpoint(
                normalizeBaseUrl(p[Keys.DTL_URL] ?: GolfCamSettings.DEFAULT_DTL_URL),
                normalizePreviewRotation(p[Keys.DTL_PREVIEW_ROTATION] ?: 90)
            ),
            recordingDurationSeconds = (p[Keys.DURATION] ?: 10).coerceIn(3, 30)
        )
    }

    val systemMembership: Flow<GolfCamSystemMembership> =
        context.golfCamDataStore.data.map(::membershipFrom)

    suspend fun save(value: GolfCamSettings) {
        context.golfCamDataStore.edit { p ->
            p[Keys.MODE] = value.operatingMode.name
            p[Keys.FACE_URL] = normalizeBaseUrl(value.face.baseUrl)
            p[Keys.DTL_URL] = normalizeBaseUrl(value.dtl.baseUrl)
            p[Keys.FACE_PREVIEW_ROTATION] = normalizePreviewRotation(
                value.face.previewRotationDegrees
            )
            p[Keys.DTL_PREVIEW_ROTATION] = normalizePreviewRotation(
                value.dtl.previewRotationDegrees
            )
            p[Keys.DURATION] = value.recordingDurationSeconds.coerceIn(3, 30)
        }
    }

    suspend fun restoreDefaults() {
        context.golfCamDataStore.edit { it.clear() }
    }

    suspend fun cachedCameraUrls(): CameraUrls {
        val preferences = context.golfCamDataStore.data.first()
        return CameraUrls(
            face = preferences[Keys.CACHED_FACE_URL]?.let(::normalizeBaseUrl),
            dtl = preferences[Keys.CACHED_DTL_URL]?.let(::normalizeBaseUrl)
        )
    }

    suspend fun saveCachedCameraUrls(value: CameraUrls) {
        context.golfCamDataStore.edit { preferences ->
            value.face?.let { preferences[Keys.CACHED_FACE_URL] = normalizeBaseUrl(it) }
            value.dtl?.let { preferences[Keys.CACHED_DTL_URL] = normalizeBaseUrl(it) }
        }
    }

    suspend fun saveSystemMembership(value: GolfCamSystemMembership) {
        context.golfCamDataStore.edit { preferences ->
            writeMember(
                preferences, value.camera1,
                Keys.CAMERA_1_ID, Keys.CAMERA_1_ROLE, Keys.CAMERA_1_URL
            )
            writeMember(
                preferences, value.camera2,
                Keys.CAMERA_2_ID, Keys.CAMERA_2_ROLE, Keys.CAMERA_2_URL
            )
        }
    }

    private object Keys {
        val MODE = stringPreferencesKey("mode_v2")
        val FACE_URL = stringPreferencesKey("face_base_url")
        val DTL_URL = stringPreferencesKey("dtl_base_url")
        val DURATION = intPreferencesKey("duration")
        val FACE_PREVIEW_ROTATION = intPreferencesKey("face_preview_rotation")
        val DTL_PREVIEW_ROTATION = intPreferencesKey("dtl_preview_rotation")
        val CACHED_FACE_URL = stringPreferencesKey("cached_face_rest_url")
        val CACHED_DTL_URL = stringPreferencesKey("cached_dtl_rest_url")
        val CAMERA_1_ID = stringPreferencesKey("system_camera_1_device_id")
        val CAMERA_1_ROLE = stringPreferencesKey("system_camera_1_role")
        val CAMERA_1_URL = stringPreferencesKey("system_camera_1_base_url")
        val CAMERA_2_ID = stringPreferencesKey("system_camera_2_device_id")
        val CAMERA_2_ROLE = stringPreferencesKey("system_camera_2_role")
        val CAMERA_2_URL = stringPreferencesKey("system_camera_2_base_url")
    }

    private fun membershipFrom(p: Preferences) = GolfCamSystemMembership(
        camera1 = readMember(p, Keys.CAMERA_1_ID, Keys.CAMERA_1_ROLE, Keys.CAMERA_1_URL),
        camera2 = readMember(p, Keys.CAMERA_2_ID, Keys.CAMERA_2_ROLE, Keys.CAMERA_2_URL)
    )

    private fun readMember(
        p: Preferences,
        idKey: Preferences.Key<String>,
        roleKey: Preferences.Key<String>,
        urlKey: Preferences.Key<String>
    ): GolfCamSystemMember? {
        val deviceId = p[idKey] ?: return null
        val baseUrl = p[urlKey] ?: return null
        val role = p[roleKey]?.let { runCatching { CameraRole.valueOf(it) }.getOrNull() }
        return GolfCamSystemMember(deviceId, role, normalizeBaseUrl(baseUrl))
    }

    private fun writeMember(
        p: MutablePreferences,
        member: GolfCamSystemMember?,
        idKey: Preferences.Key<String>,
        roleKey: Preferences.Key<String>,
        urlKey: Preferences.Key<String>
    ) {
        if (member == null) {
            p.remove(idKey); p.remove(roleKey); p.remove(urlKey)
        } else {
            p[idKey] = member.deviceId
            member.role?.let { p[roleKey] = it.name } ?: p.remove(roleKey)
            p[urlKey] = normalizeBaseUrl(member.baseUrl)
        }
    }
}

private fun normalizePreviewRotation(value: Int): Int =
    value.takeIf { it in CameraEndpoint.PREVIEW_ROTATIONS } ?: 90

fun normalizeBaseUrl(value: String): String {
    val trimmed = value.trim()
    require(trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
        "Camera URL must start with http:// or https://"
    }
    return trimmed.trimEnd('/')
}
