package ua.lovanky.app.ble

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import ua.lovanky.app.core.*
import ua.lovanky.app.game.GameBus
import ua.lovanky.app.game.GameRepository

/**
 * Склеює core.GameEngine з радіо. Увесь код рушія виконується на main looper (один потік), тому
 * гонок між BLE-колбеками, таймерами й командами UI немає за конструкцією.
 */
@SuppressLint("MissingPermission")
class BleGameService : Service() {
    companion object {
        const val ACTION_START = "ua.lovanky.app.START"
        const val ACTION_TRANSFER = "ua.lovanky.app.TRANSFER"
        const val ACTION_AUTO = "ua.lovanky.app.AUTO"
        const val ACTION_PROFILE = "ua.lovanky.app.PROFILE"
        const val EXTRA_CODE = "code"
        const val EXTRA_NAME = "name"
        const val EXTRA_TARGET_ID = "target"
        const val EXTRA_ENABLED = "enabled"
        private const val CH_SERVICE = "tagrun_service"
        private const val CH_EVENTS = "tagrun_events"
        private const val FG_ID = 4201
    }

    private val handler = Handler(Looper.getMainLooper())
    private var engine: GameEngine? = null
    private var radio: BleRadio? = null
    private var transport: BleTransport? = null
    private var code = ""
    private var token = ByteArray(Ids.TOKEN_BYTES)
    private var selfId: PlayerId = ""
    private val reassembler = Reassembler()
    private var eventId = 100
    private var fgKey = ""

    private val clock = object : Clock {
        override fun now(): Long = SystemClock.elapsedRealtime()
        override fun wall(): Long = System.currentTimeMillis()
    }

    private val ticker = object : Runnable {
        override fun run() {
            val now = clock.now()
            engine?.tick()
            transport?.tick()
            radio?.watchdog(now)
            handler.postDelayed(this, 1_000)
        }
    }

    private val btReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, intent: Intent?) {
            if (intent?.action != BluetoothAdapter.ACTION_STATE_CHANGED) return
            when (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)) {
                BluetoothAdapter.STATE_OFF -> { stopRadio(); GameBus.post(GameBus.Event.Radio(problemText(Problem.BT_OFF))) }
                BluetoothAdapter.STATE_ON -> if (engine != null) startRadio()
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH_SERVICE, "TAGRUN — Bluetooth", NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(NotificationChannel(
            CH_EVENTS, t("TAGRUN — Передача мітки", "TAGRUN — Tag transfer", "TAGRUN — Przekazanie znacznika"), NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            enableVibration(true)
        })
        registerReceiver(btReceiver, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED))
        GameBus.serviceRunning = true
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action
        when (action) {
            ACTION_TRANSFER -> {
                val target = intent.getStringExtra(EXTRA_TARGET_ID).orEmpty()
                engine?.let { e ->
                    val check = e.requestTransfer(target)
                    GameBus.post(GameBus.Event.Check(check, e.snapshot().peers.firstOrNull { it.id == target }?.name))
                }
            }
            ACTION_AUTO -> engine?.setAutoEnabled(intent.getBooleanExtra(EXTRA_ENABLED, true))
            ACTION_PROFILE -> engine?.setName(intent.getStringExtra(EXTRA_NAME).orEmpty())
            else -> {                                                            // ACTION_START (або перезапуск без intent)
                val c = intent?.getStringExtra(EXTRA_CODE) ?: GameRepository.currentCode(this)
                val n = intent?.getStringExtra(EXTRA_NAME) ?: GameRepository.currentName(this)
                if (!startForegroundSafe() || c.isBlank() || !hasPermissions()) { stopSelf(); return START_NOT_STICKY }
                startSession(c, n)
            }
        }
        // Команда без активної сесії (наприклад, після завершення гри) не повинна лишати порожній сервіс.
        if (action != ACTION_START && action != null && engine == null) stopSelf()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        stopRadio()
        engine = null
        try { unregisterReceiver(btReceiver) } catch (_: Exception) {}
        GameBus.serviceRunning = false
        super.onDestroy()
    }

    // ------------------------------------------------------------------ сесія

    private fun startSession(newCode: String, name: String) {
        if (engine != null && code == newCode) { engine?.setName(name); return }       // уже працює
        stopRadio()
        code = newCode
        token = Ids.sessionToken(newCode)
        selfId = GameRepository.playerId(this)
        engine = GameEngine(
            selfId, name, clock, DeferredTransport(), notifier,
            storage = object : Storage { override fun save(state: Persisted) = GameRepository.savePersisted(this@BleGameService, state) },
            initial = GameRepository.loadPersisted(this),
            listener = { s -> GameBus.publish(s); updateForeground(s) },
        )
        startRadio()
        handler.removeCallbacks(ticker)
        handler.postDelayed(ticker, 1_000)
        engine?.tick()
    }

    /** Рушій створюється до радіо, тому транспорт делегує поточному [transport]. */
    private inner class DeferredTransport : Transport {
        override fun send(to: PlayerId, message: Message) { transport?.send(to, message) }
    }

    private fun startRadio() {
        stopRadio()
        val btm = getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
        transport = BleTransport(this, handler, { btm.adapter }, token) { clock.now() }
        radio = BleRadio(
            ctx = this, handler = handler, selfId = selfId, token = token,
            onSighting = { id, rssi, address -> transport?.noteRoute(id, address); engine?.onSighting(id, rssi) },
            onFrame = { address, frame ->
                reassembler.accept(address, frame)?.let { Wire.decode(it, token) }?.let { engine?.onMessage(it) }
            },
            onDisconnected = { address -> reassembler.clear(address) },
            onProblem = { GameBus.post(GameBus.Event.Radio(problemText(it))) },
        ).also { it.start() }
    }

    private fun stopRadio() {
        radio?.stop(); radio = null
        transport?.shutdown(); transport = null
    }

    private fun hasPermissions(): Boolean {
        val needed = if (Build.VERSION.SDK_INT >= 31)
            listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_ADVERTISE, Manifest.permission.BLUETOOTH_CONNECT)
        else listOf(Manifest.permission.ACCESS_FINE_LOCATION)
        return needed.all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
    }

    // ------------------------------------------------------------------ сповіщення

    private fun t(uk: String, en: String, pl: String) = when (GameRepository.language(this)) { "en" -> en; "pl" -> pl; else -> uk }

    private fun problemText(p: Problem): String = when (p) {
        Problem.GATT_SERVER -> t("Не вдалося запустити BLE-з'єднання", "Could not start BLE connection", "Nie udało się uruchomić połączenia BLE")
        Problem.BT_OFF -> t("Увімкни Bluetooth і перезапусти пошук", "Turn on Bluetooth and restart scanning", "Włącz Bluetooth i uruchom skanowanie ponownie")
        Problem.ADV_UNSUPPORTED -> t("Телефон не підтримує BLE-сканування або рекламу", "This phone does not support BLE scanning or advertising", "Ten telefon nie obsługuje skanowania ani reklam BLE")
        Problem.ADV_FAILED -> t("Не вдалося запустити BLE-рекламу", "Could not start BLE advertising", "Nie udało się uruchomić reklam BLE")
        Problem.SCAN_FAILED -> t("Не вдалося почати пошук Bluetooth", "Could not start Bluetooth scanning", "Nie udało się rozpocząć skanowania Bluetooth")
    }

    private val notifier = object : Notifier {
        override fun tagReceived(fromName: String) = event(
            t("Тобі передали мітку", "You received the tag", "Otrzymujesz znacznik"),
            t("$fromName передав тобі мітку. Тепер ти ловець!", "$fromName passed you the tag. You are IT!", "$fromName przekazał Ci znacznik. Teraz gonisz!"),
        )

        override fun tagPassed(toName: String) = event(
            t("Мітку передано", "Tag passed", "Znacznik przekazany"),
            t("Ти передав мітку гравцю $toName.", "You passed the tag to $toName.", "Przekazałeś znacznik graczowi $toName."),
        )

        override fun status(status: Status, name: String?) { GameBus.post(GameBus.Event.TransferStatus(status, name)) }
    }

    private fun event(title: String, body: String) {
        val n = Notification.Builder(this, CH_EVENTS)
            .setSmallIcon(applicationInfo.icon).setContentTitle(title).setContentText(body)
            .setAutoCancel(true).setCategory(Notification.CATEGORY_EVENT)
            .setContentIntent(launchIntent()).build()
        try { getSystemService(NotificationManager::class.java).notify(eventId++, n) } catch (_: SecurityException) {}
    }

    private fun launchIntent() = android.app.PendingIntent.getActivity(
        this, 0, packageManager.getLaunchIntentForPackage(packageName),
        android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun foregroundNotification(text: String): Notification =
        Notification.Builder(this, CH_SERVICE)
            .setSmallIcon(applicationInfo.icon).setContentTitle("TAGRUN • $code").setContentText(text)
            .setOngoing(true).setContentIntent(launchIntent()).build()

    private fun startForegroundSafe(): Boolean = try {
        val n = foregroundNotification(t("Шукаємо гравців поруч", "Looking for nearby players", "Szukamy graczy w pobliżu"))
        if (Build.VERSION.SDK_INT >= 29) startForeground(FG_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        else startForeground(FG_ID, n)
        true
    } catch (_: Exception) { false }

    private fun updateForeground(s: Snapshot) {
        val key = "${s.peers.size}|${s.isHolder}"
        if (key == fgKey) return
        fgKey = key
        val role = if (s.isHolder) t("ти ловець", "you are it", "gonisz") else t("ти не ловець", "you are safe", "nie gonisz")
        val text = t("Гравців поруч: ${s.peers.size} • $role", "Players nearby: ${s.peers.size} • $role", "Graczy w pobliżu: ${s.peers.size} • $role")
        try { getSystemService(NotificationManager::class.java).notify(FG_ID, foregroundNotification(text)) } catch (_: SecurityException) {}
    }
}
