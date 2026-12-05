package com.photo360.camera.stitching

import com.photo360.camera.geometry.OrientationTracker
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure spherical & equirectangular projection math:
 * - Equirectangular canvas is 2:1 (width = 2 * height).
 * - X in [0, width) maps linearly to yaw in [-180°, +180°).
 * - Y in [0, height] maps linearly to pitch in [+90° (zenith), -90° (nadir)].
 */
object SphericalProjectionMath {

    fun yawPitchToEquirectangular(
        yawDeg: Double,
        pitchDeg: Double,
        width: Int,
        height: Int
    ): Pair<Double, Double> {
        val wrappedYaw = OrientationTracker.angleDiffWrapped(yawDeg, 0.0)
        val clampedPitch = pitchDeg.coerceIn(-90.0, 90.0)
        val x = ((wrappedYaw + 180.0) / 360.0) * width
        val y = ((90.0 - clampedPitch) / 180.0) * height
        return x to y
    }

    fun equirectangularToYawPitch(
        x: Double,
        y: Double,
        width: Int,
        height: Int
    ): Pair<Double, Double> {
        val wrappedX = ((x % width) + width) % width
        val yaw = (wrappedX / width) * 360.0 - 180.0
        val pitch = (90.0 - (y / height) * 180.0).coerceIn(-90.0, 90.0)
        return yaw to pitch
    }

    /**
     * Converts yaw/pitch (degrees) to a unit 3D direction vector on the sphere.
     */
    fun sphericalToUnitVector(yawDeg: Double, pitchDeg: Double): DoubleArray {
        val yRad = yawDeg * PI / 180.0
        val pRad = pitchDeg * PI / 180.0
        val cp = cos(pRad)
        return doubleArrayOf(
            cp * cos(yRad),
            sin(pRad),
            cp * sin(yRad)
        )
    }

    /**
     * Computes great-circle angular separation (degrees) between two spherical directions.
     */
    fun angularDistanceDeg(yaw1: Double, pitch1: Double, yaw2: Double, pitch2: Double): Double {
        val v1 = sphericalToUnitVector(yaw1, pitch1)
        val v2 = sphericalToUnitVector(yaw2, pitch2)
        val dot = (v1[0] * v2[0] + v1[1] * v2[1] + v1[2] * v2[2]).coerceIn(-1.0, 1.0)
        return Math.toDegrees(kotlin.math.acos(dot))
    }

    /**
     * Selects target equirectangular output dimensions (2:1 aspect ratio) based on
     * available JVM/heap memory, targeting 8192x4096 when memory permits.
     */
    fun chooseOutputResolution(maxHeapMb: Long): Pair<Int, Int> {
        return when {
            maxHeapMb >= 512L -> 8192 to 4096
            maxHeapMb >= 256L -> 4096 to 2048
            else -> 2048 to 1024
        }
    }

    /**
     * Computes loop-closure residual error in degrees across the 0°/360° (±180°) seam.
     */
    fun computeLoopClosureErrorDeg(estimatedYaws: List<Double>, expectedYaws: List<Double>): Double {
        if (estimatedYaws.size != expectedYaws.size || estimatedYaws.isEmpty()) return Double.NaN
        var sumSq = 0.0
        for (i in estimatedYaws.indices) {
            val err = abs(OrientationTracker.angleDiffWrapped(estimatedYaws[i], expectedYaws[i]))
            sumSq += err * err
        }
        return sqrt(sumSq / estimatedYaws.size)
    }
}
