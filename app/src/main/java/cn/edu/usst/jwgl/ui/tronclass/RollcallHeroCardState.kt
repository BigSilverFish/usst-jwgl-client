package cn.edu.usst.jwgl.ui.tronclass

import cn.edu.usst.jwgl.data.model.STRICT_ATTENDED_ROLLCALL_STATUSES
import cn.edu.usst.jwgl.data.model.UnifiedActiveRollcall

internal enum class RollcallHeroCardState {
    NO_ROLLCALL,      // Red (default)
    ACTIVE_UNSIGNED,  // Blue (ongoing rollcall, current user has NOT signed in)
    ACTIVE_UNVERIFIED,// Amber/Yellow (submission sent, awaiting official roster confirmation)
    ACTIVE_SIGNED     // Green (ongoing rollcall, current user HAS signed in)
}

internal fun isAttendedRollcallStatus(rawStatus: String?): Boolean {
    val normalized = rawStatus?.lowercase()?.trim() ?: return false
    return normalized in STRICT_ATTENDED_ROLLCALL_STATUSES
}

internal fun resolveHeroCardState(
    active: UnifiedActiveRollcall?,
    currentStudentId: String,
    localConfirmedState: String?,
    inMemorySignedKeys: Set<String>,
    latestStatsMyStatus: String? = null
): RollcallHeroCardState {
    if (active == null) return RollcallHeroCardState.NO_ROLLCALL
    if (!latestStatsMyStatus.isNullOrBlank()) {
        return if (isAttendedRollcallStatus(latestStatsMyStatus)) {
            RollcallHeroCardState.ACTIVE_SIGNED
        } else {
            RollcallHeroCardState.ACTIVE_UNSIGNED
        }
    }
    val normalizedId = currentStudentId.trim()
    val inMemoryHit = normalizedId.isNotBlank() && "${normalizedId}|${active.effectiveId}" in inMemorySignedKeys
    val signed = localConfirmedState == "confirmed" ||
        inMemoryHit ||
        active.rawTronClassRollcall?.isConfirmedAttendance() == true ||
        active.chaoXingSignDetail?.isAlreadySigned == true
    return when {
        signed -> RollcallHeroCardState.ACTIVE_SIGNED
        localConfirmedState == "unknown" -> RollcallHeroCardState.ACTIVE_UNVERIFIED
        else -> RollcallHeroCardState.ACTIVE_UNSIGNED
    }
}
