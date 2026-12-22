package ua.lovanky.app.core

import java.util.PriorityQueue
import java.util.Random

class SimClock(var t: Long = 0L) : Clock {
    override fun now() = t
    override fun wall() = 1_700_000_000_000L + t
}

class SimPhone(val world: SimWorld, val index: Int, name: String, initial: Persisted?) : Transport, Notifier, Storage {
    val id: PlayerId = Ids.random(Random(1000L + index))
    val received = mutableListOf<String>()
    val passed = mutableListOf<String>()
    val statuses = mutableListOf<Pair<Status, String?>>()
    val routes = HashSet<PlayerId>()        // кого цей телефон хоч раз бачив сканером (потрібно для connect-on-demand)
    var saved: Persisted = initial ?: Persisted.forJoiner()
    val snapshots = mutableListOf<Snapshot>()
    lateinit var engine: GameEngine

    fun boot(initial: Persisted, nameOverride: String? = null) {
        engine = GameEngine(id, nameOverride ?: name, world.clock, this, this, this, world.config, initial, Random(77L + index)) { snapshots += it }
    }
    var name: String = name
    override fun send(to: PlayerId, message: Message) = world.send(this, to, message)
    override fun tagReceived(fromName: String) { received += fromName }
    override fun tagPassed(toName: String) { passed += toName }
    override fun status(status: Status, name: String?) { statuses += status to name }
    override fun save(state: Persisted) { saved = state }
}

/** Детермінований симулятор N телефонів на РЕАЛЬНОМУ коді ядра: радіодосяжність, RSSI, втрата пакетів, паузи сканера. */
class SimWorld(val n: Int, seed: Long = 1L, holder: Int = 0, val config: Config = Config(), names: List<String>? = null, val auto: Boolean = false) {
    val clock = SimClock()
    val rng = Random(seed)
    val token = Ids.sessionToken("ABC234")
    private val nameList = names ?: listOf("Аня", "Борис", "Віка", "Гліб", "Даша", "Едік").take(n)
    val phones: List<SimPhone> = (0 until n).map { SimPhone(this, it, nameList[it], null) }
    val inRange = Array(n) { BooleanArray(n) { true } }
    val rssi = Array(n) { IntArray(n) { -55 } }
    val scanGapUntil = LongArray(n)
    var dropRate = 0.0
    var scanHitRate = 0.7
    /** Повертає true, щоб ВІДКИНУТИ повідомлення. */
    var dropIf: (Message, SimPhone, SimPhone) -> Boolean = { _, _, _ -> false }
    var delivered = 0
    var dropped = 0
    private var seq = 0L
    private class Ev(val at: Long, val seq: Long, val run: () -> Unit)
    private val queue = PriorityQueue<Ev>(compareBy<Ev>({ it.at }, { it.seq }))
    val holderViolations = mutableListOf<String>()
    val epochRegress = mutableListOf<String>()
    private val lastEpoch = LongArray(n)

    init {
        for (i in 0 until n) {
            for (j in 0 until n) if (i == j) inRange[i][j] = false
            phones[i].boot((if (i == holder) Persisted.forCreator(phones[i].id) else Persisted.forJoiner()).copy(autoEnabled = auto))
        }
    }

    fun setRange(i: Int, j: Int, value: Boolean) { inRange[i][j] = value; inRange[j][i] = value }
    fun isolate(i: Int, value: Boolean = false) { for (j in 0 until n) if (j != i) setRange(i, j, value) }
    fun pause(i: Int, ms: Long) { scanGapUntil[i] = clock.t + ms }
    fun holders(): List<Int> = phones.indices.filter { phones[it].engine.isHolder }
    fun ids() = phones.map { it.id }

    fun send(from: SimPhone, toId: PlayerId, m: Message) {
        val to = phones.firstOrNull { it.id == toId } ?: return
        if (toId !in from.routes) { dropped++; return }                 // адреса невідома — зʼєднатися нема куди
        if (!inRange[from.index][to.index]) { dropped++; return }
        if (rng.nextDouble() < dropRate || dropIf(m, from, to)) { dropped++; return }
        val bytes = Wire.encode(m, token)
        val at = clock.t + 80 + rng.nextInt(220)
        queue.add(Ev(at, seq++) {
            val decoded = Wire.decode(bytes, token)!!
            delivered++
            to.engine.onMessage(decoded)
        })
    }

    fun run(ms: Long) {
        val end = clock.t + ms
        while (clock.t < end) {
            clock.t += 50
            while (queue.isNotEmpty() && queue.peek().at <= clock.t) queue.poll().run()
            if (clock.t % 250 == 0L) scan()
            if (clock.t % 1000 == 0L) phones.forEach { it.engine.tick() }
            checkInvariants()
        }
    }

    private fun scan() {
        for (i in 0 until n) {
            if (clock.t < scanGapUntil[i]) continue
            for (j in 0 until n) {
                if (i == j || !inRange[i][j] || rng.nextDouble() > scanHitRate) continue
                phones[i].routes += phones[j].id
                phones[i].engine.onSighting(phones[j].id, rssi[i][j] + rng.nextInt(5) - 2)
            }
        }
    }

    /** Усі бачать усіх у радіусі, імена обміняні. */
    fun settle(ms: Long = 6_000) = run(ms)

    private fun checkInvariants() {
        val h = holders()
        if (h.size > 1) holderViolations += "t=${clock.t}: кілька ловців $h"
        phones.forEachIndexed { i, ph ->
            val e = ph.engine.record.epoch
            if (e < lastEpoch[i]) epochRegress += "t=${clock.t}: епоха телефона $i впала ${lastEpoch[i]}→$e"
            lastEpoch[i] = e
        }
    }

    fun visibleIds(i: Int): Set<PlayerId> = phones[i].engine.snapshot().peers.map { it.id }.toSet()
}
