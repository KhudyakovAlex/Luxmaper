package com.luxmaper.app.positioning

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import kotlin.math.atan2
import kotlin.math.sqrt

data class PdrUpdate(
    val rawHeadingRad: Float,
    val stepDetected: Boolean,
    val stepLengthMeters: Float
)

/**
 * Инерциальный трекер шагов и поворота (PDR — Pedestrian Dead Reckoning).
 * - Направление взгляда: Game Rotation Vector (безгимбальная формула для наклона 0°..90°).
 * - Шаги: детектор пиков по ЧИСТОЙ вертикальной проекции ускорения (вдоль вектора гравитации),
 *   откалиброванный под плавную ходьбу в помещении с телефоном в руках.
 */
class PdrTracker(
    context: Context,
    private val onUpdate: (PdrUpdate) -> Unit
) : SensorEventListener {

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val rotationSensor: Sensor? =
        sensorManager.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
            ?: sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
    private val accelSensor: Sensor? =
        sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)

    private val rotationMatrix = FloatArray(9)
    private val rotationLock = Any()

    @Volatile
    var baseStepLengthMeters: Float = 0.72f

    private var currentHeadingRad: Float = 0f
    private var hasHeading: Boolean = false
    private var hasRotationMatrix: Boolean = false

    fun copyLatestRotationMatrix(out: FloatArray): Boolean {
        synchronized(rotationLock) {
            if (!hasRotationMatrix) return false
            System.arraycopy(rotationMatrix, 0, out, 0, 9)
            return true
        }
    }

    // Детектор шагов по вертикальной проекции ускорения
    private var gravityEst: Float = 9.81f
    private var filteredVertAccel: Float = 0f
    private var inPeak: Boolean = false
    private var peakMax: Float = 0f
    private var valleyMin: Float = 0f
    private var lastStepTimeMs: Long = 0L
    private var lastHeadingEmitMs: Long = 0L

    val isAvailable: Boolean
        get() = rotationSensor != null && accelSensor != null

    fun start() {
        rotationSensor?.let {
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
            Sensor.TYPE_GAME_ROTATION_VECTOR,
            Sensor.TYPE_ROTATION_VECTOR -> handleRotation(event.values)
            Sensor.TYPE_ACCELEROMETER -> handleAccelerometer(event.values)
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private fun handleRotation(values: FloatArray) {
        val fwdX: Float
        val fwdY: Float
        synchronized(rotationLock) {
            SensorManager.getRotationMatrixFromVector(rotationMatrix, values)
            hasRotationMatrix = true
            fwdX = rotationMatrix[1] - rotationMatrix[2]
            fwdY = rotationMatrix[4] - rotationMatrix[5]
        }

        if (fwdX * fwdX + fwdY * fwdY > 0.0001f) {
            currentHeadingRad = atan2(fwdX, fwdY)
            hasHeading = true

            val now = System.currentTimeMillis()
            if (now - lastHeadingEmitMs >= 33L) {
                lastHeadingEmitMs = now
                onUpdate(
                    PdrUpdate(
                        rawHeadingRad = currentHeadingRad,
                        stepDetected = false,
                        stepLengthMeters = 0f
                    )
                )
            }
        }
    }

    private fun handleAccelerometer(values: FloatArray) {
        val ax = values[0]
        val ay = values[1]
        val az = values[2]

        // Проекция ускорения на мировой вектор «вверх» (+Z_world = 3-я строка rotationMatrix)
        val verticalAccel = if (hasRotationMatrix) {
            ax * rotationMatrix[6] + ay * rotationMatrix[7] + az * rotationMatrix[8]
        } else {
            sqrt(ax * ax + ay * ay + az * az)
        }

        gravityEst = 0.97f * gravityEst + 0.03f * verticalAccel
        val dynVert = verticalAccel - gravityEst
        filteredVertAccel = 0.68f * filteredVertAccel + 0.32f * dynVert

        val now = System.currentTimeMillis()

        if (!inPeak) {
            if (filteredVertAccel < valleyMin) {
                valleyMin = filteredVertAccel
            }
            if (filteredVertAccel > STEP_THRESHOLD_HIGH) {
                inPeak = true
                peakMax = filteredVertAccel
            }
        } else {
            if (filteredVertAccel > peakMax) {
                peakMax = filteredVertAccel
            }
            if (filteredVertAccel < STEP_THRESHOLD_LOW) {
                inPeak = false
                val amplitude = peakMax - valleyMin
                if (now - lastStepTimeMs >= MIN_STEP_INTERVAL_MS &&
                    amplitude >= MIN_PEAK_TO_VALLEY &&
                    hasHeading
                ) {
                    lastStepTimeMs = now
                    // Адаптация длины шага под энергию шага (±15%)
                    val factor = (0.90f + (peakMax - STEP_THRESHOLD_HIGH) * 0.08f)
                        .coerceIn(0.85f, 1.15f)
                    val stepLen = baseStepLengthMeters * factor
                    onUpdate(
                        PdrUpdate(
                            rawHeadingRad = currentHeadingRad,
                            stepDetected = true,
                            stepLengthMeters = stepLen
                        )
                    )
                }
                peakMax = 0f
                valleyMin = 0f
            }
        }
    }

    companion object {
        // Чувствительные пороги для спокойной ходьбы по квартире с телефоном в руках
        private const val STEP_THRESHOLD_HIGH = 0.62f
        private const val STEP_THRESHOLD_LOW = 0.12f
        private const val MIN_PEAK_TO_VALLEY = 0.70f
        private const val MIN_STEP_INTERVAL_MS = 290L
    }
}
