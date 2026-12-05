package com.photo360.camera.sensor

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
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
    val isStable: Boolean = false
)

/**
 * Fuses TYPE_ROTATION_VECTOR, TYPE_GYROSCOPE, and TYPE_ACCELEROMETER into
 * camera-space spherical coordinates (yaw [0, 360), pitch [-90, 90], roll)
 * plus a real-time motion-stability flag.
 */
class SensorFusionEngine(context: Context) : SensorEventListener {

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val rotationSensor = sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
    private val gyroSensor = sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
    private val accelSensor = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)

    private val _orientation = MutableStateFlow(DeviceOrientation())
    val orientation: StateFlow<DeviceOrientation> = _orientation.asStateFlow()

    private val rotationMatrix = FloatArray(9)
    private val remappedMatrix = FloatArray(9)
    private val orientationAngles = FloatArray(3)

    private var latestAngularVel = 0f
    private var latestAccelDelta = 0f
    private var lastAccelMag = 9.81f

    fun hasRequiredSensors(): Boolean =
        rotationSensor != null && gyroSensor != null && accelSensor != null

    fun start() {
        rotationSensor?.let {
            sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME)
        }
        gyroSensor?.let {
            sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME)
        }
        accelSensor?.let {
            sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME)
        }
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
                SensorManager.getRotationMatrixFromVector(rotationMatrix, event.values)
                // Remap so phone held upright in portrait maps camera Z-axis forward
                SensorManager.remapCoordinateSystem(
                    rotationMatrix,
                    SensorManager.AXIS_X,
                    SensorManager.AXIS_Z,
                    remappedMatrix
                )
                SensorManager.getOrientation(remappedMatrix, orientationAngles)

                val yawDeg = ((Math.toDegrees(orientationAngles[0].toDouble()).toFloat() % 360f) + 360f) % 360f
                val pitchDeg = -Math.toDegrees(orientationAngles[1].toDouble()).toFloat().coerceIn(-90f, 90f)
                val rollDeg = Math.toDegrees(orientationAngles[2].toDouble()).toFloat()

                val stable = latestAngularVel < STABILITY_GYRO_THRESHOLD &&
                    latestAccelDelta < STABILITY_ACCEL_THRESHOLD

                _orientation.value = DeviceOrientation(
                    yawDeg = yawDeg,
                    pitchDeg = pitchDeg,
                    rollDeg = rollDeg,
                    angularVelocityRadPerSec = latestAngularVel,
                    isStable = stable
                )
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    companion object {
        private const val STABILITY_GYRO_THRESHOLD = 0.16f // rad/s
        private const val STABILITY_ACCEL_THRESHOLD = 0.35f // m/s^2 jitter
    }
}
