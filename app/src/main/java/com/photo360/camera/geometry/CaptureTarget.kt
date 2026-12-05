package com.photo360.camera.geometry

enum class DotType {
    NORMAL,
    CEILING,
    FLOOR
}

enum class CaptureStatus {
    NOT_CAPTURED,
    HOLDING,
    CAPTURING,
    CAPTURED
}

enum class RingName(val wireName: String) {
    BOTTOM("bottom"),
    MIDDLE("middle"),
    TOP("top"),
    CEILING("ceiling"),
    FLOOR("floor")
}

data class CaptureTarget(
    val id: Int,
    val type: DotType,
    val ring: RingName,
    val yawDeg: Double,
    val pitchDeg: Double,
    val status: CaptureStatus = CaptureStatus.NOT_CAPTURED,
    val imagePath: String? = null,
    val capturedYawDeg: Double? = null,
    val capturedPitchDeg: Double? = null
) {
    val isPolar: Boolean
        get() = type == DotType.CEILING || type == DotType.FLOOR

    val isCaptured: Boolean
        get() = status == CaptureStatus.CAPTURED
}
