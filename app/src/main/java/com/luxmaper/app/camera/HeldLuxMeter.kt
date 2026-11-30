package com.luxmaper.app.camera

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.luxmaper.app.calibration.CalibrationChannel
import com.luxmaper.app.calibration.CalibrationCurve
import com.luxmaper.app.calibration.CalibrationRepository
import com.luxmaper.app.link.LuxLink
import com.luxmaper.app.photometry.FrameSample
import com.luxmaper.app.positioning.PhoneAttitude

/**
 * Люксометр второго телефона: основная камера свободна, ширик не открывается.
 * Наружу — линейная кривая по 90% кадра, среднее за последнюю секунду,
 * только пока объектив смотрит вверх.
 */
class HeldLuxMeter(
    context: Context,
    private val onUi: (luxText: String, aimHint: String) -> Unit
) {
    private val appContext = context.applicationContext
    private val hasRotationSensor: Boolean
    private val attitude: PhoneAttitude
    private val main = Handler(Looper.getMainLooper())
    private val samples = ArrayDeque<Sample>()
    private val curve = CalibrationCurve(
        CalibrationRepository(appContext).loadPoints(CalibrationChannel.MAIN_90)
    )

    @Volatile
    private var cameraUp = 0f

    @Volatile
    private var hasAttitude = false

    @Volatile
    var publishedLux: Float = Float.NaN
        private set

    private var meter: MainCameraMeter? = null
    private var started = false
    private var lastUiMs = 0L

    init {
        val sensors = appContext.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        hasRotationSensor = sensors.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR) != null ||
            sensors.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR) != null
        attitude = PhoneAttitude(appContext) { sample ->
            cameraUp = sample.cameraUp
            hasAttitude = true
        }
    }

    fun start() {
        if (started) return
        started = true
        if (!hasRotationSensor) {
            main.post { onUi("—", "Нет датчика ориентации") }
        }
        attitude.start()
        val camera = MainCameraMeter(
            context = appContext,
            onSample = { sample -> onSample(sample) },
            onError = { err ->
                publishedLux = Float.NaN
                synchronized(samples) { samples.clear() }
                main.post { onUi("—", err) }
            }
        )
        meter = camera
        camera.start()
    }

    fun stop() {
        if (!started) return
        started = false
        publishedLux = Float.NaN
        attitude.stop()
        meter?.stop()
        meter = null
        synchronized(samples) { samples.clear() }
    }

    private fun onSample(sample: FrameSample) {
        val lux = curve.evaluateLinear(sample.rawSignal90).lux.toFloat()
        if (!lux.isFinite() || lux <= 0f) return
        val now = SystemClock.elapsedRealtime()
        val average = synchronized(samples) {
            samples.addLast(Sample(now, lux))
            while (samples.isNotEmpty() && now - samples.first().timeMs > WINDOW_MS) {
                samples.removeFirst()
            }
            if (samples.isEmpty() || now - samples.last().timeMs > WINDOW_MS) {
                null
            } else {
                samples.sumOf { it.lux.toDouble() }.toFloat() / samples.size
            }
        }
        val aimed = hasAttitude && cameraUp > PhoneAttitude.UP_ENTER
        publishedLux = if (aimed && average != null) average else Float.NaN
        if (now - lastUiMs < 200L) return
        lastUiMs = now
        val text = average?.toInt()?.toString() ?: "—"
        val hint = when {
            !hasRotationSensor -> "Нет датчика ориентации"
            !hasAttitude -> "Ждём датчик ориентации"
            aimed -> "$AIMED_HINT_PREFIX. Запрос каждые ${LuxLink.POLL_INTERVAL_MS / 1000} с"
            else -> AIM_DOWN_HINT
        }
        main.post { onUi(text, hint) }
    }

    private data class Sample(val timeMs: Long, val lux: Float)

    companion object {
        const val AIMED_HINT_PREFIX = "Основная в потолок"
        const val AIM_DOWN_HINT = "Переверните телефон основной камерой в потолок"
        private const val WINDOW_MS = 1000L
    }
}
