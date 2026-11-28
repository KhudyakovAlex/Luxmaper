package com.luxmaper.app.positioning

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.SystemClock
import kotlin.math.atan2
import kotlin.math.sqrt

data class AttitudeSample(
    val cameraUp: Float,
    val gyroRadPerSec: Float,
    val headingRad: Float,
    val timeMs: Long
)

/**
 * Куда смотрит тыльная камера.
 * cameraUp = 1 — объектив в потолок, 0 — горизонтально вперёд.
 */
class PhoneAttitude(
    context: Context,
    private val onSample: (AttitudeSample) -> Unit
) : SensorEventListener {

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val rotationSensor: Sensor? =
        sensorManager.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
            ?: sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
    private val gyroSensor: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE)

    private val rotationMatrix = FloatArray(9)
    private var gyroRadPerSec = 0f
    private var lastEmitMs = 0L

    fun start() {
        rotationSensor?.let {
            sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME)
        }
        gyroSensor?.let {
            sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME)
        }
    }

    fun stop() {
        sensorManager.unregisterListener(this)
    }

    override fun onSensorChanged(event: SensorEvent) {
        when (event.sensor.type) {
            Sensor.TYPE_GYROSCOPE -> {
                val x = event.values[0]
                val y = event.values[1]
                val z = event.values[2]
                gyroRadPerSec = sqrt(x * x + y * y + z * z)
            }

            Sensor.TYPE_GAME_ROTATION_VECTOR,
            Sensor.TYPE_ROTATION_VECTOR -> {
                try {
                    SensorManager.getRotationMatrixFromVector(rotationMatrix, event.values)
                } catch (_: Throwable) {
                    return
                }
                val now = SystemClock.elapsedRealtime()
                if (now - lastEmitMs < 40L) return
                lastEmitMs = now
                onSample(
                    AttitudeSample(
                        cameraUp = cameraUpComponent(rotationMatrix),
                        gyroRadPerSec = gyroRadPerSec,
                        headingRad = headingRad(rotationMatrix),
                        timeMs = now
                    )
                )
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    companion object {
        const val UP_ENTER = 0.85f
        const val UP_EXIT = 0.40f
        const val STILL_GYRO = 0.45f
        const val STABLE_MS = 400L
        const val WALK_HOLD_MS = 250L

        /** Доля мировой вертикали у оси взгляда тыльной камеры (device −Z). */
        fun cameraUpComponent(rotationMatrix: FloatArray): Float = -rotationMatrix[8]

        /**
         * Безгимбальный азимут (рад, по часовой от +Y мира) по вектору device(+Y − Z).
         * Совпадает по знаку и смыслу с CoordinateTransform.headingFromCameraAxes.
         */
        fun headingRad(rotationMatrix: FloatArray): Float {
            val fwdX = rotationMatrix[1] - rotationMatrix[2]
            val fwdY = rotationMatrix[4] - rotationMatrix[5]
            return if (fwdX * fwdX + fwdY * fwdY > 1e-6f) atan2(fwdX, fwdY) else 0f
        }
    }
}
