package ua.lovanky.app.ble

import android.annotation.SuppressLint
import android.bluetooth.*
import android.content.Context
import android.os.Build
import android.os.Handler
import ua.lovanky.app.core.*

/**
 * Клієнтський транспорт: короткі GATT-з'єднання «за потреби» до гравця, якого щойно бачив сканер.
 * Адреса береться з ОСТАННЬОГО скан-результату (безпечно при ротації MAC). Усі колбеки йдуть через main-handler,
 * тому гонок між потоками немає. Кожна фаза має таймаут, невдача → close() + експоненційний backoff.
 */
@SuppressLint("MissingPermission")
class BleTransport(
    private val ctx: Context,
    private val handler: Handler,
    private val adapter: () -> BluetoothAdapter?,
    private val token: ByteArray,
    private val clock: () -> Long,
) : Transport {
    private class Route(var address: String)
    private enum class S { IDLE, CONNECTING, DISCOVERING, READY }
    private class Pending(val bytes: ByteArray, val at: Long)
    private val routes = HashMap<PlayerId, Route>()
    private val links = HashMap<PlayerId, PeerLink>()

    fun noteRoute(id: PlayerId, address: String) {
        val r = routes[id]
        if (r == null) routes[id] = Route(address) else r.address = address
    }

    override fun send(to: PlayerId, message: Message) {
        val bytes = try { Wire.encode(message, token) } catch (_: Exception) { return }
        links.getOrPut(to) { PeerLink(to) }.enqueue(bytes)
    }

    fun tick() { val now = clock(); links.values.toList().forEach { it.tick(now) } }

    fun shutdown() { links.values.forEach { it.closeGatt() }; links.clear(); routes.clear() }

    private inner class PeerLink(val peer: PlayerId) : BluetoothGattCallback() {
        private var s = S.IDLE
        private var gatt: BluetoothGatt? = null
        private var ch: BluetoothGattCharacteristic? = null
        private var mtu = 23
        private val queue = ArrayDeque<Pending>()
        private var frames: ArrayDeque<ByteArray>? = null
        private var writing = false
        private var since = 0L
        private var lastActivity = 0L
        private var failures = 0
        private var retryAt = 0L
        private var seq = 0

        val isConnecting: Boolean get() = s == S.CONNECTING || s == S.DISCOVERING

        fun enqueue(bytes: ByteArray) {
            val now = clock()
            queue.addLast(Pending(bytes, now))
            while (queue.size > BleConst.MAX_QUEUE) queue.removeFirst()
            lastActivity = now
            pump()
        }

        fun tick(now: Long) {
            queue.removeAll { now - it.at > BleConst.MESSAGE_TTL }
            when (s) {
                S.CONNECTING, S.DISCOVERING -> if (now - since > BleConst.CONNECT_TIMEOUT) fail()
                S.READY -> {
                    if (writing && now - since > BleConst.WRITE_TIMEOUT) fail()
                    else if (!writing && queue.isEmpty() && frames.isNullOrEmpty() && now - lastActivity > BleConst.IDLE_CLOSE) closeIdle()
                }
                S.IDLE -> pump()
            }
        }

        private fun pump() {
            when (s) {
                S.IDLE -> if (queue.isNotEmpty() && clock() >= retryAt) connect()
                S.READY -> writeNext()
                else -> {}
            }
        }

        private fun connect() {
            val route = routes[peer] ?: return                                   // адреси ще нема — чекаємо на скан
            if (links.values.count { it.isConnecting } >= BleConst.MAX_CONNECTING) return
            val device = try { adapter()?.getRemoteDevice(route.address) } catch (_: IllegalArgumentException) { null } ?: return
            s = S.CONNECTING; since = clock()
            try {
                gatt = device.connectGatt(ctx, false, this, BluetoothDevice.TRANSPORT_LE, BluetoothDevice.PHY_LE_1M_MASK, handler)
                if (gatt == null) fail()
            } catch (_: SecurityException) { fail() }
        }

        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (g !== gatt) { try { g.close() } catch (_: Exception) {}; return }
            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                s = S.DISCOVERING; since = clock()
                if (!g.requestMtu(BleConst.DESIRED_MTU)) g.discoverServices()
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED && s == S.READY && !writing && queue.isEmpty() && frames.isNullOrEmpty()) {
                closeIdle()                                                      // спокійне закриття після обміну
            } else {
                fail()
            }
        }

        override fun onMtuChanged(g: BluetoothGatt, newMtu: Int, status: Int) {
            if (g !== gatt) return
            if (status == BluetoothGatt.GATT_SUCCESS) mtu = newMtu
            g.discoverServices()
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            if (g !== gatt) return
            val c = if (status == BluetoothGatt.GATT_SUCCESS) g.getService(BleConst.SERVICE_UUID)?.getCharacteristic(BleConst.WRITE_UUID) else null
            if (c == null) { fail(); return }
            ch = c; s = S.READY; since = clock(); failures = 0
            writeNext()
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            if (g !== gatt) return
            writing = false; lastActivity = clock()
            if (status != BluetoothGatt.GATT_SUCCESS) { fail(); return }
            writeNext()
        }

        private fun writeNext() {
            if (s != S.READY || writing) return
            var f = frames
            if (f == null || f.isEmpty()) {
                val next = queue.removeFirstOrNull() ?: run { frames = null; return }
                f = ArrayDeque(Frames.split(next.bytes, maxOf(mtu - 3, Frames.HEADER + 1), seq++ and 0xFF))
                frames = f
            }
            val frame = f.removeFirst()
            writing = true; since = clock()
            val ok = try { write(frame) } catch (_: SecurityException) { false }
            if (!ok) fail()
        }

        private fun write(frame: ByteArray): Boolean {
            val g = gatt ?: return false
            val c = ch ?: return false
            return if (Build.VERSION.SDK_INT >= 33) {
                g.writeCharacteristic(c, frame, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) == BluetoothStatusCodes.SUCCESS
            } else {
                @Suppress("DEPRECATION") run {
                    c.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                    c.value = frame
                    g.writeCharacteristic(c)
                }
            }
        }

        /** Невдача: закрити GATT (звільнити слот), відкласти наступну спробу; повідомлення з TTL перепошле рушій. */
        private fun fail() {
            closeGatt()
            failures++
            retryAt = clock() + minOf(8_000L, 1_000L shl minOf(failures, 3))
            frames = null; writing = false; s = S.IDLE
        }

        private fun closeIdle() { closeGatt(); frames = null; writing = false; s = S.IDLE }

        fun closeGatt() {
            val g = gatt
            gatt = null; ch = null
            if (g != null) {
                try { g.disconnect() } catch (_: Exception) {}
                try { g.close() } catch (_: Exception) {}
            }
        }
    }
}
