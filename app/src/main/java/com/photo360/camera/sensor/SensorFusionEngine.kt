package com.photo360.camera.sensor

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.util.Log
import android.view.Surface
import com.photo360.camera.geometry.OrientationSample
import com.photo360.camera.geometry.OrientationTracker
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.abs
import kotlin.math.sqrt

data class DeviceOrientation(
    val yawDeg: Float = 0f,
    val pitchDeg: Float = 0f,
    val rollDeg: Float = 0f,
    val angularVelocityRadPerSec: Float = 0f,
    val isStable: Boolean = false,
    val sensorAccuracy: Int = SensorManager.SENSOR_STATUS_UNRELIABLE,
    val timestampNs: Long = 0L,
    val quaternion: FloatArray = floatArrayOf(1f, 0f, 0f, 0f)
) {
    fun toOrientationSample(): OrientationSample = OrientationSample(
        yawDeg = yawDeg.toDouble(),
        pitchDeg = pitchDeg.toDouble(),
        rollDeg = rollDeg.toDouble(),
        angularVelocityRadPerSec = angularVelocityRadPerSec.toDouble(),
        timestampMs = timestampNs / 1_000_000L
    )
}

/**
 * Fuses TYPE_ROTATION_VECTOR, TYPE_GYROSCOPE, and TYPE_ACCELEROMETER into
 * CaptureGeometryEngine-compatible spherical coordinates (yaw [-180, 180), pitch [-90, 90], roll),
 * with screen rotation compensation, yaw calibration, accuracy monitoring, and timestamp buffering.
 */
class SensorFusionEngine(
    context: Context,
    val historyBuffer: OrientationHistoryBuffer = OrientationHistoryBuffer()
) : SensorEventListener {

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val rotationSensor = sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
    private val gyroSensor = sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
    private val accelSensor = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)

    private val _orientation = MutableStateFlow(DeviceOrientation())
    val orientation: StateFlow<DeviceOrientation> = _orientation.asStateFlow()

    private val rotationMatrix = FloatArray(9)
    private val remappedMatrix = FloatArray(9)
    private val orientationAngles = FloatArray(3)
    private val quaternion = FloatArray(4)

    @Volatile
    private var displayRotation: Int = Surface.ROTATION_0

    @Volatile
    private var yawCalibrationOffsetDeg: Double = 0.0

    private var rawYawDeg: Double = 0.0
    private var latestAngularVel = 0f
    private var latestAccelDelta = 0f
    private var lastAccelMag = 9.81f
    private var currentAccuracy = SensorManager.SENSOR_STATUS_ACCURACY_MEDIUM

    fun hasRequiredSensors(): Boolean =
        rotationSensor != null && gyroSensor != null && accelSensor != null

    fun setDisplayRotation(rotation: Int) {
        displayRotation = rotation
    }

    fun calibrateZeroYaw() {
        yawCalibrationOffsetDeg = rawYawDeg
        Log.i(TAG, "Calibrated zero yaw offset to $yawCalibrationOffsetDeg deg")
    }

    fun resetCalibration() {
        yawCalibrationOffsetDeg = 0.0
    }

    fun start() {
        historyBuffer.clear()
        rotationSensor?.let { sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
        gyroSensor?.let { sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
        accelSensor?.let { sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
    }

    fun stop() {
        sensorManager.unregisterListener(this)
    }

    override fun onSensorChanged(event: SensorEvent) {
        when (event.sensor.type) {
            Sensor.TYPE_GYROSCOPE -> {
                val gx = event.values[0]
                val gy = event.values[1]
                val gz = event.values[2]
                latestAngularVel = sqrt(gx * gx + gy * gy + gz * gz)
            }
            Sensor.TYPE_ACCELEROMETER -> {
                val ax = event.values[0]
                val ay = event.values[1]
                val az = event.values[2]
                val mag = sqrt(ax * ax + ay * ay + az * az)
                latestAccelDelta = abs(mag - lastAccelMag)
                lastAccelMag = mag
            }
            Sensor.TYPE_ROTATION_VECTOR -> {
                SensorManager.getQuaternionFromVector(quaternion, event.values)
                SensorManager.getRotationMatrixFromVector(rotationMatrix, event.values)
                remapForDisplayRotation(displayRotation, rotationMatrix, remappedMatrix)
                SensorManager.getOrientation(remappedMatrix, orientationAngles)

                rawYawDeg = Math.toDegrees(orientationAngles[0].toDouble())
                val calibratedYaw = OrientationHistoryBuffer.normalizeYaw180(rawYawDeg - yawCalibrationOffsetDeg)
                val pitchDeg = (-Math.toDegrees(orientationAngles[1].toDouble())).coerceIn(-90.0, 90.0)
                val rollDeg = OrientationHistoryBuffer.normalizeYaw180(Math.toDegrees(orientationAngles[2].toDouble()))

                val stable = latestAngularVel < STABILITY_GYRO_THRESHOLD &&
                    latestAccelDelta < STABILITY_ACCEL_THRESHOLD

                val sample = OrientationSample(
                    yawDeg = calibratedYaw,
                    pitchDeg = pitchDeg,
                    rollDeg = rollDeg,
                    angularVelocityRadPerSec = latestAngularVel.toDouble(),
                    timestampMs = event.timestamp / 1_000_000L
                )
                historyBuffer.record(TimestampedOrientation(event.timestamp, sample, quaternion.clone()))

                _orientation.value = DeviceOrientation(
                    yawDeg = calibratedYaw.toFloat(),
                    pitchDeg = pitchDeg.toFloat(),
                    rollDeg = rollDeg.toFloat(),
                    angularVelocityRadPerSec = latestAngularVel,
                    isStable = stable,
                    sensorAccuracy = currentAccuracy,
                    timestampNs = event.timestamp,
                    quaternion = quaternion.clone()
                )
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {
        if (sensor?.type == Sensor.TYPE_ROTATION_VECTOR) {
            currentAccuracy = accuracy
            if (accuracy == SensorManager.SENSOR_STATUS_UNRELIABLE) {
                Log.w(TAG, "Rotation vector accuracy unreliable; compass figure-8 calibration recommended.")
            }
        }
    }

    companion object {
        private const val TAG = "SensorFusionEngine"
        private const val STABILITY_GYRO_THRESHOLD = 0.16f // rad/s
        private const val STABILITY_ACCEL_THRESHOLD = 0.35f // m/s^2

        fun remapForDisplayRotation(rotation: Int, inR: FloatArray, outR: FloatArray) {
            when (rotation) {
                Surface.ROTATION_90 -> SensorManager.remapCoordinateSystem(
                    inR, SensorManager.AXIS_Z, SensorManager.AXIS_MINUS_X, outR
                )
                Surface.ROTATION_180 -> SensorManager.remapCoordinateSystem(
                    inR, SensorManager.AXIS_MINUS_X, SensorManager.AXIS_MINUS_Z, outR
                )
                Surface.ROTATION_270 -> SensorManager.remapCoordinateSystem(
                    inR, SensorManager.AXIS_MINUS_Z, SensorManager.AXIS_X, outR
                )
                else -> SensorManager.remapCoordinateSystem(
                    inR, SensorManager.AXIS_X, SensorManager.AXIS_Z, outR
                )
            }
        }
    }
}
