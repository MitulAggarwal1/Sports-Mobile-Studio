package com.golfcam.app.data.settings

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import com.golfcam.app.data.CameraUrls
import com.golfcam.app.domain.CameraRole
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsRepositoryOnboardingResetTest {
    @Test
    fun debugResetClearsOnlyAndroidMembershipAndCachedRoleMappingsWithoutPiCalls() = runTest {
        val dataStore = InMemoryPreferencesDataStore()
        val repository = SettingsRepository.using(dataStore)
        val savedSettings = GolfCamSettings(
            operatingMode = OperatingMode.REST,
            face = CameraEndpoint("http://10.0.0.11:8080", 90),
            dtl = CameraEndpoint("http://10.0.0.12:8080", 90),
            recordingDurationSeconds = 12
        )
        val membership = GolfCamSystemMembership(
            GolfCamSystemMember("GC-A001", CameraRole.FACE, "http://10.0.0.11:8080"),
            GolfCamSystemMember("GC-A002", CameraRole.DTL, "http://10.0.0.12:8080")
        )
        repository.save(savedSettings)
        repository.saveSystemMembership(membership)
        repository.saveCachedCameraUrls(
            CameraUrls("http://10.0.0.11:8080", "http://10.0.0.12:8080")
        )

        repository.clearGolfCamOnboardingData()

        assertTrue(repository.systemMembership.first().members.isEmpty())
        assertNull(repository.cachedCameraUrls().face)
        assertNull(repository.cachedCameraUrls().dtl)
        assertEquals(savedSettings, repository.settings.first())
    }

    private class InMemoryPreferencesDataStore : DataStore<Preferences> {
        private val mutex = Mutex()
        private val state = MutableStateFlow<Preferences>(emptyPreferences())
        override val data = state

        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
            mutex.withLock {
                transform(state.value).also { state.value = it }
            }
    }
}
