package com.luxmaper.app.camera

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.luxmaper.app.link.LuxLink
import com.luxmaper.app.positioning.PhoneAttitude

/**
 * Люксометр второго телефона: ширик включён постоянно, телефон перевёрнут в потолок.
 * Наружу отдаётся среднее за последнюю секунду, и только пока объектив смотрит вверх.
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

    @Volatile
    private var cameraUp = 0f

    @Volatile
    private var hasAttitude = false

    @Volatile
    var publishedLux: Float = Float.NaN
        private set

    private var controller: UltrawideCameraController? = null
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
        val camera = UltrawideCameraController(
            context = appContext,
            onCameraSelected = {},
            onLumaFrame = { _, _ -> },
            onError = { err -> main.post { onUi("—", err) } },
            onBrightness = { mean, exposureNs, iso -> onFrame(mean, exposureNs, iso) }
        )
        controller = camera
        camera.start()
    }

    fun stop() {
        if (!started) return
        started = false
        publishedLux = Float.NaN
        attitude.stop()
        controller?.stop()
        controller = null
        synchronized(samples) { samples.clear() }
    }

    private fun onFrame(mean: Float, exposureNs: Long, iso: Int) {
        val lux = LuxEstimator.estimate(mean, exposureNs, iso) ?: return
        val now = SystemClock.elapsedRealtime()
        val average = synchronized(samples) {
            samples.addLast(Sample(now, lux))
            while (samples.isNotEmpty() && now - samples.first().timeMs > WINDOW_MS) {
                samples.removeFirst()
            }
            if (samples.isEmpty() || now - samples.last().timeMs > WINDOW_MS) {
                null
            } else {
                LuxEstimator.average(samples.map { it.lux })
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
            aimed -> "Ширик в потолок. Запрос каждые ${LuxLink.POLL_INTERVAL_MS / 1000} с"
            else -> "Переверните телефон шириком в потолок"
        }
        main.post { onUi(text, hint) }
    }

    private data class Sample(val timeMs: Long, val lux: Float)

    private companion object {
        const val WINDOW_MS = 1000L
    }
}
