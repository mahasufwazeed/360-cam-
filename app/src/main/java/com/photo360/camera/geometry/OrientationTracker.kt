package com.photo360.camera.geometry

import kotlin.math.cos
import kotlin.math.sin

data class OrientationSample(
    val yawDeg: Double,
    val pitchDeg: Double,
    val rollDeg: Double,
    val angularVelocityRadPerSec: Double = 0.0,
    val timestampMs: Long = 0L
)

/**
 * Pure orientation coordinate helpers matching the verified Hermes bytecode conventions.
 * Yaw spans [-180, 180) (with wrapped difference), pitch spans [-90, 90], roll spans [-180, 180].
 */
object OrientationTracker {

    /**
     * Shortest signed angular difference (targetYaw - currentYaw) wrapped to [-180, 180].
     */
    fun angleDiffWrapped(targetYawDeg: Double, currentYawDeg: Double): Double {
        var diff = (targetYawDeg - currentYawDeg) % 360.0
        if (diff >= 180.0) diff -= 360.0
        if (diff < -180.0) diff += 360.0
        return diff
    }

    /**
     * Exact quaternion conversion from half-angles recovered from func[8148] ("eulerToQuaternion").
     * Returns [q0, q1, q2, q3].
     */
    fun eulerToQuaternion(aRad: Double, bRad: Double, cRad: Double): DoubleArray {
        val c0 = cos(aRad / 2.0)
        val s0 = sin(aRad / 2.0)
        val c1 = cos(bRad / 2.0)
        val s1 = sin(bRad / 2.0)
        val c2 = cos(cRad / 2.0)
        val s2 = sin(cRad / 2.0)

        return doubleArrayOf(
            s0 * c1 * c2 - c0 * s1 * s2,
            c0 * s1 * c2 + s0 * c1 * s2,
            c0 * c1 * s2 + s0 * s1 * c2,
            c0 * c1 * c2 - s0 * s1 * s2
        )
    }
}
