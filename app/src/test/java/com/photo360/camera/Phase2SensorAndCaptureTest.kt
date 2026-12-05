package com.photo360.camera

import com.photo360.camera.capture.CapturedFrameMetadata
import com.photo360.camera.geometry.*
import com.photo360.camera.sensor.OrientationHistoryBuffer
import com.photo360.camera.sensor.TimestampedOrientation
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import kotlin.math.sqrt

class Phase2SensorAndCaptureTest {

    @Test
    fun `quaternion conversion produces unit quaternion`() {
        val q = OrientationTracker.eulerToQuaternion(0.4, -0.25, 0.1)
        assertEquals(4, q.size)
        val norm = sqrt(q[0] * q[0] + q[1] * q[1] + q[2] * q[2] + q[3] * q[3])
        assertEquals(1.0, norm, 1e-6)

        val identity = OrientationTracker.eulerToQuaternion(0.0, 0.0, 0.0)
        assertEquals(0.0, identity[0], 1e-6)
        assertEquals(0.0, identity[1], 1e-6)
        assertEquals(0.0, identity[2], 1e-6)
        assertEquals(1.0, identity[3], 1e-6)
    }

    @Test
    fun `yaw wrapping at plus minus 180 degrees is continuous`() {
        assertEquals(-180.0, OrientationHistoryBuffer.normalizeYaw180(180.0), 1e-6)
        assertEquals(179.0, OrientationHistoryBuffer.normalizeYaw180(-181.0), 1e-6)
        assertEquals(-179.0, OrientationHistoryBuffer.normalizeYaw180(181.0), 1e-6)

        // Shortest path from +178 to -178 is +4 degrees, not -356
        val diff = OrientationTracker.angleDiffWrapped(-178.0, 178.0)
        assertEquals(4.0, diff, 1e-6)
    }

    @Test
    fun `sensor timestamp synchronization interpolates across 180 seam`() {
        val buffer = OrientationHistoryBuffer(capacity = 16)
        buffer.record(
            TimestampedOrientation(
                timestampNs = 1_000_000_000L,
                sample = OrientationSample(yawDeg = 178.0, pitchDeg = 0.0, rollDeg = 0.0, angularVelocityRadPerSec = 0.02),
                quaternion = floatArrayOf(0f, 0f, 0.999f, 0.017f)
            )
        )
        buffer.record(
            TimestampedOrientation(
                timestampNs = 1_020_000_000L,
                sample = OrientationSample(yawDeg = -178.0, pitchDeg = 4.0, rollDeg = 2.0, angularVelocityRadPerSec = 0.04),
                quaternion = floatArrayOf(0f, 0f, -0.999f, 0.017f)
            )
        )

        val mid = buffer.lookupAtTimestamp(1_010_000_000L)
        assertNotNull(mid)
        // Midpoint between +178 and -178 is -180 (normalized)
        assertEquals(-180.0, mid!!.sample.yawDeg, 1e-4)
        assertEquals(2.0, mid.sample.pitchDeg, 1e-4)
        assertEquals(1.0, mid.sample.rollDeg, 1e-4)

        // Out-of-window timestamp (> 200ms away) returns null
        assertNull(buffer.lookupAtTimestamp(2_000_000_000L))
    }

    @Test
    fun `excessive motion fails capture stability validation`() {
        val validator = CaptureQualityValidator(maxAngularVelocityRadPerSec = 0.20, maxAlignmentErrorDeg = 8.0)
        val target = CaptureTarget(0, DotType.NORMAL, RingName.MIDDLE, yawDeg = 15.0, pitchDeg = 0.0)
        val movingFast = OrientationSample(yawDeg = 15.0, pitchDeg = 0.0, rollDeg = 0.0, angularVelocityRadPerSec = 0.55)

        val result = validator.validateCaptureAttempt(target, movingFast)
        assertTrue(result is ValidationResult.Invalid)
    }

    @Test
    fun `duplicate shutter capture is prevented and metadata stays consistent`() {
        val manager = CaptureSessionManager()
        manager.startSession("sync_test", formatFieldOfViewDeg = 95.0)
        val target = manager.getTargets().first { !it.isPolar }

        val syncedSample = OrientationSample(
            yawDeg = target.yawDeg + 0.5,
            pitchDeg = target.pitchDeg - 0.3,
            rollDeg = 0.2,
            angularVelocityRadPerSec = 0.02,
            timestampMs = 1010L
        )
        val first = manager.recordCapture(target.id, "/tmp/img_${target.id}.jpg", syncedSample)
        assertTrue(first is ValidationResult.Valid)

        val duplicate = manager.recordCapture(target.id, "/tmp/img_${target.id}_dup.jpg", syncedSample)
        assertTrue(duplicate is ValidationResult.Invalid)

        val recordedTarget = manager.getTargets().first { it.id == target.id }
        val meta = CapturedFrameMetadata(
            targetId = recordedTarget.id,
            file = File(recordedTarget.imagePath!!),
            imageTimestampNs = 1_010_000_000L,
            syncedOrientation = syncedSample,
            quaternion = floatArrayOf(1f, 0f, 0f, 0f),
            width = 1600,
            height = 1200,
            rotationDegrees = 90
        )
        assertEquals(recordedTarget.capturedYawDeg!!, meta.syncedOrientation.yawDeg, 1e-6)
        assertEquals(recordedTarget.capturedPitchDeg!!, meta.syncedOrientation.pitchDeg, 1e-6)
        assertEquals(4.0 / 3.0, meta.width.toDouble() / meta.height.toDouble(), 1e-4)
    }
}
