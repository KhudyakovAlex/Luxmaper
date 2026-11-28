package com.luxmaper.app.link

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.BluetoothSocket
import android.content.Context
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.IOException
import java.io.InputStreamReader
import java.io.OutputStreamWriter

/**
 * Телефон-люксометр принимает запросы ведущего и отвечает текущим люксом.
 */
@SuppressLint("MissingPermission")
class LuxMeterBluetooth(
    context: Context,
    private val currentLux: () -> Float?,
    private val onClient: (connected: Boolean) -> Unit
) {
    private val appContext = context.applicationContext
    private var server: BluetoothServerSocket? = null
    private var client: BluetoothSocket? = null
    private var acceptThread: Thread? = null

    @Volatile
    private var running = false

    fun start() {
        if (running) return
        val adapter = appContext.bluetoothAdapter()
        if (adapter == null || !adapter.isEnabled) {
            onClient(false)
            return
        }
        running = true
        val thread = Thread({
            try {
                val listen = adapter.listenUsingInsecureRfcommWithServiceRecord(
                    LuxLink.SERVICE_NAME,
                    LuxLink.SERVICE_UUID
                )
                server = listen
                while (running) {
                    val accepted = listen.accept()
                    closeQuietly(client)
                    client = accepted
                    onClient(true)
                    try {
                        serve(accepted)
                    } finally {
                        if (client == accepted) client = null
                        closeQuietly(accepted)
                        onClient(false)
                    }
                }
            } catch (_: IOException) {
                if (running) onClient(false)
            } catch (_: SecurityException) {
                onClient(false)
            }
        }, "lux-bt-accept")
        acceptThread = thread
        thread.start()
    }

    fun stop() {
        running = false
        closeQuietly(client)
        client = null
        closeQuietly(server)
        server = null
        acceptThread?.interrupt()
        acceptThread = null
    }

    private fun serve(socket: BluetoothSocket) {
        val reader = BufferedReader(InputStreamReader(socket.inputStream, Charsets.UTF_8))
        val writer = BufferedWriter(OutputStreamWriter(socket.outputStream, Charsets.UTF_8))
        while (running) {
            val line = reader.readLine() ?: break
            if (line.trim() != LuxLink.REQUEST) continue
            val lux = currentLux()
            writer.write(if (lux == null || !lux.isFinite()) LuxLink.NONE else LuxLink.encode(lux))
            writer.newLine()
            writer.flush()
        }
    }
}

internal fun Context.bluetoothAdapter() =
    (getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter

internal fun closeQuietly(closeable: AutoCloseable?) {
    try {
        closeable?.close()
    } catch (_: Throwable) {
    }
}
