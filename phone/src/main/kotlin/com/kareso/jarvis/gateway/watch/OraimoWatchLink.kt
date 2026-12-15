package com.kareso.jarvis.gateway.watch

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log

/**
 * Compadre's own Bluetooth LE connection to the Oraimo Watch 6N.
 *
 * Android shares one radio link between apps, so this runs alongside oraimo Health instead
 * of replacing it. Compadre only:
 *  - subscribes to fee3 (watch -> phone) to hear the watch's Find-phone button, and
 *  - writes CMD_SEND_MESSAGE packets to fee2 to show replies on the watch screen.
 * It never sends oraimo Health's pairing key, settings, firmware or file commands.
 */
@SuppressLint("MissingPermission") // callers check BLUETOOTH_CONNECT first
class OraimoWatchLink internal constructor(
    private val context: Context,
    private val listener: Listener,
) {
    interface Listener {
        fun onStateChanged(state: State, detail: String)
        fun onFindPhonePressed()
    }

    enum class State { DISCONNECTED, CONNECTING, READY }

    private val main = Handler(Looper.getMainLooper())
    private var gatt: BluetoothGatt? = null
    private var dataOut: BluetoothGattCharacteristic? = null
    private var chunkSize = DEFAULT_CHUNK
    private val pending = ArrayDeque<ByteArray>()
    private var writing = false
    private var closed = false
    var state = State.DISCONNECTED
        private set

    private val reassembler = MoyoungProtocol.Reassembler { command, payload ->
        if (command == MoyoungProtocol.CMD_FIND_MY_PHONE && payload.firstOrNull() == 0.toByte()) {
            main.post { listener.onFindPhonePressed() }
        }
    }

    fun connect(): Boolean {
        closed = false
        val device = findWatch() ?: run {
            setState(State.DISCONNECTED, "No bonded Oraimo watch found. Pair it in oraimo Health first.")
            return false
        }
        setState(State.CONNECTING, "Connecting to ${device.name}…")
        gatt = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            device.connectGatt(context, true, callback, BluetoothDevice.TRANSPORT_LE)
        } else {
            device.connectGatt(context, true, callback)
        }
        return true
    }

    fun close() {
        closed = true
        pending.clear()
        writing = false
        gatt?.disconnect()
        gatt?.close()
        gatt = null
        setState(State.DISCONNECTED, "Watch link off")
    }

    /** Queues a message for the watch screen. Returns false when the link isn't ready. */
    fun sendMessage(title: String, text: String): Boolean {
        if (state != State.READY) return false
        val packet = MoyoungProtocol.messagePacket(title, text)
        Log.i(TAG, "send message, ${packet.size} bytes")
        main.post {
            MoyoungProtocol.fragments(packet, chunkSize).forEach(pending::addLast)
            pump()
        }
        return true
    }

    private fun findWatch(): BluetoothDevice? {
        val adapter: BluetoothAdapter = context.getSystemService(BluetoothManager::class.java)?.adapter ?: return null
        return adapter.bondedDevices.firstOrNull { device ->
            val name = device.name.orEmpty()
            name.startsWith("oraimo Watch", ignoreCase = true) &&
                device.type != BluetoothDevice.DEVICE_TYPE_CLASSIC
        }
    }

    private fun pump() {
        if (writing) return
        val g = gatt ?: return
        val ch = dataOut ?: return
        val next = pending.removeFirstOrNull() ?: return
        writing = true
        val ok = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            g.writeCharacteristic(ch, next, BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE) ==
                android.bluetooth.BluetoothStatusCodes.SUCCESS
        } else {
            @Suppress("DEPRECATION")
            ch.writeType = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
            @Suppress("DEPRECATION")
            ch.value = next
            @Suppress("DEPRECATION")
            g.writeCharacteristic(ch)
        }
        if (!ok) {
            // Stack busy (another app may be writing): retry this piece shortly.
            writing = false
            pending.addFirst(next)
            main.postDelayed(::pump, RETRY_MS)
        }
    }

    private fun setState(newState: State, detail: String) {
        state = newState
        main.post { listener.onStateChanged(newState, detail) }
    }

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                main.post { if (!g.requestMtu(REQUESTED_MTU)) g.discoverServices() }
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                dataOut = null
                main.post { pending.clear(); writing = false }
                if (!closed) setState(State.CONNECTING, "Watch out of range or off. Reconnecting automatically…")
            }
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            chunkSize = if (status == BluetoothGatt.GATT_SUCCESS) (mtu - 3).coerceIn(DEFAULT_CHUNK, 244) else DEFAULT_CHUNK
            main.post { g.discoverServices() }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            val service = g.getService(MoyoungProtocol.SERVICE)
            val out = service?.getCharacteristic(MoyoungProtocol.DATA_OUT)
            val input = service?.getCharacteristic(MoyoungProtocol.DATA_IN)
            if (out == null || input == null) {
                setState(State.DISCONNECTED, "This watch doesn't expose the FEEA service Compadre expects.")
                return
            }
            dataOut = out
            g.setCharacteristicNotification(input, true)
            val cccd = input.getDescriptor(MoyoungProtocol.CCCD)
            if (cccd != null) {
                val enable = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    g.writeDescriptor(cccd, enable)
                } else {
                    @Suppress("DEPRECATION")
                    cccd.value = enable
                    @Suppress("DEPRECATION")
                    g.writeDescriptor(cccd)
                }
            } else {
                setState(State.READY, "Watch link ready")
            }
        }

        override fun onDescriptorWrite(g: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            if (descriptor.uuid == MoyoungProtocol.CCCD) setState(State.READY, "Watch link ready")
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, ch: BluetoothGattCharacteristic, status: Int) {
            main.post {
                writing = false
                pump()
            }
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, ch: BluetoothGattCharacteristic, value: ByteArray) {
            if (ch.uuid == MoyoungProtocol.DATA_IN) reassembler.feed(value)
        }

        @Deprecated("Deprecated in Java")
        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(g: BluetoothGatt, ch: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU && ch.uuid == MoyoungProtocol.DATA_IN) {
                reassembler.feed(ch.value ?: return)
            }
        }
    }

    private companion object {
        const val TAG = "CompadreWatch"
        const val DEFAULT_CHUNK = 20
        const val REQUESTED_MTU = 247
        const val RETRY_MS = 50L
    }
}
