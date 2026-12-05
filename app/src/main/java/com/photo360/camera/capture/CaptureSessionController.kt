package com.photo360.camera.capture

import android.content.Context
import android.graphics.BitmapFactory
import android.util.Log
import com.photo360.camera.camera.CameraEngine
import com.photo360.camera.camera.CameraFov
import com.photo360.camera.sensor.DeviceOrientation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Coordinates guided spherical capture: dynamic FOV-based target generation (~30% overlap),
 * alignment & stability hold-to-capture, duplicate prevention, quality checks, retake,
 * and pause/resume persistence.
 */
class CaptureSessionController(
    private val context: Context,
    private val cameraEngine: CameraEngine,
    private val scope: CoroutineScope
) {
    private val sessionsRoot = File(context.filesDir, "sessions").apply { mkdirs() }
    private val _state = MutableStateFlow(CaptureSessionState(sessionId = newSessionId()))
    val state: StateFlow<CaptureSessionState> = _state.asStateFlow()

    private var holdStartMs: Long = 0L
    private var holdTargetId: String? = null

    fun initializeGrid(fov: CameraFov) {
        if (_state.value.targets.isNotEmpty()) return
        val targets = buildSphericalGrid(fov)
        _state.value = _state.value.copy(targets = targets, lastError = null)
        saveManifest()
    }

    fun resetSession(fov: CameraFov) {
        holdTargetId = null
        holdStartMs = 0L
        cameraEngine.setAeAwbLock(false)
        val id = newSessionId()
        _state.value = CaptureSessionState(sessionId = id, targets = buildSphericalGrid(fov))
        saveManifest()
    }

    fun pauseSession() {
        holdTargetId = null
        _state.value = _state.value.copy(isPaused = true, holdProgress = 0f, alignedTargetId = null)
        saveManifest()
    }

    fun resumeSession() {
        _state.value = _state.value.copy(isPaused = false, lastError = null)
    }

    fun retakeTarget(targetId: String) {
        val updated = _state.value.targets.map { t ->
            if (t.id == targetId) {
                t.capturedFile?.delete()
                t.copy(capturedFile = null, capturedYawDeg = null, capturedPitchDeg = null)
            } else t
        }
        _state.value = _state.value.copy(targets = updated, lastError = null)
        saveManifest()
    }

    fun onOrientationUpdate(orientation: DeviceOrientation, nowMs: Long = System.currentTimeMillis()) {
        val current = _state.value
        if (current.isPaused || current.isCapturing || current.targets.isEmpty()) return

        val aligned = findNearestUncapturedTarget(current.targets, orientation)
        if (aligned == null || !orientation.isStable) {
            holdTargetId = null
            holdStartMs = 0L
            if (current.alignedTargetId != aligned?.id || current.holdProgress != 0f) {
                _state.value = current.copy(alignedTargetId = aligned?.id, holdProgress = 0f)
            }
            return
        }

        if (holdTargetId != aligned.id) {
            holdTargetId = aligned.id
            holdStartMs = nowMs
            _state.value = current.copy(alignedTargetId = aligned.id, holdProgress = 0f)
            return
        }

        val progress = ((nowMs - holdStartMs).toFloat() / HOLD_DURATION_MS).coerceIn(0f, 1f)
        _state.value = current.copy(alignedTargetId = aligned.id, holdProgress = progress)

        if (progress >= 1f) {
            holdTargetId = null
            holdStartMs = 0L
            captureTarget(aligned, orientation)
        }
    }

    fun manualCapture(orientation: DeviceOrientation) {
        val current = _state.value
        if (current.isPaused || current.isCapturing) return
        val target = findNearestUncapturedTarget(current.targets, orientation, maxAngleDeg = 18f)
            ?: return
        captureTarget(target, orientation)
    }

    private fun captureTarget(target: CaptureTarget, orientation: DeviceOrientation) {
        if (target.isCaptured) return // Duplicate prevention
        _state.value = _state.value.copy(isCapturing = true, holdProgress = 0f, lastError = null)

        scope.launch(Dispatchers.IO) {
            try {
                val sessionDir = File(sessionsRoot, _state.value.sessionId).apply { mkdirs() }
                val outFile = File(sessionDir, "${target.id}.jpg")
                cameraEngine.captureToFile(outFile)

                if (!validateCapturedImage(outFile)) {
                    outFile.delete()
                    _state.value = _state.value.copy(
                        isCapturing = false,
                        lastError = "Captured frame failed quality validation; please hold steady and retry."
                    )
                    return@launch
                }

                // Lock AE/AWB after first successful capture for uniform exposure
                if (_state.value.capturedCount == 0) {
                    cameraEngine.setAeAwbLock(true)
                }

                val updated = _state.value.targets.map {
                    if (it.id == target.id) {
                        it.copy(
                            capturedFile = outFile,
                            capturedYawDeg = orientation.yawDeg,
                            capturedPitchDeg = orientation.pitchDeg
                        )
                    } else it
                }
                _state.value = _state.value.copy(targets = updated, isCapturing = false)
                saveManifest()
            } catch (t: Throwable) {
                Log.e(TAG, "Capture failed for ${target.id}", t)
                _state.value = _state.value.copy(
                    isCapturing = false,
                    lastError = t.message ?: "Camera capture error"
                )
            }
        }
    }

    private fun validateCapturedImage(file: File): Boolean {
        if (!file.exists() || file.length() < MIN_JPEG_BYTES) return false
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, opts)
        return opts.outWidth >= 640 && opts.outHeight >= 480
    }

    private fun findNearestUncapturedTarget(
        targets: List<CaptureTarget>,
        orientation: DeviceOrientation,
        maxAngleDeg: Float = ALIGNMENT_THRESHOLD_DEG
    ): CaptureTarget? {
        var best: CaptureTarget? = null
        var bestDist = Float.MAX_VALUE
        for (t in targets) {
            if (t.isCaptured) continue
            val dYaw = (((t.yawDeg - orientation.yawDeg + 540f) % 360f) - 180f) *
                cos(Math.toRadians(t.pitchDeg.toDouble())).toFloat()
            val dPitch = t.pitchDeg - orientation.pitchDeg
            val dist = hypot(dYaw, dPitch)
            if (dist < maxAngleDeg && dist < bestDist) {
                bestDist = dist
                best = t
            }
        }
        return best
    }

    private fun buildSphericalGrid(fov: CameraFov): List<CaptureTarget> {
        val targets = mutableListOf<CaptureTarget>()
        val horizonCount = max(8, ceil(360f / (fov.horizontalDeg * (1f - TARGET_OVERLAP))).roundToInt())
        for (i in 0 until horizonCount) {
            targets += CaptureTarget("h_$i", CaptureRing.HORIZON, (i * 360f) / horizonCount, 0f)
        }

        val upperPitch = (fov.verticalDeg * 0.65f).coerceIn(32f, 52f)
        val upperCount = max(6, ceil(horizonCount * cos(Math.toRadians(upperPitch.toDouble()))).roundToInt())
        for (i in 0 until upperCount) {
            targets += CaptureTarget("u_$i", CaptureRing.UPPER, (i * 360f) / upperCount, upperPitch)
        }

        val lowerPitch = -upperPitch
        for (i in 0 until upperCount) {
            targets += CaptureTarget("l_$i", CaptureRing.LOWER, (i * 360f) / upperCount, lowerPitch)
        }

        targets += CaptureTarget("zenith", CaptureRing.ZENITH, 0f, 84f)
        targets += CaptureTarget("nadir", CaptureRing.NADIR, 0f, -84f)
        return targets
    }

    private fun saveManifest() {
        try {
            val s = _state.value
            val dir = File(sessionsRoot, s.sessionId).apply { mkdirs() }
            val arr = JSONArray()
            for (t in s.targets) {
                arr.put(JSONObject().apply {
                    put("id", t.id)
                    put("ring", t.ring.name)
                    put("yawDeg", t.yawDeg)
                    put("pitchDeg", t.pitchDeg)
                    put("file", t.capturedFile?.absolutePath ?: JSONObject.NULL)
                })
            }
            val root = JSONObject().apply {
                put("sessionId", s.sessionId)
                put("isPaused", s.isPaused)
                put("targets", arr)
            }
            File(dir, "manifest.json").writeText(root.toString(2))
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to save session manifest", t)
        }
    }

    companion object {
        private const val TAG = "CaptureSessionCtrl"
        private const val HOLD_DURATION_MS = 600L
        private const val ALIGNMENT_THRESHOLD_DEG = 5.5f
        private const val TARGET_OVERLAP = 0.30f
        private const val MIN_JPEG_BYTES = 10_000L

        private fun newSessionId(): String = "session_${System.currentTimeMillis()}"
    }
}
