package com.luxmaper.app.link

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import com.luxmaper.app.MainActivity
import com.luxmaper.app.R
import com.luxmaper.app.camera.HeldLuxMeter

/**
 * Держит камеру люксометра, когда телефон лежит экраном вниз.
 * Ведущий в это время сам запрашивает люксы.
 */
class LuxMeterService : Service() {

    class LocalBinder(val service: LuxMeterService) : Binder()

    private var session: LuxMeterSession? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var foregroundStarted = false
    private var uiListener: ((LuxMeterState) -> Unit)? = null
    private var latest = LuxMeterState(
        luxText = "—",
        aimHint = HeldLuxMeter.AIM_DOWN_HINT,
        linkStatus = "Запуск люксометра..."
    )

    override fun onCreate() {
        super.onCreate()
        session = LuxMeterSession(this) { state ->
            latest = state
            uiListener?.invoke(state)
        }
    }

    override fun onBind(intent: Intent?): IBinder = LocalBinder(this)

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try {
            startAsForeground()
        } catch (_: Exception) {
            latest = latest.copy(linkStatus = "Разрешите уведомления, чтобы камера работала экраном вниз")
            uiListener?.invoke(latest)
            stopSelf()
            return START_NOT_STICKY
        }
        acquireWakeLock()
        session?.start()
        return START_NOT_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        stopSelf()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        uiListener = null
        session?.stop()
        session = null
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        super.onDestroy()
    }

    fun setUiListener(listener: ((LuxMeterState) -> Unit)?) {
        uiListener = listener
        listener?.invoke(latest)
    }

    private fun startAsForeground() {
        if (foregroundStarted) return
        ensureChannel()
        val openApp = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Люксометр")
            .setContentText("Основная камера в потолок. Ведущий сам забирает замер.")
            .setSmallIcon(R.drawable.ic_lux_meter)
            .setOngoing(true)
            .setContentIntent(openApp)
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        foregroundStarted = true
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT < 26) return
        val manager = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Люксометр",
            NotificationManager.IMPORTANCE_LOW
        )
        channel.setSound(null, null)
        manager.createNotificationChannel(channel)
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val power = getSystemService(POWER_SERVICE) as PowerManager
        wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "luxmaper:luxmeter").apply {
            setReferenceCounted(false)
            acquire(4 * 60 * 60 * 1000L)
        }
    }

    private companion object {
        const val CHANNEL_ID = "lux_meter"
        const val NOTIFICATION_ID = 42
    }
}
