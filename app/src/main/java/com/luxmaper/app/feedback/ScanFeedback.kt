package com.luxmaper.app.feedback

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.sin

/**
 * Сигналы замера. Звук — активный гидролокатор: короткий удар и долгое металлическое затухание с эхом.
 * [play] с count = 1 — старт замера (с вибрацией), count = 2 — конец.
 * [startArWaiting] — серия коротких сигналов с нарастающей частотой, пока ARCore запускается.
 * [playReady] — останавливает ожидание и даёт яркий финальный акцент, когда ARCore готов идти.
 */
class ScanFeedback(context: Context) {

    private val vibrator: Vibrator? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        val manager = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
        manager.defaultVibrator
    } else {
        @Suppress("DEPRECATION")
        context.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
    }

    private val player = Executors.newSingleThreadExecutor()
    private val waitingExecutor = Executors.newSingleThreadExecutor()
    private val waitingToken = AtomicInteger(0)

    fun play(count: Int) {
        if (count <= 0) return
        stopArWaiting()
        player.execute { playPings(count, vibrate = true) }
    }

    /** Последовательность нарастающих по частоте коротких сигналов, пока ARCore инициализируется. */
    fun startArWaiting() {
        val token = waitingToken.incrementAndGet()
        waitingExecutor.execute {
            var step = 0
            while (waitingToken.get() == token && !Thread.currentThread().isInterrupted) {
                val freqHz = min(520.0 + step * 85.0, 1200.0)
                playPcm(risingTickPcm(freqHz), TICK_MS.toLong())
                step++
                val deadline = System.currentTimeMillis() + TICK_GAP_MS
                while (waitingToken.get() == token && System.currentTimeMillis() < deadline) {
                    try {
                        Thread.sleep(20)
                    } catch (_: InterruptedException) {
                        return@execute
                    }
                }
            }
        }
    }

    fun stopArWaiting() {
        waitingToken.incrementAndGet()
    }

    fun playReady() {
        stopArWaiting()
        player.execute { playPcm(readyAccentPcm(), READY_MS.toLong()) }
    }

    private fun playPings(count: Int, vibrate: Boolean) {
        repeat(count) { index ->
            if (vibrate) vibrateOnce()
            playPcm(sonarPcm(), PING_MS.toLong())
            if (index < count - 1) {
                try {
                    Thread.sleep(160)
                } catch (_: InterruptedException) {
                    return
                }
            }
        }
    }

    fun release() {
        stopArWaiting()
        player.shutdownNow()
        waitingExecutor.shutdownNow()
    }

    private fun vibrateOnce() {
        val vib = vibrator ?: return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vib.vibrate(VibrationEffect.createOneShot(160, VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                @Suppress("DEPRECATION")
                vib.vibrate(160)
            }
        } catch (_: Throwable) {
        }
    }

    private fun playPcm(pcm: ShortArray, durationMs: Long) {
        val track = try {
            AudioTrack(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build(),
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build(),
                pcm.size * 2,
                AudioTrack.MODE_STATIC,
                AudioManager.AUDIO_SESSION_ID_GENERATE
            )
        } catch (_: Throwable) {
            return
        }
        try {
            track.write(pcm, 0, pcm.size)
            track.play()
            Thread.sleep(durationMs)
        } catch (_: Throwable) {
        } finally {
            try {
                track.stop()
            } catch (_: Throwable) {
            }
            track.release()
        }
    }

    private fun sonarPcm(): ShortArray {
        val n = SAMPLE_RATE * PING_MS / 1000
        val pcm = ShortArray(n)
        for (i in 0 until n) {
            val t = i.toDouble() / SAMPLE_RATE
            val sample = pingAt(t) + 0.55 * pingAt(t - 0.19) + 0.22 * pingAt(t - 0.40)
            pcm[i] = (sample.coerceIn(-1.0, 1.0) * 30000.0).toInt().toShort()
        }
        return pcm
    }

    /** Короткий умеренный тик ожидания с заданной частотой. */
    private fun risingTickPcm(freqHz: Double): ShortArray {
        val n = SAMPLE_RATE * TICK_MS / 1000
        val pcm = ShortArray(n)
        for (i in 0 until n) {
            val t = i.toDouble() / SAMPLE_RATE
            val attack = (t / 0.004).coerceAtMost(1.0)
            val decay = exp(-t / 0.032)
            val body = sin(2.0 * PI * freqHz * t) + 0.20 * sin(2.0 * PI * freqHz * 2.0 * t)
            val sample = attack * decay * body * 0.48
            pcm[i] = (sample.coerceIn(-1.0, 1.0) * 30000.0).toInt().toShort()
        }
        return pcm
    }

    /** Яркий финальный акцент готовности ARCore: высокий звонкий удар с квинтой и хвостом. */
    private fun readyAccentPcm(): ShortArray {
        val n = SAMPLE_RATE * READY_MS / 1000
        val pcm = ShortArray(n)
        for (i in 0 until n) {
            val t = i.toDouble() / SAMPLE_RATE
            val attack = (t / 0.003).coerceAtMost(1.0)
            val decay = exp(-t / 0.14)
            val f1 = 1380.0
            val f2 = 2070.0
            val body = 0.72 * sin(2.0 * PI * f1 * t) +
                0.35 * sin(2.0 * PI * f2 * t) +
                0.15 * sin(2.0 * PI * f1 * 2.0 * t)
            val echo = if (t > 0.13) {
                val te = t - 0.13
                0.40 * exp(-te / 0.11) * sin(2.0 * PI * f1 * te)
            } else {
                0.0
            }
            val sample = attack * decay * body + echo
            pcm[i] = (sample.coerceIn(-1.0, 1.0) * 31500.0).toInt().toShort()
        }
        return pcm
    }

    /** Удар ~1 кГц с обертонами и экспоненциальным хвостом, как пинг активного сонара. */
    private fun pingAt(t: Double): Double {
        if (t < 0.0) return 0.0
        val attack = (t / 0.003).coerceAtMost(1.0)
        val decay = exp(-t / 0.17)
        val f = 1040.0
        val body = sin(2.0 * PI * f * t) +
            0.32 * sin(2.0 * PI * f * 2.0 * t) +
            0.10 * sin(2.0 * PI * f * 3.0 * t)
        return attack * decay * body
    }

    private companion object {
        const val SAMPLE_RATE = 44100
        const val PING_MS = 720
        const val TICK_MS = 85
        const val TICK_GAP_MS = 155L
        const val READY_MS = 460
    }
}
