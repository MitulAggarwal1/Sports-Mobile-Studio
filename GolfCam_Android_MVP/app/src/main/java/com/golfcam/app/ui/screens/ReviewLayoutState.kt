package com.golfcam.app.ui.screens

import com.golfcam.app.domain.CameraRole
import com.golfcam.app.domain.GolfSession

enum class ReviewLayoutMode { SPLIT, FACE_FULLSCREEN, DTL_FULLSCREEN }
enum class ReviewArrangement { SIDE_BY_SIDE, STACKED, SINGLE }

data class ReviewUiState(
    val layoutMode: ReviewLayoutMode = ReviewLayoutMode.SPLIT,
    val advancedExpanded: Boolean = false,
    val linkedScrubbing: Boolean = true
) {
    fun maximise(role: CameraRole) = copy(
        layoutMode = if (role == CameraRole.FACE) {
            ReviewLayoutMode.FACE_FULLSCREEN
        } else {
            ReviewLayoutMode.DTL_FULLSCREEN
        }
    )

    fun restoreSplit() = copy(layoutMode = ReviewLayoutMode.SPLIT)
    fun showAdvanced() = copy(advancedExpanded = true)
    fun hideAdvanced() = copy(advancedExpanded = false)
    fun toggleLinkedScrubbing() = copy(linkedScrubbing = !linkedScrubbing)
}

data class ReviewSeekTargets(val faceMs: Long, val dtlMs: Long)

fun reviewSeekTargets(
    movedRole: CameraRole,
    requestedMs: Long,
    currentFaceMs: Long,
    currentDtlMs: Long,
    linked: Boolean,
    syncOffsetMs: Long
): ReviewSeekTargets {
    val requested = requestedMs.coerceAtLeast(0L)
    if (!linked) {
        return if (movedRole == CameraRole.FACE) {
            ReviewSeekTargets(requested, currentDtlMs)
        } else {
            ReviewSeekTargets(currentFaceMs, requested)
        }
    }

    return if (movedRole == CameraRole.FACE) {
        ReviewSeekTargets(requested, (requested + syncOffsetMs).coerceAtLeast(0L))
    } else {
        ReviewSeekTargets((requested - syncOffsetMs).coerceAtLeast(0L), requested)
    }
}

data class ReviewMediaBindings(val faceUri: String, val dtlUri: String) {
    companion object {
        fun from(session: GolfSession) = ReviewMediaBindings(
            faceUri = session.faceVideoUrl,
            dtlUri = session.dtlVideoUrl
        )
    }
}

fun reviewArrangement(
    layoutMode: ReviewLayoutMode,
    isPortrait: Boolean
): ReviewArrangement = when {
    layoutMode != ReviewLayoutMode.SPLIT -> ReviewArrangement.SINGLE
    isPortrait -> ReviewArrangement.STACKED
    else -> ReviewArrangement.SIDE_BY_SIDE
}

fun visibleReviewRoles(layoutMode: ReviewLayoutMode): List<CameraRole> = when (layoutMode) {
    ReviewLayoutMode.SPLIT -> listOf(CameraRole.FACE, CameraRole.DTL)
    ReviewLayoutMode.FACE_FULLSCREEN -> listOf(CameraRole.FACE)
    ReviewLayoutMode.DTL_FULLSCREEN -> listOf(CameraRole.DTL)
}
