package com.golfcam.app.ui.screens

import com.golfcam.app.data.ApiResult
import com.golfcam.app.data.CameraApiErrorResponse
import com.golfcam.app.data.CameraConfig
import com.golfcam.app.data.CameraConfigRepository
import com.golfcam.app.data.CameraRecordingConfig
import com.golfcam.app.data.golfCamMoshi
import com.golfcam.app.domain.CameraRole
import com.squareup.moshi.JsonDataException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.math.BigDecimal
import java.math.RoundingMode
import java.net.SocketTimeoutException

enum class ExposureMode { AUTO, MANUAL }

data class CameraConfigDraft(
    val template: CameraConfig,
    val bitrateMbps: String,
    val exposureMode: ExposureMode,
    val manualShutterUs: String
) {
    fun toCameraConfig(): CameraConfig {
        val bitrate = try {
            BigDecimal(bitrateMbps.trim())
                .multiply(BITS_PER_MEGABIT)
                .setScale(0, RoundingMode.UNNECESSARY)
                .longValueExact()
        } catch (_: ArithmeticException) {
            throw IllegalArgumentException("Bitrate must be a positive number in Mbps.")
        } catch (_: NumberFormatException) {
            throw IllegalArgumentException("Bitrate must be a positive number in Mbps.")
        }
        require(bitrate > 0) { "Bitrate must be a positive number in Mbps." }

        val shutterUs = when (exposureMode) {
            ExposureMode.AUTO -> null
            ExposureMode.MANUAL -> manualShutterUs.trim().toLongOrNull()?.takeIf { it > 0 }
                ?: throw IllegalArgumentException(
                    "Manual shutter must be a positive whole number of microseconds."
                )
        }

        return template.copy(
            recording = template.recording.copy(
                bitrate = bitrate,
                shutterUs = shutterUs
            )
        )
    }

    fun recommended(): CameraConfigDraft = copy(
        template = template.copy(
            recording = template.recording.copy(
                width = RECOMMENDED_WIDTH,
                height = RECOMMENDED_HEIGHT,
                fps = RECOMMENDED_FPS,
                bitrate = RECOMMENDED_BITRATE,
                sensorMode = RECOMMENDED_SENSOR_MODE,
                shutterUs = null,
                autofocusMode = RECOMMENDED_AUTOFOCUS
            )
        ),
        bitrateMbps = bitrateMbps(RECOMMENDED_BITRATE),
        exposureMode = ExposureMode.AUTO
    )

    companion object {
        private val BITS_PER_MEGABIT = BigDecimal("1000000")
        private const val RECOMMENDED_WIDTH = 1280
        private const val RECOMMENDED_HEIGHT = 720
        private const val RECOMMENDED_FPS = 30
        private const val RECOMMENDED_BITRATE = 12_000_000L
        private const val RECOMMENDED_SENSOR_MODE = "2304:1296:10"
        private const val RECOMMENDED_AUTOFOCUS = "auto"

        fun from(config: CameraConfig): CameraConfigDraft {
            val shutterUs = config.recording.shutterUs
            return CameraConfigDraft(
                template = config,
                bitrateMbps = bitrateMbps(config.recording.bitrate),
                exposureMode = if (shutterUs == null) {
                    ExposureMode.AUTO
                } else {
                    ExposureMode.MANUAL
                },
                manualShutterUs = shutterUs?.toString().orEmpty()
            )
        }

        fun bitrateMbps(bitrate: Long): String = BigDecimal.valueOf(bitrate)
            .divide(BITS_PER_MEGABIT)
            .stripTrailingZeros()
            .toPlainString()
    }
}

data class CameraConfigCardState(
    val connected: Boolean? = null,
    val loading: Boolean = false,
    val saving: Boolean = false,
    val busy: Boolean = false,
    val savedConfig: CameraConfig? = null,
    val draft: CameraConfigDraft? = null,
    val forceDirty: Boolean = false,
    val error: String? = null,
    val confirmation: String? = null
) {
    val dirty: Boolean
        get() {
            val currentDraft = draft ?: return forceDirty
            val currentSavedConfig = savedConfig ?: return forceDirty
            return forceDirty ||
                runCatching { currentDraft.toCameraConfig() }.getOrNull() != currentSavedConfig
        }

    val canSave: Boolean
        get() = dirty && !loading && !saving && !busy && draft != null
}

data class CameraSetupState(
    val cameras: Map<CameraRole, CameraConfigCardState> =
        CameraRole.entries.associateWith { CameraConfigCardState() }
) {
    fun camera(role: CameraRole): CameraConfigCardState =
        cameras[role] ?: CameraConfigCardState()

    val hasUnsavedChanges: Boolean
        get() = cameras.values.any { it.dirty }
}

class CameraSetupController(
    private val scope: CoroutineScope,
    private val repository: CameraConfigRepository
) {
    private val _state = MutableStateFlow(CameraSetupState())
    val state = _state.asStateFlow()
    private val loadJobs = mutableMapOf<CameraRole, Job>()

    fun loadAll() {
        CameraRole.entries.forEach(::refresh)
    }

    fun refresh(role: CameraRole) {
        if (_state.value.camera(role).saving) return
        loadJobs.remove(role)?.cancel()
        loadJobs[role] = scope.launch {
            update(role) {
                it.copy(loading = true, error = null, confirmation = null)
            }
            try {
                val status = try {
                    repository.getStatus(role)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Throwable) {
                    null
                }
                val response = repository.getConfig(role)
                val config = response.body
                if (!response.successful) {
                    update(role) {
                        it.copy(
                            connected = response.code > 0,
                            loading = false,
                            error = httpError(response, "Could not load camera settings.")
                        )
                    }
                } else if (config == null) {
                    update(role) {
                        it.copy(
                            connected = true,
                            loading = false,
                            error = "Camera returned a malformed configuration."
                        )
                    }
                } else {
                    val statusBody = status?.body
                    val busy = status?.successful == true && (
                        statusBody?.busy == true ||
                            statusBody?.state.equals("recording", ignoreCase = true) ||
                            statusBody?.state.equals("processing", ignoreCase = true)
                        )
                    update(role) {
                        it.copy(
                            connected = true,
                            loading = false,
                            busy = busy,
                            savedConfig = config,
                            draft = CameraConfigDraft.from(config),
                            forceDirty = false,
                            error = null
                        )
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                update(role) {
                    it.copy(
                        connected = false,
                        loading = false,
                        error = connectionMessage(error)
                    )
                }
            }
        }
    }

    fun setBitrate(role: CameraRole, value: String) = edit(role) {
        copy(bitrateMbps = value)
    }

    fun setExposure(role: CameraRole, value: ExposureMode) = edit(role) {
        copy(exposureMode = value)
    }

    fun setManualShutter(role: CameraRole, value: String) = edit(role) {
        copy(manualShutterUs = value)
    }

    fun restoreRecommended(role: CameraRole) {
        update(role) { card ->
            val draft = card.draft ?: return@update card
            card.copy(
                draft = draft.recommended(),
                forceDirty = true,
                error = null,
                confirmation = null
            )
        }
    }

    fun save(role: CameraRole) {
        val card = _state.value.camera(role)
        if (!card.canSave) return
        val requestedConfig = try {
            checkNotNull(card.draft).toCameraConfig()
        } catch (error: IllegalArgumentException) {
            update(role) { it.copy(error = error.message, confirmation = null) }
            return
        }

        update(role) { it.copy(saving = true, error = null, confirmation = null) }
        scope.launch {
            try {
                val response = repository.putConfig(role, requestedConfig)
                val responseBody = response.body
                when {
                    response.code == 409 -> update(role) {
                        it.copy(
                            saving = false,
                            busy = true,
                            error = "Camera settings cannot be changed while recording " +
                                "or processing. Try again when the camera is ready."
                        )
                    }
                    response.code == 400 -> update(role) {
                        it.copy(
                            saving = false,
                            error = httpError(response, "The camera rejected these settings.")
                        )
                    }
                    !response.successful -> update(role) {
                        it.copy(
                            saving = false,
                            error = httpError(response, "Could not save camera settings.")
                        )
                    }
                    responseBody == null || !responseBody.updated -> update(role) {
                        it.copy(
                            saving = false,
                            error = "Camera returned a malformed update response."
                        )
                    }
                    else -> update(role) {
                        val canonical = responseBody.config
                        it.copy(
                            connected = true,
                            saving = false,
                            busy = false,
                            savedConfig = canonical,
                            draft = CameraConfigDraft.from(canonical),
                            forceDirty = false,
                            error = null,
                            confirmation = "Settings saved"
                        )
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                update(role) {
                    it.copy(saving = false, error = connectionMessage(error))
                }
            }
        }
    }

    private fun edit(
        role: CameraRole,
        transform: CameraConfigDraft.() -> CameraConfigDraft
    ) {
        update(role) { card ->
            val draft = card.draft ?: return@update card
            card.copy(
                draft = draft.transform(),
                forceDirty = false,
                error = null,
                confirmation = null
            )
        }
    }

    private fun update(
        role: CameraRole,
        transform: (CameraConfigCardState) -> CameraConfigCardState
    ) {
        _state.update { current ->
            current.copy(cameras = current.cameras + (role to transform(current.camera(role))))
        }
    }
}

fun formatSensorMode(sensorMode: String): String {
    val parts = sensorMode.split(':')
    return if (parts.size == 3) {
        "${parts[0]} × ${parts[1]} — ${parts[2]}-bit"
    } else {
        sensorMode
    }
}

fun formatShutter(shutterUs: Long): String {
    if (shutterUs <= 0) return "$shutterUs µs"
    val denominator = 1_000_000L / shutterUs
    return if (denominator > 0 && 1_000_000L % shutterUs == 0L) {
        "$shutterUs µs = 1/$denominator s"
    } else {
        "$shutterUs µs"
    }
}

private fun httpError(result: ApiResult<*>, fallback: String): String {
    val apiError = result.errorBody?.let { body ->
        runCatching {
            golfCamMoshi.adapter(CameraApiErrorResponse::class.java).fromJson(body)
        }.getOrNull()
    }
    return apiError?.message ?: apiError?.error ?: "$fallback (HTTP ${result.code})"
}

private fun connectionMessage(error: Throwable): String = when (error) {
    is SocketTimeoutException -> "Camera request timed out."
    is JsonDataException -> "Camera returned a malformed configuration response."
    else -> error.message?.takeIf { it.isNotBlank() }
        ?: "Could not connect to the camera."
}
