package com.luxmaper.app.link

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.IOException
import java.io.InputStreamReader
import java.io.OutputStreamWriter

/**
 * Ведущий телефон ищет люксометр, подключается и раз в [LuxLink.POLL_INTERVAL_MS]
 * запрашивает текущий люкс.
 */
@SuppressLint("MissingPermission")
class LeadLuxClient(
    context: Context,
    private val onStatus: (String) -> Unit,
    private val onPhones: (List<NearbyPhone>) -> Unit,
    private val onLux: (Float?) -> Unit
) {
    private val appContext = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val devices = LinkedHashMap<String, NearbyPhone>()
    private var receiver: BroadcastReceiver? = null
    private var worker: Thread? = null
    private var socket: BluetoothSocket? = null

    @Volatile
    private var running = false

    @Volatile
    private var targetAddress: String? = null

    @Volatile
    private var generation = 0

    fun start() {
        if (running) return
        val adapter = appContext.bluetoothAdapter()
        if (adapter == null || !adapter.isEnabled) {
            post { onStatus("Включите Bluetooth") }
            return
        }
        running = true
        registerDiscovery()
        addBonded(adapter)
        publishDevices()
        try {
            adapter.cancelDiscovery()
            val started = adapter.startDiscovery()
            post { onStatus(if (started) "Ищем второй телефон..." else "Не удалось начать поиск") }
        } catch (_: SecurityException) {
            post { onStatus("Нет доступа к Bluetooth") }
        }
    }

    fun stop() {
        running = false
        targetAddress = null
        generation += 1
        main.removeCallbacksAndMessages(null)
        worker?.interrupt()
        worker = null
        closeActiveSocket()
        try {
            appContext.bluetoothAdapter()?.cancelDiscovery()
        } catch (_: SecurityException) {
        }
        receiver?.let {
            try {
                appContext.unregisterReceiver(it)
            } catch (_: Throwable) {
            }
        }
        receiver = null
        devices.clear()
        post { onPhones(emptyList()) }
    }

    fun connect(address: String) {
        if (!running) return
        val ticket = ++generation
        targetAddress = address
        try {
            appContext.bluetoothAdapter()?.cancelDiscovery()
        } catch (_: SecurityException) {
        }
        closeActiveSocket()
        worker?.interrupt()
        val thread = Thread({ connectLoop(address, ticket) }, "lead-lux")
        worker = thread
        thread.start()
    }

    private fun connectLoop(address: String, ticket: Int) {
        while (running && ticket == generation && !Thread.currentThread().isInterrupted) {
            var opened: BluetoothSocket? = null
            try {
                val adapter = appContext.bluetoothAdapter() ?: break
                val device = adapter.getRemoteDevice(address)
                try {
                    adapter.cancelDiscovery()
                } catch (_: SecurityException) {
                }
                val openedSocket = device.createInsecureRfcommSocketToServiceRecord(LuxLink.SERVICE_UUID)
                opened = openedSocket
                synchronized(this) {
                    if (ticket != generation) {
                        closeQuietly(openedSocket)
                        return
                    }
                    socket = openedSocket
                }
                openedSocket.connect()
                val name = devices[address]?.name ?: "люксометр"
                post { onStatus("Подключено · $name") }
                poll(openedSocket)
            } catch (_: InterruptedException) {
                break
            } catch (_: IOException) {
                post { onStatus("Нет связи с люксометром") }
            } catch (_: SecurityException) {
                post { onStatus("Нет доступа к Bluetooth") }
                break
            } finally {
                synchronized(this) {
                    if (socket == opened) socket = null
                }
                closeQuietly(opened)
            }
            if (!running || ticket != generation || Thread.currentThread().isInterrupted) break
            try {
                Thread.sleep(2000)
            } catch (_: InterruptedException) {
                break
            }
        }
    }

    private fun poll(socket: BluetoothSocket) {
        val writer = BufferedWriter(OutputStreamWriter(socket.outputStream, Charsets.UTF_8))
        val reader = BufferedReader(InputStreamReader(socket.inputStream, Charsets.UTF_8))
        while (running && targetAddress != null && !Thread.currentThread().isInterrupted) {
            writer.write(LuxLink.REQUEST)
            writer.newLine()
            writer.flush()
            val line = readLine(reader, socket, 4000L) ?: break
            post { onLux(LuxLink.decode(line)) }
            Thread.sleep(LuxLink.POLL_INTERVAL_MS)
        }
    }

    private fun readLine(reader: BufferedReader, socket: BluetoothSocket, timeoutMs: Long): String? {
        val holder = arrayOfNulls<String>(1)
        var failure: Exception? = null
        val readerThread = Thread {
            try {
                holder[0] = reader.readLine()
            } catch (error: Exception) {
                failure = error
            }
        }
        readerThread.isDaemon = true
        readerThread.start()
        readerThread.join(timeoutMs)
        if (readerThread.isAlive) {
            closeQuietly(socket)
            readerThread.join(500)
            return null
        }
        failure?.let { throw it }
        return holder[0]
    }

    private fun registerDiscovery() {
        val found = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (!running) return
                when (intent.action) {
                    BluetoothDevice.ACTION_FOUND -> {
                        val device = readDevice(intent) ?: return
                        addDevice(device)
                    }
                    BluetoothAdapter.ACTION_DISCOVERY_FINISHED -> {
                        if (running && targetAddress == null) {
                            post {
                                if (!running || targetAddress != null) return@post
                                try {
                                    appContext.bluetoothAdapter()?.startDiscovery()
                                } catch (_: SecurityException) {
                                }
                            }
                        }
                    }
                }
            }
        }
        receiver = found
        val filter = IntentFilter(BluetoothDevice.ACTION_FOUND).apply {
            addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED)
        }
        ContextCompat.registerReceiver(appContext, found, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    private fun addBonded(adapter: BluetoothAdapter) {
        try {
            adapter.bondedDevices.orEmpty().forEach { addDevice(it, publish = false) }
        } catch (_: SecurityException) {
        }
    }

    private fun addDevice(device: BluetoothDevice, publish: Boolean = true) {
        val address = try {
            device.address
        } catch (_: SecurityException) {
            return
        } ?: return
        val rawName = try {
            device.name
        } catch (_: SecurityException) {
            null
        }
        val name = rawName?.takeIf { it.isNotBlank() } ?: address
        val previous = devices[address]
        if (previous?.name == name) return
        devices[address] = NearbyPhone(name, address)
        if (!publish) return
        publishDevices()
        if (targetAddress == null) post { onStatus("Выберите второй телефон") }
    }

    private fun publishDevices() {
        val snapshot = devices.values.toList()
        post { onPhones(snapshot) }
    }

    private fun readDevice(intent: Intent): BluetoothDevice? {
        return if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
        }
    }

    private fun closeActiveSocket() {
        val current = synchronized(this) {
            val open = socket
            socket = null
            open
        }
        closeQuietly(current)
    }

    private fun post(block: () -> Unit) {
        main.post(block)
    }
}
