package com.golfcam.app.ui.screens

import com.golfcam.app.data.ApiResult
import com.golfcam.app.data.CameraConfig
import com.golfcam.app.data.CameraConfigRepository
import com.golfcam.app.data.CameraRecordingConfig
import com.golfcam.app.data.StatusResponse
import com.golfcam.app.data.UpdateCameraConfigResponse
import com.golfcam.app.domain.CameraRole
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class CameraSetupStateTest {
    @Test
    fun twelveMbpsDisplayPersistsAsBitsPerSecond() {
        val draft = CameraConfigDraft.from(config())

        assertEquals("12", draft.bitrateMbps)
        assertEquals(12_000_000L, draft.toCameraConfig().recording.bitrate)
    }

    @Test
    fun autoExposureSerializesNullShutter() {
        val draft = CameraConfigDraft.from(config(shutterUs = 2_000)).copy(
            exposureMode = ExposureMode.AUTO
        )

        assertNull(draft.toCameraConfig().recording.shutterUs)
    }

    @Test
    fun manualExposureSerializesPositiveShutter() {
        val draft = CameraConfigDraft.from(config()).copy(
            exposureMode = ExposureMode.MANUAL,
            manualShutterUs = "4000"
        )

        assertEquals(4_000L, draft.toCameraConfig().recording.shutterUs)
    }

    @Test
    fun faceAndDtlDraftsRemainIndependent() = runTest {
        val repository = FakeRepository(
            configs = mutableMapOf(
                CameraRole.FACE to config(bitrate = 12_000_000),
                CameraRole.DTL to config(bitrate = 8_000_000)
            )
        )
        val controller = CameraSetupController(this, repository)
        controller.loadAll()
        advanceUntilIdle()

        controller.setBitrate(CameraRole.FACE, "16")

        assertEquals("16", controller.state.value.camera(CameraRole.FACE).draft?.bitrateMbps)
        assertEquals("8", controller.state.value.camera(CameraRole.DTL).draft?.bitrateMbps)
        assertTrue(controller.state.value.camera(CameraRole.FACE).dirty)
        assertFalse(controller.state.value.camera(CameraRole.DTL).dirty)
    }

    @Test
    fun failedFaceLoadDoesNotBreakDtl() = runTest {
        val repository = FakeRepository(
            configs = mutableMapOf(CameraRole.DTL to config()),
            loadFailures = mapOf(CameraRole.FACE to IOException("face offline"))
        )
        val controller = CameraSetupController(this, repository)

        controller.loadAll()
        advanceUntilIdle()

        assertEquals(false, controller.state.value.camera(CameraRole.FACE).connected)
        assertEquals("face offline", controller.state.value.camera(CameraRole.FACE).error)
        assertEquals(true, controller.state.value.camera(CameraRole.DTL).connected)
        assertEquals(config(), controller.state.value.camera(CameraRole.DTL).savedConfig)
    }

    @Test
    fun failedDtlLoadDoesNotBreakFace() = runTest {
        val repository = FakeRepository(
            configs = mutableMapOf(CameraRole.FACE to config()),
            loadFailures = mapOf(CameraRole.DTL to IOException("dtl offline"))
        )
        val controller = CameraSetupController(this, repository)

        controller.loadAll()
        advanceUntilIdle()

        assertEquals(true, controller.state.value.camera(CameraRole.FACE).connected)
        assertEquals(config(), controller.state.value.camera(CameraRole.FACE).savedConfig)
        assertEquals(false, controller.state.value.camera(CameraRole.DTL).connected)
        assertEquals("dtl offline", controller.state.value.camera(CameraRole.DTL).error)
    }

    @Test
    fun http409RetainsUnsavedChanges() = runTest {
        val repository = FakeRepository(
            putResults = mutableMapOf(CameraRole.FACE to ApiResult(409, null))
        )
        val controller = loadedController(repository)
        controller.setBitrate(CameraRole.FACE, "14")

        controller.save(CameraRole.FACE)
        advanceUntilIdle()

        val state = controller.state.value.camera(CameraRole.FACE)
        assertTrue(state.dirty)
        assertEquals("14", state.draft?.bitrateMbps)
        assertTrue(state.busy)
        assertTrue(state.error.orEmpty().contains("recording or processing"))
    }

    @Test
    fun http400RetainsUnsavedChangesAndShowsBackendMessage() = runTest {
        val repository = FakeRepository(
            putResults = mutableMapOf(
                CameraRole.FACE to ApiResult(
                    400,
                    null,
                    """{"message":"bitrate is invalid"}"""
                )
            )
        )
        val controller = loadedController(repository)
        controller.setBitrate(CameraRole.FACE, "14")

        controller.save(CameraRole.FACE)
        advanceUntilIdle()

        val state = controller.state.value.camera(CameraRole.FACE)
        assertTrue(state.dirty)
        assertEquals("14", state.draft?.bitrateMbps)
        assertEquals("bitrate is invalid", state.error)
    }

    @Test
    fun successfulPutClearsDirtyStateAndUsesCanonicalResponse() = runTest {
        val canonical = config(bitrate = 13_500_000)
        val repository = FakeRepository(
            putResults = mutableMapOf(
                CameraRole.FACE to ApiResult(
                    200,
                    UpdateCameraConfigResponse(true, canonical)
                )
            )
        )
        val controller = loadedController(repository)
        controller.setBitrate(CameraRole.FACE, "13.5")

        controller.save(CameraRole.FACE)
        advanceUntilIdle()

        val state = controller.state.value.camera(CameraRole.FACE)
        assertFalse(state.dirty)
        assertEquals(canonical, state.savedConfig)
        assertEquals("13.5", state.draft?.bitrateMbps)
        assertEquals("Settings saved", state.confirmation)
    }

    @Test
    fun recommendedSettingsPopulateWithoutSaving() = runTest {
        val original = config(
            bitrate = 7_000_000,
            shutterUs = 2_000,
            denoise = "custom_denoise",
            minimumFileSize = 222_222
        ).copy(
            recording = config().recording.copy(
                width = 640,
                height = 480,
                fps = 24,
                bitrate = 7_000_000,
                sensorMode = "640:480:8",
                shutterUs = 2_000,
                denoise = "custom_denoise",
                autofocusMode = "custom_focus",
                minimumValidFileSize = 222_222
            )
        )
        val repository = FakeRepository(
            configs = mutableMapOf(
                CameraRole.FACE to original,
                CameraRole.DTL to config()
            )
        )
        val controller = loadedController(repository)

        controller.restoreRecommended(CameraRole.FACE)

        val state = controller.state.value.camera(CameraRole.FACE)
        val recommended = state.draft!!.toCameraConfig().recording
        assertTrue(state.dirty)
        assertEquals(1280, recommended.width)
        assertEquals(720, recommended.height)
        assertEquals(30, recommended.fps)
        assertEquals(12_000_000L, recommended.bitrate)
        assertEquals("2304:1296:10", recommended.sensorMode)
        assertNull(recommended.shutterUs)
        assertEquals("auto", recommended.autofocusMode)
        assertEquals("custom_denoise", recommended.denoise)
        assertEquals(222_222L, recommended.minimumValidFileSize)
        assertTrue(repository.putRequests.isEmpty())
    }

    @Test
    fun hiddenFieldsSurviveEditAndSaveRoundTrip() = runTest {
        val original = config(denoise = "keep_me", minimumFileSize = 345_678)
        val repository = FakeRepository(
            configs = mutableMapOf(
                CameraRole.FACE to original,
                CameraRole.DTL to config()
            ),
            echoSuccessfulPuts = true
        )
        val controller = loadedController(repository)
        controller.setBitrate(CameraRole.FACE, "15")

        controller.save(CameraRole.FACE)
        advanceUntilIdle()

        val sent = repository.putRequests.single().second.recording
        assertEquals("keep_me", sent.denoise)
        assertEquals(345_678L, sent.minimumValidFileSize)
    }

    private suspend fun kotlinx.coroutines.test.TestScope.loadedController(
        repository: FakeRepository
    ): CameraSetupController {
        val controller = CameraSetupController(this, repository)
        controller.loadAll()
        advanceUntilIdle()
        return controller
    }

    private class FakeRepository(
        private val configs: MutableMap<CameraRole, CameraConfig> = mutableMapOf(
            CameraRole.FACE to config(),
            CameraRole.DTL to config()
        ),
        private val loadFailures: Map<CameraRole, Throwable> = emptyMap(),
        private val putResults: MutableMap<
            CameraRole,
            ApiResult<UpdateCameraConfigResponse>
        > = mutableMapOf(),
        private val echoSuccessfulPuts: Boolean = false
    ) : CameraConfigRepository {
        val putRequests = mutableListOf<Pair<CameraRole, CameraConfig>>()

        override suspend fun getConfig(role: CameraRole): ApiResult<CameraConfig> {
            loadFailures[role]?.let { throw it }
            return ApiResult(200, configs[role])
        }

        override suspend fun putConfig(
            role: CameraRole,
            config: CameraConfig
        ): ApiResult<UpdateCameraConfigResponse> {
            putRequests += role to config
            if (echoSuccessfulPuts) {
                configs[role] = config
                return ApiResult(200, UpdateCameraConfigResponse(true, config))
            }
            return putResults[role]
                ?: ApiResult(200, UpdateCameraConfigResponse(true, config))
        }

        override suspend fun getStatus(role: CameraRole) = ApiResult(
            200,
            StatusResponse(
                role = if (role == CameraRole.FACE) "face" else "dtl",
                state = "ready",
                ready = true
            )
        )
    }

    companion object {
        private fun config(
            bitrate: Long = 12_000_000,
            shutterUs: Long? = null,
            denoise: String = "cdn_off",
            minimumFileSize: Long = 100_000
        ) = CameraConfig(
            CameraRecordingConfig(
                width = 1280,
                height = 720,
                fps = 30,
                bitrate = bitrate,
                sensorMode = "2304:1296:10",
                shutterUs = shutterUs,
                denoise = denoise,
                autofocusMode = "auto",
                minimumValidFileSize = minimumFileSize
            )
        )
    }
}
