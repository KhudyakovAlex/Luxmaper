package com.luxmaper.app.link

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.luxmaper.app.camera.HeldLuxMeter
import com.luxmaper.app.camera.HeldLuxMeter.Companion.AIM_DOWN_HINT

data class LuxMeterState(
    val luxText: String,
    val aimHint: String,
    val linkStatus: String
)

/**
 * Второй телефон: основная камера в потолок, по Bluetooth только отвечает на запрос люкса.
 */
class LuxMeterSession(
    context: Context,
    private val onState: (LuxMeterState) -> Unit
) {
    private val main = Handler(Looper.getMainLooper())
    private var luxText = "—"
    private var aimHint = AIM_DOWN_HINT
    private var linkStatus = "Ждём ведущий телефон"
    private val meter = HeldLuxMeter(context) { text, hint ->
        luxText = text
        aimHint = hint
        emit()
    }
    private val bluetooth = LuxMeterBluetooth(
        context = context,
        currentLux = {
            val lux = meter.publishedLux
            lux.takeIf { it.isFinite() }
        },
        onClient = { connected ->
            linkStatus = if (connected) "Ведущий подключён" else "Ждём ведущий телефон"
            emit()
        }
    )

    @Volatile
    private var started = false

    fun start() {
        if (started) return
        started = true
        emit()
        bluetooth.start()
        main.postDelayed(startCamera, 400L)
    }

    fun stop() {
        if (!started) return
        started = false
        main.removeCallbacks(startCamera)
        bluetooth.stop()
        meter.stop()
    }

    private val startCamera = Runnable {
        if (started) meter.start()
    }

    private fun emit() {
        val state = LuxMeterState(luxText, aimHint, linkStatus)
        main.post { onState(state) }
    }
}
