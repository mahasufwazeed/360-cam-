package com.photo360.camera.geometry

data class CaptureProgressSnapshot(
    val totalCount: Int,
    val capturedCount: Int,
    val normalTotalCount: Int,
    val normalCapturedCount: Int,
    val allNormalDone: Boolean,
    val isCeilingCaptured: Boolean,
    val isFloorCaptured: Boolean,
    val isComplete: Boolean,
    val progressFraction: Float
)

/**
 * Computes capture progress and polar gating readiness from a target list.
 */
class CaptureProgressManager {

    fun summarize(targets: List<CaptureTarget>): CaptureProgressSnapshot {
        val total = targets.size
        val captured = targets.count { it.isCaptured }
        val normalTargets = targets.filter { !it.isPolar }
        val normalCaptured = normalTargets.count { it.isCaptured }
        val allNormalDone = normalTargets.isNotEmpty() && normalCaptured == normalTargets.size
        val ceilingDone = targets.any { it.type == DotType.CEILING && it.isCaptured }
        val floorDone = targets.any { it.type == DotType.FLOOR && it.isCaptured }

        return CaptureProgressSnapshot(
            totalCount = total,
            capturedCount = captured,
            normalTotalCount = normalTargets.size,
            normalCapturedCount = normalCaptured,
            allNormalDone = allNormalDone,
            isCeilingCaptured = ceilingDone,
            isFloorCaptured = floorDone,
            isComplete = total > 0 && captured == total,
            progressFraction = if (total == 0) 0f else captured.toFloat() / total
        )
    }
}
