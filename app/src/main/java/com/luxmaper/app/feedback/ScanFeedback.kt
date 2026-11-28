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
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

/**
 * Сигналы замера. Звук — активный гидролокатор: короткий удар и долгое металлическое затухание с эхом.
 * [play] с count = 1 — старт замера (с вибрацией), count = 2 — конец.
 * [playReady] — один пинг без вибрации, когда ARCore снова готов идти.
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

    fun play(count: Int) {
        if (count <= 0) return
        player.execute { playPings(count, vibrate = true) }
    }

    fun playReady() {
        player.execute { playPings(1, vibrate = false) }
    }

    private fun playPings(count: Int, vibrate: Boolean) {
        repeat(count) { index ->
            if (vibrate) vibrateOnce()
            playPing()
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
        player.shutdownNow()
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

    private fun playPing() {
        val pcm = sonarPcm()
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
            Thread.sleep(PING_MS.toLong())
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
    }
}
