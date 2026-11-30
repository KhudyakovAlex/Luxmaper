package com.luxophone.app.camera

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Детектор переворота телефона экраном вниз по акселерометру с гистерезисом и антидребезгом.
 */
class FlipDetector(context: Context) : SensorEventListener {

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val accelerometer: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)

    private val _isFaceDown = MutableStateFlow(false)
    val isFaceDown: StateFlow<Boolean> = _isFaceDown.asStateFlow()

    private var candidateFaceDown: Boolean? = null
    private var candidateSinceMs: Long = 0L

    fun start() {
        accelerometer?.let {
            sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_UI)
        }
    }

    fun stop() {
        sensorManager.unregisterListener(this)
        candidateFaceDown = null
        candidateSinceMs = 0L
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (event.sensor.type != Sensor.TYPE_ACCELEROMETER) return
        val z = event.values[2]
        val now = System.currentTimeMillis()
        val current = _isFaceDown.value

        val wantState: Boolean? = when {
            !current && z < FACE_DOWN_THRESHOLD -> true
            current && z > FACE_UP_THRESHOLD -> false
            else -> null
        }

        if (wantState == null) {
            candidateFaceDown = null
            candidateSinceMs = 0L
            return
        }

        if (candidateFaceDown != wantState) {
            candidateFaceDown = wantState
            candidateSinceMs = now
        } else {
            val requiredHoldMs = if (wantState) HOLD_DOWN_MS else HOLD_UP_MS
            if (now - candidateSinceMs >= requiredHoldMs) {
                _isFaceDown.value = wantState
                candidateFaceDown = null
                candidateSinceMs = 0L
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    companion object {
        // Ось Z направлена из экрана вверх: экраном вверх ~ +9.8, экраном вниз ~ -9.8
        private const val FACE_DOWN_THRESHOLD = -6.5f
        private const val FACE_UP_THRESHOLD = 4.0f
        private const val HOLD_DOWN_MS = 350L
        private const val HOLD_UP_MS = 250L
    }
}
