package com.photo360.camera.geometry

import org.junit.Assert.*
import org.junit.Test

class CaptureGeometryEngineTest {

    private val engine = CaptureGeometryEngine()
    private val validator = CaptureQualityValidator()

    @Test
    fun `fov below 82 generates 33 unique targets with exact yaws`() {
        val targets = engine.generateTargets(70.0)
        assertEquals(33, targets.size)
        assertEquals(9, targets.count { it.ring == RingName.BOTTOM && it.pitchDeg == -45.0 })
        assertEquals(13, targets.count { it.ring == RingName.MIDDLE && it.pitchDeg == 0.0 })
        assertEquals(9, targets.count { it.ring == RingName.TOP && it.pitchDeg == 45.0 })
        assertEquals(1, targets.count { it.type == DotType.CEILING && it.pitchDeg == 90.0 })
        assertEquals(1, targets.count { it.type == DotType.FLOOR && it.pitchDeg == -90.0 })
        assertTrue(validator.validateTargetsUnique(targets) is ValidationResult.Valid)

        // Verify yaw formula -180 + (i + 0.5) * (360 / count) does not start at 0
        val bottomYaws = targets.filter { it.ring == RingName.BOTTOM }.map { it.yawDeg }
        assertEquals(-160.0, bottomYaws.first(), 1e-4)
        assertEquals(160.0, bottomYaws.last(), 1e-4)
    }

    @Test
    fun `fov exactly 82 uses 33-target configuration`() {
        val targets = engine.generateTargets(82.0)
        assertEquals(33, targets.size)
    }

    @Test
    fun `fov above 82 generates 30 unique targets`() {
        val targets = engine.generateTargets(95.0)
        assertEquals(30, targets.size)
        assertEquals(8, targets.count { it.ring == RingName.BOTTOM })
        assertEquals(12, targets.count { it.ring == RingName.MIDDLE })
        assertEquals(8, targets.count { it.ring == RingName.TOP })
        assertEquals(1, targets.count { it.type == DotType.CEILING })
        assertEquals(1, targets.count { it.type == DotType.FLOOR })
        assertTrue(validator.validateTargetsUnique(targets) is ValidationResult.Valid)

        val middleYaws = targets.filter { it.ring == RingName.MIDDLE }.map { it.yawDeg }
        assertEquals(-165.0, middleYaws.first(), 1e-4)
        assertEquals(165.0, middleYaws.last(), 1e-4)
    }

    @Test
    fun `effective fov calculation accounts for minZoom`() {
        val fovNoZoom = engine.computeEffectiveFovDeg(90.0, null)
        assertEquals(90.0, fovNoZoom, 1e-4)

        val fovZoom2 = engine.computeEffectiveFovDeg(90.0, 2.0)
        assertTrue(fovZoom2 < 90.0)
        assertEquals(53.1301, fovZoom2, 1e-2)
    }

    @Test
    fun `nearest target selection uses pitchWeight 0_2 and wrapped yaw`() {
        val targets = engine.generateTargets(95.0) // 30 targets
        // Near yaw = -165°, pitch = 0° (first middle target)
        val picked = engine.selectNearestTarget(
            targets = targets,
            orientation = OrientationSample(yawDeg = -164.0, pitchDeg = 2.0, rollDeg = 0.0)
        )
        assertNotNull(picked)
        assertEquals(RingName.MIDDLE, picked!!.ring)
        assertEquals(-165.0, picked.yawDeg, 1e-4)

        // Wrap-around near +179° should still pick -165° (16° away) over +165° (14° away)
        val wrapped = engine.selectNearestTarget(
            targets = targets,
            orientation = OrientationSample(yawDeg = 179.0, pitchDeg = 0.0, rollDeg = 0.0)
        )
        assertEquals(165.0, wrapped!!.yawDeg, 1e-4)
    }

    @Test
    fun `equal distance target selection is deterministic`() {
        val targets = engine.generateTargets(95.0)
        // Yaw = 0° is equidistant between -15° and +15° on middle ring
        val first = engine.selectNearestTarget(
            targets = targets,
            orientation = OrientationSample(yawDeg = 0.0, pitchDeg = 0.0, rollDeg = 0.0)
        )
        val second = engine.selectNearestTarget(
            targets = targets,
            orientation = OrientationSample(yawDeg = 0.0, pitchDeg = 0.0, rollDeg = 0.0)
        )
        assertNotNull(first)
        assertEquals(first!!.id, second!!.id)
    }

    @Test
    fun `ceiling and floor gating defers polar targets until normal targets complete`() {
        val session = CaptureSessionManager(engine, validator, CaptureProgressManager())
        session.startSession("s1", formatFieldOfViewDeg = 95.0)

        // Even when looking straight up (+90°), ceiling must NOT be selected while normal targets remain
        val beforeNormalDone = session.nextTarget(OrientationSample(0.0, 90.0, 0.0))
        assertNotNull(beforeNormalDone)
        assertEquals(DotType.NORMAL, beforeNormalDone!!.type)

        // Capture all normal targets
        for (t in session.getTargets().filter { !it.isPolar }) {
            val res = session.recordCapture(
                t.id,
                "/tmp/${t.id}.jpg",
                OrientationSample(t.yawDeg, t.pitchDeg, 0.0, angularVelocityRadPerSec = 0.01)
            )
            assertTrue(res is ValidationResult.Valid)
        }
        assertTrue(session.getProgress().allNormalDone)

        // Now ceiling is unlocked, floor is still gated because inFloorCapture == false
        val ceilingTarget = session.nextTarget(OrientationSample(0.0, -90.0, 0.0))
        assertNotNull(ceilingTarget)
        assertEquals(DotType.CEILING, ceilingTarget!!.type)

        // Enable floor capture -> floor can now be selected and captured
        session.inFloorCapture = true
        val floorTarget = session.nextTarget(OrientationSample(0.0, -90.0, 0.0))
        assertNotNull(floorTarget)
        assertEquals(DotType.FLOOR, floorTarget!!.type)
    }

    @Test
    fun `duplicate capture is rejected`() {
        val session = CaptureSessionManager(engine, validator, CaptureProgressManager())
        session.startSession("s2", formatFieldOfViewDeg = 95.0)
        val target = session.getTargets().first { !it.isPolar }

        val first = session.recordCapture(
            target.id,
            "/tmp/a.jpg",
            OrientationSample(target.yawDeg, target.pitchDeg, 0.0)
        )
        assertTrue(first is ValidationResult.Valid)

        val duplicate = session.recordCapture(
            target.id,
            "/tmp/b.jpg",
            OrientationSample(target.yawDeg, target.pitchDeg, 0.0)
        )
        assertTrue(duplicate is ValidationResult.Invalid)
    }

    @Test
    fun `session pause resume and json recovery preserve captured state`() {
        val session = CaptureSessionManager(engine, validator, CaptureProgressManager())
        session.startSession("s3", formatFieldOfViewDeg = 75.0)
        val firstTarget = session.getTargets().first { !it.isPolar }
        session.recordCapture(
            firstTarget.id,
            "/tmp/0.jpg",
            OrientationSample(firstTarget.yawDeg, firstTarget.pitchDeg, 0.0)
        )
        session.pause()
        assertNull(session.nextTarget(OrientationSample(0.0, 0.0, 0.0)))

        val savedJson = session.toJson()
        val restored = CaptureSessionManager(engine, validator, CaptureProgressManager())
        restored.restoreFromJson(savedJson)

        assertEquals("s3", restored.sessionId)
        assertEquals(33, restored.getTargets().size)
        assertEquals(1, restored.getProgress().capturedCount)
        assertTrue(restored.isPaused)

        restored.resume()
        assertFalse(restored.isPaused)
        assertNotNull(restored.nextTarget(OrientationSample(0.0, 0.0, 0.0)))
    }
}
