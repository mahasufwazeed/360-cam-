package com.photo360.camera.capture

import android.content.Context
import android.util.Log
import com.photo360.camera.camera.CameraController
import com.photo360.camera.camera.CameraCharacteristicsInfo
import com.photo360.camera.geometry.CaptureGeometryEngine
import com.photo360.camera.geometry.CaptureProgressSnapshot
import com.photo360.camera.geometry.CaptureSessionManager
import com.photo360.camera.geometry.CaptureTarget
import com.photo360.camera.geometry.OrientationSample
import com.photo360.camera.geometry.OrientationTracker
import com.photo360.camera.geometry.ValidationResult
import com.photo360.camera.sensor.DeviceOrientation
import com.photo360.camera.sensor.OrientationHistoryBuffer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import kotlin.math.abs
import kotlin.math.atan2

data class CapturedFrameMetadata(
    val targetId: Int,
    val file: File,
    val imageTimestampNs: Long,
    val syncedOrientation: OrientationSample,
    val quaternion: FloatArray,
    val width: Int,
    val height: Int,
    val rotationDegrees: Int
)

data class SynchronizedCaptureUiState(
    val sessionId: String = "",
    val targets: List<CaptureTarget> = emptyList(),
    val progress: CaptureProgressSnapshot = CaptureProgressSnapshot(0, 0, 0, 0, false, false, false, false, 0f),
    val alignedTarget: CaptureTarget? = null,
    val holdProgress: Float = 0f,
    val arrowVisible: Boolean = false,
    val arrowAngleDeg: Float = 0f,
    val isPaused: Boolean = false,
    val isCapturing: Boolean = false,
    val inFloorCapture: Boolean = false,
    val lastError: String? = null,
    val capturedMetadata: Map<Int, CapturedFrameMetadata> = emptyMap()
)

/**
 * Connects CameraController + SensorFusionEngine (OrientationHistoryBuffer) + CaptureSessionManager.
 * Enforces stability gating, hold-to-capture, cooldown, duplicate prevention, and timestamp sync.
 */
class SynchronizedCaptureCoordinator(
    private val context: Context,
    private val cameraController: CameraController,
    private val historyBuffer: OrientationHistoryBuffer,
    private val scope: CoroutineScope,
    private val geometryEngine: CaptureGeometryEngine = CaptureGeometryEngine(),
    private val sessionManager: CaptureSessionManager = CaptureSessionManager(geometryEngine = geometryEngine)
) {
    private val sessionsRoot = File(context.filesDir, "sessions").apply { mkdirs() }
    private val _uiState = MutableStateFlow(SynchronizedCaptureUiState())
    val uiState: StateFlow<SynchronizedCaptureUiState> = _uiState.asStateFlow()

    private var holdTargetId: Int = -1
    private var holdStartMs: Long = 0L
    private var lastCaptureEndMs: Long = 0L
    private val inFlightTargetIds = HashSet<Int>()

    fun startNewSession(cameraInfo: CameraCharacteristicsInfo) {
        val id = "session_${System.currentTimeMillis()}"
        cameraController.setExposureAndWhiteBalanceLock(false)
        sessionManager.startSession(id, cameraInfo.verticalFovDeg.toDouble(), cameraInfo.minZoom)
        holdTargetId = -1
        holdStartMs = 0L
        lastCaptureEndMs = 0L
        inFlightTargetIds.clear()
        publishState(capturedMetadata = emptyMap(), lastError = null)
        persistManifest()
        Log.i(TAG, "Started session $id with ${sessionManager.getTargets().size} targets (camFov=${sessionManager.camFovDeg})")
    }

    fun pause() {
        sessionManager.pause()
        holdTargetId = -1
        holdStartMs = 0L
        publishState(holdProgress = 0f)
        persistManifest()
    }

    fun resume() {
        sessionManager.resume()
        publishState(lastError = null)
    }

    fun setFloorCaptureEnabled(enabled: Boolean) {
        sessionManager.inFloorCapture = enabled
        publishState()
    }

    fun retakeTarget(targetId: Int) {
        if (sessionManager.retakeTarget(targetId)) {
            val meta = _uiState.value.capturedMetadata.toMutableMap()
            meta.remove(targetId)?.file?.delete()
            publishState(capturedMetadata = meta, lastError = null)
            persistManifest()
        }
    }

    fun onOrientationUpdate(orientation: DeviceOrientation, nowMs: Long = System.currentTimeMillis()) {
        val current = _uiState.value
        if (current.isPaused || current.isCapturing || current.targets.isEmpty()) return

        val sample = orientation.toOrientationSample()
        val next = sessionManager.nextTarget(sample)

        if (next == null) {
            holdTargetId = -1
            publishState(alignedTarget = null, holdProgress = 0f, arrowVisible = false)
            return
        }

        // Compute directional guidance arrow toward [next]
        val dYaw = OrientationTracker.angleDiffWrapped(next.yawDeg, sample.yawDeg)
        val dPitch = next.pitchDeg - sample.pitchDeg
        val arrowDeg = Math.toDegrees(atan2(-dPitch, dYaw)).toFloat() + 90f
        val withinHold = geometryEngine.isWithinHoldThreshold(next, sample, HOLD_DELTA_DEG)
        val inCooldown = (nowMs - lastCaptureEndMs) < CAPTURE_COOLDOWN_MS

        if (!withinHold || !orientation.isStable || inCooldown || inFlightTargetIds.contains(next.id)) {
            holdTargetId = -1
            holdStartMs = 0L
            publishState(
                alignedTarget = next,
                holdProgress = 0f,
                arrowVisible = !withinHold,
                arrowAngleDeg = arrowDeg
            )
            return
        }

        if (holdTargetId != next.id) {
            holdTargetId = next.id
            holdStartMs = nowMs
            publishState(alignedTarget = next, holdProgress = 0f, arrowVisible = false)
            return
        }

        val progress = ((nowMs - holdStartMs).toFloat() / HOLD_DURATION_MS).coerceIn(0f, 1f)
        publishState(alignedTarget = next, holdProgress = progress, arrowVisible = false)

        if (progress >= 1f) {
            holdTargetId = -1
            holdStartMs = 0L
            triggerCapture(next, orientation)
        }
    }

    fun manualCapture(orientation: DeviceOrientation) {
        val current = _uiState.value
        if (current.isPaused || current.isCapturing) return
        if (!orientation.isStable || orientation.angularVelocityRadPerSec > MAX_CAPTURE_ANGULAR_VEL) {
            publishState(lastError = "Device moving too fast — hold steady before capturing.")
            return
        }
        val target = sessionManager.nextTarget(orientation.toOrientationSample()) ?: return
        val dYaw = if (target.isPolar) 0.0 else abs(OrientationTracker.angleDiffWrapped(target.yawDeg, orientation.yawDeg.toDouble()))
        val dPitch = abs(target.pitchDeg - orientation.pitchDeg.toDouble())
        if (dYaw > 12.0 || dPitch > 12.0) {
            publishState(lastError = "Align closer to target ${target.ring.wireName} before capturing.")
            return
        }
        triggerCapture(target, orientation)
    }

    private fun triggerCapture(target: CaptureTarget, fallbackOrientation: DeviceOrientation) {
        if (target.isCaptured || !inFlightTargetIds.add(target.id)) return
        publishState(isCapturing = true, holdProgress = 0f, lastError = null)

        scope.launch(Dispatchers.IO) {
            try {
                val sessionDir = File(sessionsRoot, sessionManager.sessionId).apply { mkdirs() }
                val outFile = File(sessionDir, "img_${target.id}.jpg")
                val frame = cameraController.captureFrame(outFile)

                // Synchronize orientation to the actual hardware ImageProxy.imageInfo.timestamp
                val synced = historyBuffer.lookupAtTimestamp(frame.imageTimestampNs)
                val syncedSample = synced?.sample ?: fallbackOrientation.toOrientationSample()
                val syncedQuat = synced?.quaternion ?: fallbackOrientation.quaternion

                if (synced == null) {
                    Log.w(TAG, "No sensor sample within 200ms of image timestamp ${frame.imageTimestampNs}; using latest sample.")
                }

                when (val res = sessionManager.recordCapture(target.id, outFile.absolutePath, syncedSample)) {
                    is ValidationResult.Valid -> {
                        if (sessionManager.getProgress().capturedCount == 1) {
                            cameraController.setExposureAndWhiteBalanceLock(true)
                        }
                        val meta = _uiState.value.capturedMetadata.toMutableMap()
                        meta[target.id] = CapturedFrameMetadata(
                            targetId = target.id,
                            file = outFile,
                            imageTimestampNs = frame.imageTimestampNs,
                            syncedOrientation = syncedSample,
                            quaternion = syncedQuat,
                            width = frame.width,
                            height = frame.height,
                            rotationDegrees = frame.rotationDegrees
                        )
                        lastCaptureEndMs = System.currentTimeMillis()
                        publishState(isCapturing = false, capturedMetadata = meta, lastError = null)
                        persistManifest()
                    }
                    is ValidationResult.Invalid -> {
                        outFile.delete()
                        lastCaptureEndMs = System.currentTimeMillis()
                        publishState(isCapturing = false, lastError = res.reason)
                    }
                }
            } catch (t: Throwable) {
                Log.e(TAG, "Capture failed for target ${target.id}", t)
                lastCaptureEndMs = System.currentTimeMillis()
                publishState(isCapturing = false, lastError = t.message ?: "Capture failed")
            } finally {
                inFlightTargetIds.remove(target.id)
            }
        }
    }

    private fun persistManifest() {
        try {
            val dir = File(sessionsRoot, sessionManager.sessionId).apply { mkdirs() }
            File(dir, "session_manifest.json").writeText(sessionManager.toJson())
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to persist session_manifest.json", t)
        }
    }

    private fun publishState(
        alignedTarget: CaptureTarget? = _uiState.value.alignedTarget,
        holdProgress: Float = _uiState.value.holdProgress,
        arrowVisible: Boolean = _uiState.value.arrowVisible,
        arrowAngleDeg: Float = _uiState.value.arrowAngleDeg,
        isCapturing: Boolean = _uiState.value.isCapturing,
        lastError: String? = _uiState.value.lastError,
        capturedMetadata: Map<Int, CapturedFrameMetadata> = _uiState.value.capturedMetadata
    ) {
        _uiState.value = SynchronizedCaptureUiState(
            sessionId = sessionManager.sessionId,
            targets = sessionManager.getTargets(),
            progress = sessionManager.getProgress(),
            alignedTarget = alignedTarget,
            holdProgress = holdProgress,
            arrowVisible = arrowVisible,
            arrowAngleDeg = arrowAngleDeg,
            isPaused = sessionManager.isPaused,
            isCapturing = isCapturing,
            inFloorCapture = sessionManager.inFloorCapture,
            lastError = lastError,
            capturedMetadata = capturedMetadata
        )
    }

    companion object {
        private const val TAG = "SyncCaptureCoord"
        private const val HOLD_DURATION_MS = 600L
        private const val CAPTURE_COOLDOWN_MS = 800L
        private const val HOLD_DELTA_DEG = 5.5
        private const val MAX_CAPTURE_ANGULAR_VEL = 0.20f
    }
}
