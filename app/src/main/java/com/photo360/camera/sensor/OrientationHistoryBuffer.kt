package com.photo360.camera.sensor

import com.photo360.camera.geometry.OrientationSample
import com.photo360.camera.geometry.OrientationTracker
import kotlin.math.abs

data class TimestampedOrientation(
    val timestampNs: Long,
    val sample: OrientationSample,
    val quaternion: FloatArray
)

/**
 * Thread-safe ring buffer of timestamped sensor orientations.
 * Enables matching a CameraX ImageProxy.imageInfo.timestamp to the exact
 * device orientation at exposure time via nearest-neighbor or linear interpolation.
 */
class OrientationHistoryBuffer(private val capacity: Int = 256) {

    private val buffer = ArrayDeque<TimestampedOrientation>(capacity)

    @Synchronized
    fun record(entry: TimestampedOrientation) {
        if (buffer.size >= capacity) {
            buffer.removeFirst()
        }
        buffer.addLast(entry)
    }

    @Synchronized
    fun clear() {
        buffer.clear()
    }

    @Synchronized
    fun size(): Int = buffer.size

    /**
     * Finds or interpolates the orientation at [targetTimestampNs].
     * Returns null if buffer is empty or the closest sample is farther than [maxDeltaNs].
     */
    @Synchronized
    fun lookupAtTimestamp(
        targetTimestampNs: Long,
        maxDeltaNs: Long = 200_000_000L // 200 ms
    ): TimestampedOrientation? {
        if (buffer.isEmpty()) return null

        var before: TimestampedOrientation? = null
        var after: TimestampedOrientation? = null

        for (item in buffer) {
            if (item.timestampNs <= targetTimestampNs) {
                before = item
            } else {
                after = item
                break
            }
        }

        if (before == null && after != null) {
            return if (abs(after.timestampNs - targetTimestampNs) <= maxDeltaNs) after else null
        }
        if (after == null && before != null) {
            return if (abs(targetTimestampNs - before.timestampNs) <= maxDeltaNs) before else null
        }
        if (before == null || after == null) return null

        val span = after.timestampNs - before.timestampNs
        if (span <= 0L) return before
        val t = ((targetTimestampNs - before.timestampNs).toDouble() / span).coerceIn(0.0, 1.0)

        val yawDiff = OrientationTracker.angleDiffWrapped(after.sample.yawDeg, before.sample.yawDeg)
        val interpYaw = normalizeYaw180(before.sample.yawDeg + yawDiff * t)
        val interpPitch = before.sample.pitchDeg + (after.sample.pitchDeg - before.sample.pitchDeg) * t
        val rollDiff = OrientationTracker.angleDiffWrapped(after.sample.rollDeg, before.sample.rollDeg)
        val interpRoll = normalizeYaw180(before.sample.rollDeg + rollDiff * t)
        val interpVel = before.sample.angularVelocityRadPerSec +
            (after.sample.angularVelocityRadPerSec - before.sample.angularVelocityRadPerSec) * t

        val q = FloatArray(4) { i ->
            (before.quaternion[i] + (after.quaternion[i] - before.quaternion[i]) * t.toFloat())
        }

        return TimestampedOrientation(
            timestampNs = targetTimestampNs,
            sample = OrientationSample(
                yawDeg = interpYaw,
                pitchDeg = interpPitch,
                rollDeg = interpRoll,
                angularVelocityRadPerSec = interpVel,
                timestampMs = targetTimestampNs / 1_000_000L
            ),
            quaternion = q
        )
    }

    companion object {
        fun normalizeYaw180(yawDeg: Double): Double {
            var y = yawDeg % 360.0
            if (y >= 180.0) y -= 360.0
            if (y < -180.0) y += 360.0
            return y
        }
    }
}
