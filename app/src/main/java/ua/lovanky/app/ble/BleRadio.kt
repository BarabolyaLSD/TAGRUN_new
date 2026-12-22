package ua.lovanky.app.ble

import android.annotation.SuppressLint
import android.bluetooth.*
import android.bluetooth.le.*
import android.content.Context
import android.os.Handler
import android.os.SystemClock
import ua.lovanky.app.core.Ids
import ua.lovanky.app.core.PlayerId

/**
 * Радіо без стану гри: реклама (токен сесії + playerId), фільтрований скан і GATT-сервер лише на запис.
 * Присутність гравця визначається ВИКЛЮЧНО рекламою, тому не залежить від GATT-з'єднань і ротації MAC-адрес.
 */
@SuppressLint("MissingPermission")
class BleRadio(
    private val ctx: Context,
    private val handler: Handler,
    private val selfId: PlayerId,
    private val token: ByteArray,
    private val onSighting: (id: PlayerId, rssi: Int, address: String) -> Unit,
    private val onFrame: (address: String, frame: ByteArray) -> Unit,
    private val onDisconnected: (address: String) -> Unit,
    private val onProblem: (Problem) -> Unit,
) {
    private val manager = ctx.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
    private var server: BluetoothGattServer? = null
    private var advertiser: BluetoothLeAdvertiser? = null
    private var scanner: BluetoothLeScanner? = null
    @Volatile private var running = false
    @Volatile private var advertising = false
    @Volatile private var scanning = false
    private var advRestartPending = false
    private var lastScanStart = 0L
    private var lastResult = 0L
    private var lastPeriodicRestart = 0L

    private val advRestart = Runnable { advRestartPending = false; if (running) startAdvertising() }
    private val scanRestart = Runnable { if (running) startScan() }

    fun start() {
        if (running) return
        running = true
        lastResult = SystemClock.elapsedRealtime()
        lastPeriodicRestart = lastResult
        openServer()
        startScan()
        // Якщо onServiceAdded чомусь не прийде — рекламуємось і так.
        handler.postDelayed({ if (running && !advertising) startAdvertising() }, 3_000)
    }

    fun stop() {
        running = false
        handler.removeCallbacks(advRestart); handler.removeCallbacks(scanRestart); advRestartPending = false
        stopAdvertising(); stopScan()
        try { server?.close() } catch (_: Exception) {}
        server = null
    }

    /** Викликається раз на секунду сервісом. */
    fun watchdog(now: Long) {
        if (!running) return
        val silent = now - lastResult > BleConst.SCAN_SILENCE_RESTART && now - lastScanStart > BleConst.SCAN_SILENCE_RESTART
        val periodic = now - lastPeriodicRestart > BleConst.SCAN_PERIODIC_RESTART
        if (silent || periodic || !scanning) {
            lastPeriodicRestart = now
            startScan()
        }
        if (!advertising && !advRestartPending) scheduleAdvRestart(1_000)
    }

    private fun scheduleAdvRestart(delayMs: Long) {
        handler.removeCallbacks(advRestart)
        advRestartPending = true
        handler.postDelayed(advRestart, delayMs)
    }

    // ------------------------------------------------------------------ GATT-сервер (лише запис)

    private fun openServer() {
        val s = try { manager.openGattServer(ctx, serverCallback) } catch (e: SecurityException) { null }
        if (s == null) { onProblem(Problem.GATT_SERVER); return }
        server = s
        val service = BluetoothGattService(BleConst.SERVICE_UUID, BluetoothGattService.SERVICE_TYPE_PRIMARY)
        service.addCharacteristic(
            BluetoothGattCharacteristic(BleConst.WRITE_UUID, BluetoothGattCharacteristic.PROPERTY_WRITE, BluetoothGattCharacteristic.PERMISSION_WRITE)
        )
        s.addService(service)
    }

    private val serverCallback = object : BluetoothGattServerCallback() {
        override fun onServiceAdded(status: Int, service: BluetoothGattService?) {
            handler.post { if (running && !advertising) startAdvertising() }
        }

        override fun onConnectionStateChange(device: BluetoothDevice, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                val address = device.address
                handler.post {
                    onDisconnected(address)
                    // Деякі чипсети зупиняють connectable-рекламу після підключення — перезапускаємо.
                    scheduleAdvRestart(300)
                }
            }
        }

        override fun onCharacteristicWriteRequest(
            device: BluetoothDevice, requestId: Int, characteristic: BluetoothGattCharacteristic,
            preparedWrite: Boolean, responseNeeded: Boolean, offset: Int, value: ByteArray?,
        ) {
            val ok = characteristic.uuid == BleConst.WRITE_UUID && !preparedWrite && offset == 0 && value != null
            if (responseNeeded) {
                try {
                    server?.sendResponse(device, requestId, if (ok) BluetoothGatt.GATT_SUCCESS else BluetoothGatt.GATT_REQUEST_NOT_SUPPORTED, 0, null)
                } catch (_: Exception) {}
            }
            if (ok) {
                val address = device.address
                val copy = value!!.copyOf()
                handler.post { onFrame(address, copy) }
            }
        }
    }

    // ------------------------------------------------------------------ реклама

    private fun payload(): ByteArray = token.copyOf(Ids.TOKEN_BYTES) + Ids.toBytes(selfId)

    private fun startAdvertising() {
        val adapter = manager.adapter
        val adv = adapter?.bluetoothLeAdvertiser
        if (adapter == null || !adapter.isEnabled) { onProblem(Problem.BT_OFF); return }
        if (adv == null) { onProblem(Problem.ADV_UNSUPPORTED); return }
        stopAdvertising()
        val data = AdvertiseData.Builder()
            .setIncludeDeviceName(false).setIncludeTxPowerLevel(false)
            .addManufacturerData(BleConst.COMPANY_ID, payload())
            .build()
        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH)
            .setConnectable(true).setTimeout(0).build()
        try {
            advertiser = adv
            adv.startAdvertising(settings, data, advCallback)
        } catch (e: Exception) { onProblem(Problem.ADV_FAILED) }
    }

    private fun stopAdvertising() {
        try { advertiser?.stopAdvertising(advCallback) } catch (_: Exception) {}
        advertising = false
    }

    private val advCallback = object : AdvertiseCallback() {
        override fun onStartSuccess(settingsInEffect: AdvertiseSettings?) { advertising = true }
        override fun onStartFailure(errorCode: Int) {
            advertising = errorCode == ADVERTISE_FAILED_ALREADY_STARTED
            if (!advertising && running) {
                if (errorCode == ADVERTISE_FAILED_FEATURE_UNSUPPORTED) onProblem(Problem.ADV_UNSUPPORTED)
                else handler.post { scheduleAdvRestart(2_000) }
            }
        }
    }

    // ------------------------------------------------------------------ скан

    private fun startScan() {
        val adapter = manager.adapter
        val sc = adapter?.bluetoothLeScanner
        if (adapter == null || !adapter.isEnabled) { onProblem(Problem.BT_OFF); return }
        if (sc == null) { onProblem(Problem.SCAN_FAILED); return }
        stopScan()
        val data = ByteArray(BleConst.ADV_PAYLOAD)
        val mask = ByteArray(BleConst.ADV_PAYLOAD)
        System.arraycopy(token, 0, data, 0, Ids.TOKEN_BYTES)
        for (i in 0 until Ids.TOKEN_BYTES) mask[i] = 0xFF.toByte()          // збіг лише за токеном сесії, playerId — будь-який
        val filter = ScanFilter.Builder().setManufacturerData(BleConst.COMPANY_ID, data, mask).build()
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .setCallbackType(ScanSettings.CALLBACK_TYPE_ALL_MATCHES)
            .setReportDelay(0).build()
        try {
            sc.startScan(listOf(filter), settings, scanCallback)
            scanner = sc; scanning = true
            lastScanStart = SystemClock.elapsedRealtime()
        } catch (e: Exception) { scanning = false; onProblem(Problem.SCAN_FAILED) }
    }

    private fun stopScan() {
        try { scanner?.stopScan(scanCallback) } catch (_: Exception) {}
        scanning = false
    }

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) = handle(result)
        override fun onBatchScanResults(results: MutableList<ScanResult>) { results.forEach { handle(it) } }
        override fun onScanFailed(errorCode: Int) {
            scanning = false
            if (running) { handler.removeCallbacks(scanRestart); handler.postDelayed(scanRestart, 3_000) }
        }
    }

    private fun handle(r: ScanResult) {
        val md = r.scanRecord?.getManufacturerSpecificData(BleConst.COMPANY_ID) ?: return
        if (md.size < BleConst.ADV_PAYLOAD) return
        for (i in 0 until Ids.TOKEN_BYTES) if (md[i] != token[i]) return
        val id = Ids.fromBytes(md, Ids.TOKEN_BYTES)
        if (id == selfId) return
        lastResult = SystemClock.elapsedRealtime()
        val rssi = r.rssi
        val address = r.device.address
        handler.post { onSighting(id, rssi, address) }
    }
}
