package com.photo360.camera.geometry

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.tan

/**
 * Implements the verified capture geometry and target selection algorithm
 * recovered from Hermes functions func[9246], func[9247] ("createDot"),
 * and func[16623] ("useCaptureWorkletTs2").
 */
class CaptureGeometryEngine(
    private val pitchWeight: Double = DEFAULT_PITCH_WEIGHT,
    private val fovThresholdDeg: Double = FOV_THRESHOLD_DEG
) {
    /**
     * Computes effective horizontal/diagonal camera FOV using format.fieldOfView and device.minZoom.
     */
    fun computeEffectiveFovDeg(formatFieldOfViewDeg: Double, minZoom: Double?): Double {
        require(formatFieldOfViewDeg > 0.0 && formatFieldOfViewDeg < 180.0) {
            "formatFieldOfViewDeg must be in (0, 180), got $formatFieldOfViewDeg"
        }
        val zoom = if (minZoom != null && minZoom > 0.0) minZoom else 1.0
        val halfRad = (formatFieldOfViewDeg * PI / 180.0) / 2.0
        val effectiveHalfRad = atan(tan(halfRad) / zoom)
        return effectiveHalfRad * 2.0 * 180.0 / PI
    }

    /**
     * Generates the spherical target grid based on the 82-degree FOV threshold:
     * - camFov <= 82°: 9 bottom (-45°), 13 middle (0°), 9 top (+45°), 1 ceiling (+90°), 1 floor (-90°)
     * - camFov > 82°:  8 bottom (-45°), 12 middle (0°), 8 top (+45°), 1 ceiling (+90°), 1 floor (-90°)
     */
    fun generateTargets(camFovDeg: Double): List<CaptureTarget> {
        val targets = mutableListOf<CaptureTarget>()
        if (camFovDeg <= fovThresholdDeg) {
            addRing(targets, RingName.BOTTOM, DotType.NORMAL, pitchDeg = -45.0, count = 9)
            addRing(targets, RingName.MIDDLE, DotType.NORMAL, pitchDeg = 0.0, count = 13)
            addRing(targets, RingName.TOP, DotType.NORMAL, pitchDeg = 45.0, count = 9)
            addRing(targets, RingName.CEILING, DotType.CEILING, pitchDeg = 90.0, count = 1)
            addRing(targets, RingName.FLOOR, DotType.FLOOR, pitchDeg = -90.0, count = 1)
        } else {
            addRing(targets, RingName.BOTTOM, DotType.NORMAL, pitchDeg = -45.0, count = 8)
            addRing(targets, RingName.MIDDLE, DotType.NORMAL, pitchDeg = 0.0, count = 12)
            addRing(targets, RingName.TOP, DotType.NORMAL, pitchDeg = 45.0, count = 8)
            addRing(targets, RingName.CEILING, DotType.CEILING, pitchDeg = 90.0, count = 1)
            addRing(targets, RingName.FLOOR, DotType.FLOOR, pitchDeg = -90.0, count = 1)
        }
        return targets
    }

    private fun addRing(
        out: MutableList<CaptureTarget>,
        ring: RingName,
        type: DotType,
        pitchDeg: Double,
        count: Int
    ) {
        val step = 360.0 / count
        for (i in 0 until count) {
            val yaw = -180.0 + (i + 0.5) * step
            out += CaptureTarget(
                id = out.size,
                type = type,
                ring = ring,
                yawDeg = yaw,
                pitchDeg = pitchDeg,
                status = CaptureStatus.NOT_CAPTURED
            )
        }
    }

    /**
     * Selects the nearest uncaptured target matching func[16623] ("useCaptureWorkletTs2"):
     * - Polar targets (CEILING, FLOOR) are deferred until all NORMAL targets are CAPTURED.
     * - FLOOR target additionally requires inFloorCapture == true.
     * - Sticky prevTargetId is kept if still eligible.
     * - Distance metric: (abs(dotPitch - pitch) * pitchWeight)^2 + (isPolar ? 0 : absYaw^2).
     */
    fun selectNearestTarget(
        targets: List<CaptureTarget>,
        orientation: OrientationSample,
        prevTargetId: Int = -1,
        inFloorCapture: Boolean = false
    ): CaptureTarget? {
        if (targets.isEmpty()) return null

        var hasCaptured = false
        var allNormalDone = true
        for (t in targets) {
            if (t.status == CaptureStatus.CAPTURED) hasCaptured = true
            if (!t.isPolar && t.status != CaptureStatus.CAPTURED) {
                allNormalDone = false
            }
        }

        if (hasCaptured && prevTargetId in targets.indices) {
            val prev = targets[prevTargetId]
            val prevEligible = prev.status != CaptureStatus.CAPTURED &&
                !(prev.isPolar && !allNormalDone) &&
                !(prev.type == DotType.FLOOR && !inFloorCapture)
            if (prevEligible) return prev
        }

        var minLen = 10_000.0
        var best: CaptureTarget? = null
        for (t in targets) {
            if (t.status == CaptureStatus.CAPTURED) continue
            if (t.isPolar && !allNormalDone) continue
            if (t.type == DotType.FLOOR && !inFloorCapture) continue

            val absPitch = abs(t.pitchDeg - orientation.pitchDeg)
            val absYaw = abs(OrientationTracker.angleDiffWrapped(t.yawDeg, orientation.yawDeg))
            val wP = absPitch * pitchWeight
            val len = wP * wP + (if (t.isPolar) 0.0 else absYaw * absYaw)
            if (len < minLen) {
                minLen = len
                best = t
            }
        }
        return best
    }

    /**
     * Checks whether the given target satisfies the hold-to-capture angular & roll threshold.
     */
    fun isWithinHoldThreshold(
        target: CaptureTarget,
        orientation: OrientationSample,
        holdDeltaDeg: Double,
        isCaptureEnabled: Boolean = true
    ): Boolean {
        if (!isCaptureEnabled || target.isCaptured) return false
        val absPitch = abs(target.pitchDeg - orientation.pitchDeg)
        val absYaw = abs(OrientationTracker.angleDiffWrapped(target.yawDeg, orientation.yawDeg))
        return absPitch < holdDeltaDeg &&
            abs(orientation.rollDeg) < holdDeltaDeg &&
            (target.isPolar || absYaw < holdDeltaDeg)
    }

    companion object {
        const val DEFAULT_PITCH_WEIGHT = 0.2
        const val FOV_THRESHOLD_DEG = 82.0
    }
}
