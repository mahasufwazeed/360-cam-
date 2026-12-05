package com.photo360.camera.geometry

import kotlin.math.abs

sealed class ValidationResult {
    data object Valid : ValidationResult()
    data class Invalid(val reason: String) : ValidationResult()
}

/**
 * Validates target uniqueness, capture alignment/stability, and session completion.
 */
class CaptureQualityValidator(
    private val maxAngularVelocityRadPerSec: Double = 0.20,
    private val maxAlignmentErrorDeg: Double = 8.0
) {
    fun validateTargetsUnique(targets: List<CaptureTarget>): ValidationResult {
        val ids = HashSet<Int>(targets.size)
        val coords = HashSet<String>(targets.size)
        for (t in targets) {
            if (!ids.add(t.id)) {
                return ValidationResult.Invalid("Duplicate target id: ${t.id}")
            }
            val key = "${t.ring.wireName}:${"%.4f".format(t.yawDeg)}:${"%.4f".format(t.pitchDeg)}"
            if (!coords.add(key)) {
                return ValidationResult.Invalid("Duplicate target coordinate: $key")
            }
        }
        return ValidationResult.Valid
    }

    fun validateCaptureAttempt(
        target: CaptureTarget,
        orientation: OrientationSample
    ): ValidationResult {
        if (target.isCaptured) {
            return ValidationResult.Invalid("Target ${target.id} is already captured (duplicate rejected).")
        }
        if (orientation.angularVelocityRadPerSec > maxAngularVelocityRadPerSec) {
            return ValidationResult.Invalid("Device moving too fast (${orientation.angularVelocityRadPerSec} rad/s).")
        }
        val dPitch = abs(target.pitchDeg - orientation.pitchDeg)
        val dYaw = if (target.isPolar) 0.0 else abs(OrientationTracker.angleDiffWrapped(target.yawDeg, orientation.yawDeg))
        if (dPitch > maxAlignmentErrorDeg || dYaw > maxAlignmentErrorDeg) {
            return ValidationResult.Invalid("Orientation misaligned (dYaw=$dYaw, dPitch=$dPitch).")
        }
        return ValidationResult.Valid
    }

    fun validateSessionComplete(targets: List<CaptureTarget>): ValidationResult {
        if (targets.isEmpty()) return ValidationResult.Invalid("No targets in session.")
        val missing = targets.filter { !it.isCaptured }
        return if (missing.isEmpty()) {
            ValidationResult.Valid
        } else {
            ValidationResult.Invalid("Incomplete capture: ${missing.size} targets remaining.")
        }
    }
}
