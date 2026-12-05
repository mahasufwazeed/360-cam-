package com.photo360.camera.capture

import java.io.File

enum class CaptureRing {
    HORIZON,
    UPPER,
    LOWER,
    ZENITH,
    NADIR
}

data class CaptureTarget(
    val id: String,
    val ring: CaptureRing,
    val yawDeg: Float,
    val pitchDeg: Float,
    val capturedFile: File? = null,
    val capturedYawDeg: Float? = null,
    val capturedPitchDeg: Float? = null
) {
    val isCaptured: Boolean get() = capturedFile != null && capturedFile.exists()
}

data class CaptureSessionState(
    val sessionId: String,
    val targets: List<CaptureTarget> = emptyList(),
    val isPaused: Boolean = false,
    val alignedTargetId: String? = null,
    val holdProgress: Float = 0f,
    val isCapturing: Boolean = false,
    val lastError: String? = null
) {
    val capturedCount: Int get() = targets.count { it.isCaptured }
    val totalCount: Int get() = targets.size
    val isComplete: Boolean get() = totalCount > 0 && capturedCount == totalCount
}
