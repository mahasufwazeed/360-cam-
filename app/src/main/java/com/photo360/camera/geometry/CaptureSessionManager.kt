package com.photo360.camera.geometry

import org.json.JSONArray
import org.json.JSONObject

/**
 * Manages capture session state: initialization from effective FOV, duplicate capture
 * prevention, polar gating, retake, pause/resume, and JSON state serialization.
 */
class CaptureSessionManager(
    private val geometryEngine: CaptureGeometryEngine = CaptureGeometryEngine(),
    private val validator: CaptureQualityValidator = CaptureQualityValidator(),
    private val progressManager: CaptureProgressManager = CaptureProgressManager()
) {
    var sessionId: String = ""
        private set
    var camFovDeg: Double = 0.0
        private set
    var isPaused: Boolean = false
        private set
    var inFloorCapture: Boolean = false

    private var targets: MutableList<CaptureTarget> = mutableListOf()
    private var prevTargetId: Int = -1

    fun startSession(sessionId: String, formatFieldOfViewDeg: Double, minZoom: Double? = null) {
        this.sessionId = sessionId
        this.camFovDeg = geometryEngine.computeEffectiveFovDeg(formatFieldOfViewDeg, minZoom)
        this.targets = geometryEngine.generateTargets(this.camFovDeg).toMutableList()
        this.isPaused = false
        this.inFloorCapture = false
        this.prevTargetId = -1

        val uniqueCheck = validator.validateTargetsUnique(this.targets)
        check(uniqueCheck is ValidationResult.Valid) {
            (uniqueCheck as ValidationResult.Invalid).reason
        }
    }

    fun getTargets(): List<CaptureTarget> = targets.toList()

    fun getProgress(): CaptureProgressSnapshot = progressManager.summarize(targets)

    fun pause() {
        isPaused = true
    }

    fun resume() {
        isPaused = false
    }

    fun nextTarget(orientation: OrientationSample): CaptureTarget? {
        if (isPaused) return null
        val selected = geometryEngine.selectNearestTarget(
            targets = targets,
            orientation = orientation,
            prevTargetId = prevTargetId,
            inFloorCapture = inFloorCapture
        )
        prevTargetId = selected?.id ?: -1
        return selected
    }

    fun recordCapture(
        targetId: Int,
        imagePath: String,
        orientation: OrientationSample
    ): ValidationResult {
        if (isPaused) return ValidationResult.Invalid("Session is paused.")
        val idx = targets.indexOfFirst { it.id == targetId }
        if (idx < 0) return ValidationResult.Invalid("Unknown target id: $targetId")

        val target = targets[idx]
        if (target.isPolar && !getProgress().allNormalDone) {
            return ValidationResult.Invalid("Polar target $targetId is gated until normal targets complete.")
        }
        if (target.type == DotType.FLOOR && !inFloorCapture) {
            return ValidationResult.Invalid("Floor target requires inFloorCapture=true.")
        }

        val quality = validator.validateCaptureAttempt(target, orientation)
        if (quality is ValidationResult.Invalid) return quality

        targets[idx] = target.copy(
            status = CaptureStatus.CAPTURED,
            imagePath = imagePath,
            capturedYawDeg = orientation.yawDeg,
            capturedPitchDeg = orientation.pitchDeg
        )
        return ValidationResult.Valid
    }

    fun retakeTarget(targetId: Int): Boolean {
        val idx = targets.indexOfFirst { it.id == targetId }
        if (idx < 0) return false
        targets[idx] = targets[idx].copy(
            status = CaptureStatus.NOT_CAPTURED,
            imagePath = null,
            capturedYawDeg = null,
            capturedPitchDeg = null
        )
        return true
    }

    fun validateComplete(): ValidationResult = validator.validateSessionComplete(targets)

    fun toJson(): String {
        val arr = JSONArray()
        for (t in targets) {
            arr.put(JSONObject().apply {
                put("id", t.id)
                put("type", t.type.name)
                put("ring", t.ring.name)
                put("yawDeg", t.yawDeg)
                put("pitchDeg", t.pitchDeg)
                put("status", t.status.name)
                put("imagePath", t.imagePath ?: JSONObject.NULL)
                put("capturedYawDeg", t.capturedYawDeg ?: JSONObject.NULL)
                put("capturedPitchDeg", t.capturedPitchDeg ?: JSONObject.NULL)
            })
        }
        return JSONObject().apply {
            put("sessionId", sessionId)
            put("camFovDeg", camFovDeg)
            put("isPaused", isPaused)
            put("inFloorCapture", inFloorCapture)
            put("targets", arr)
        }.toString(2)
    }

    fun restoreFromJson(json: String) {
        val root = JSONObject(json)
        sessionId = root.getString("sessionId")
        camFovDeg = root.getDouble("camFovDeg")
        isPaused = root.getBoolean("isPaused")
        inFloorCapture = root.getBoolean("inFloorCapture")
        prevTargetId = -1

        val arr = root.getJSONArray("targets")
        val restored = mutableListOf<CaptureTarget>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            restored += CaptureTarget(
                id = o.getInt("id"),
                type = DotType.valueOf(o.getString("type")),
                ring = RingName.valueOf(o.getString("ring")),
                yawDeg = o.getDouble("yawDeg"),
                pitchDeg = o.getDouble("pitchDeg"),
                status = CaptureStatus.valueOf(o.getString("status")),
                imagePath = if (o.isNull("imagePath")) null else o.getString("imagePath"),
                capturedYawDeg = if (o.isNull("capturedYawDeg")) null else o.getDouble("capturedYawDeg"),
                capturedPitchDeg = if (o.isNull("capturedPitchDeg")) null else o.getDouble("capturedPitchDeg")
            )
        }
        targets = restored
    }
}
