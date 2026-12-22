package ua.lovanky.app.core

import java.security.SecureRandom
import kotlin.math.roundToInt

/**
 * Уся ігрова логіка без Android. НЕ потокобезпечний: усі виклики — з одного потоку
 * (у застосунку це main looper сервісу), тому гонок між callback-ами BLE немає за конструкцією.
 *
 * Передача мітки (двофазна, ідемпотентна, захищена епохою):
 *  1. OFFER(tid, epoch+1)  →  одержувач перевіряє правила й відповідає ACCEPT;
 *  2. відправник ще раз перевіряє свіжу BLE-видимість і фіксує передачу ЛОКАЛЬНО (точка комміту), шле COMMIT;
 *  3. одержувач бере мітку, шле COMMITTED; лише тоді відправник отримує «Мітку передано».
 * Втрата COMMIT/COMMITTED лікується повторами та обміном TagRecord: перемагає більша епоха, подвійного власника не буває.
 */
class GameEngine(
    val selfId: PlayerId,
    selfName: String,
    private val clock: Clock,
    private val transport: Transport,
    private val notifier: Notifier,
    private val storage: Storage,
    private val config: Config = Config(),
    initial: Persisted = Persisted(),
    private val rng: java.util.Random = SecureRandom(),
    private val listener: (Snapshot) -> Unit = {},
) {
    private class Outgoing(val tid: Long, val to: PlayerId, val toName: String, val epoch: Long, val startedAt: Long) { var lastSent: Long = startedAt }
    private class Incoming(val tid: Long, val from: PlayerId, val epoch: Long, val at: Long)

    private var name = Wire.clampName(selfName)
    private var p: Persisted = initial
    private val registry = PeerRegistry(config.visibleMs)
    private var outgoing: Outgoing? = null
    private var incoming: Incoming? = null
    private var unconfirmedLastSent = clock.now()
    private var holderSince = clock.now()
    private var lastSnapshot: Snapshot? = null

    val isHolder: Boolean get() = p.record.owner == selfId
    val record: TagRecord get() = p.record
    val persisted: Persisted get() = p

    // ---------------------------------------------------------------- події радіо

    fun onSighting(id: PlayerId, rssi: Int) {
        if (id == selfId) return
        val now = clock.now()
        registry.onSighting(id, rssi, now)
        maybeHello(id, now)
        emit()
    }

    // ---------------------------------------------------------------- команди UI

    fun requestTransfer(target: PlayerId, auto: Boolean = false): TransferCheck {
        val now = clock.now()
        val check = checkTransfer(target, now)
        if (check != TransferCheck.OK) { emit(); return check }
        val toName = registry.name(target) ?: Ids.fallbackName(target)
        val o = Outgoing(rng.nextLong(), target, toName, p.record.epoch + 1, now)
        outgoing = o
        sendOffer(o)
        notifier.status(Status.TRANSFER_STARTED, toName)
        emit()
        return TransferCheck.OK
    }

    fun setAutoEnabled(enabled: Boolean) { update { copy(autoEnabled = enabled) }; emit() }

    fun setName(newName: String) {
        name = Wire.clampName(newName)
        registry.visible(clock.now()).forEach { transport.send(it.id, Message.Hello(selfId, name, p.record, reply = false)) }
        emit()
    }

    /** Періодичний виклик (≈ раз на секунду). */
    fun tick() {
        val now = clock.now()
        val wall = clock.wall()
        if (p.cooldowns.any { it.value <= wall }) update { copy(cooldowns = cooldowns.filterValues { v -> v > wall }) }

        outgoing?.let { o ->
            when {
                now - o.startedAt > config.offerTimeoutMs -> abortOutgoing(Status.TRANSFER_TIMEOUT, o)
                !registry.isVisible(o.to, now) -> abortOutgoing(Status.TRANSFER_CANCELLED_NOT_VISIBLE, o)
                now - o.lastSent >= config.retryMs -> sendOffer(o)
            }
        }
        incoming?.let { if (now - it.at > config.incomingTimeoutMs) incoming = null }

        p.unconfirmed?.let { u ->
            if (registry.isVisible(u.to, now) && now - unconfirmedLastSent >= config.retryMs) sendCommit(u)
        }
        registry.visible(now).forEach { if (it.name == null) maybeHello(it.id, now) }
        autoTransfer(now)
        emit()
    }

    // ---------------------------------------------------------------- вхідні повідомлення

    fun onMessage(m: Message) {
        if (m.sender == selfId) return
        when (m) {
            is Message.Hello -> onHello(m)
            is Message.State -> merge(m.record, m.from)
            is Message.Offer -> onOffer(m)
            is Message.Accept -> onAccept(m)
            is Message.Reject -> onReject(m)
            is Message.Cancel -> if (m.to == selfId && incoming?.tid == m.tid) incoming = null
            is Message.Commit -> onCommit(m)
            is Message.Committed -> onCommitted(m)
        }
        emit()
    }

    // ---------------------------------------------------------------- відправник

    private fun checkTransfer(target: PlayerId, now: Long): TransferCheck = when {
        target == selfId -> TransferCheck.SELF
        !isHolder -> TransferCheck.NOT_HOLDER
        outgoing != null || p.unconfirmed != null -> TransferCheck.BUSY
        !registry.isVisible(target, now) -> TransferCheck.NOT_VISIBLE
        registry.name(target) == null -> TransferCheck.NAME_UNKNOWN
        cooldownLeft(target) > 0 -> TransferCheck.COOLDOWN
        else -> TransferCheck.OK
    }

    private fun sendOffer(o: Outgoing) {
        o.lastSent = clock.now()
        transport.send(o.to, Message.Offer(o.tid, selfId, name, o.to, o.toName, o.epoch))
    }

    private fun abortOutgoing(status: Status, o: Outgoing) {
        outgoing = null
        transport.send(o.to, Message.Cancel(o.tid, selfId, o.to))
        notifier.status(status, o.toName)
    }

    private fun onAccept(m: Message.Accept) {
        if (m.to != selfId) return
        val u = p.unconfirmed
        if (u != null && u.tid == m.tid) { sendCommit(u); return }   // дублікат ACCEPT після комміту
        val o = outgoing ?: return
        if (o.tid != m.tid || o.to != m.from) return
        val now = clock.now()
        // Перед підтвердженням — повторна перевірка актуальної BLE-видимості та правил.
        if (!isHolder || p.record.epoch + 1 != o.epoch) { abortOutgoing(Status.TRANSFER_REJECTED, o); return }
        if (!registry.isVisible(o.to, now)) { abortOutgoing(Status.TRANSFER_CANCELLED_NOT_VISIBLE, o); return }
        if (cooldownLeft(o.to) > 0) { abortOutgoing(Status.TRANSFER_REJECTED, o); return }
        // ТОЧКА КОММІТУ: відтепер ми не ловець; одержувач гарантовано дізнається через COMMIT/повтори/State.
        outgoing = null
        val wall = clock.wall()
        val unconfirmed = Unconfirmed(o.tid, o.to, o.toName, o.epoch)
        update {
            copy(
                record = TagRecord(o.to, o.epoch, selfId),
                cooldowns = cooldowns + (o.to to wall + config.cooldownMs),
                unconfirmed = unconfirmed,
            )
        }
        sendCommit(unconfirmed)
        broadcastState(except = o.to)
    }

    private fun onReject(m: Message.Reject) {
        val o = outgoing ?: return
        if (m.to != selfId || o.tid != m.tid || o.to != m.from) return
        outgoing = null
        notifier.status(Status.TRANSFER_REJECTED, o.toName)
    }

    private fun sendCommit(u: Unconfirmed) {
        unconfirmedLastSent = clock.now()
        transport.send(u.to, Message.Commit(u.tid, selfId, name, u.to, u.epoch))
    }

    private fun onCommitted(m: Message.Committed) {
        val u = p.unconfirmed ?: return
        if (m.to == selfId && m.tid == u.tid && m.from == u.to) confirm()
    }

    private fun confirm() {
        val u = p.unconfirmed ?: return
        update { copy(unconfirmed = null) }
        notifier.tagPassed(u.toName)
    }

    // ---------------------------------------------------------------- одержувач

    private fun onOffer(m: Message.Offer) {
        if (m.to != selfId) return
        val now = clock.now()
        registry.setName(m.from, m.fromName)
        fun reject(reason: RejectReason) = transport.send(m.from, Message.Reject(m.tid, selfId, m.from, reason))
        when {
            isHolder || m.epoch <= p.record.epoch -> { reject(RejectReason.STALE); transport.send(m.from, Message.State(selfId, p.record)) }
            cooldownLeft(m.from) > 0 -> reject(RejectReason.COOLDOWN)
            incoming.let { it != null && it.tid != m.tid && now - it.at <= config.incomingTimeoutMs } -> reject(RejectReason.BUSY)
            else -> {
                incoming = Incoming(m.tid, m.from, m.epoch, now)
                transport.send(m.from, Message.Accept(m.tid, selfId, m.from))
            }
        }
    }

    private fun onCommit(m: Message.Commit) {
        if (m.to != selfId) return
        val rec = p.record
        if (m.epoch <= rec.epoch) {
            // Дублікат або запізнілий COMMIT: ніколи не повертаємо мітку назад.
            if (rec.owner == selfId && rec.epoch == m.epoch) transport.send(m.from, Message.Committed(m.tid, selfId, m.from, m.epoch))
            else transport.send(m.from, Message.State(selfId, rec))
            return
        }
        registry.setName(m.from, m.fromName)
        incoming = null
        p = p.copy(record = TagRecord(selfId, m.epoch, m.from))
        gainedTag(m.from, m.fromName)
        transport.send(m.from, Message.Committed(m.tid, selfId, m.from, m.epoch))
        broadcastState(except = m.from)
    }

    private fun gainedTag(previous: PlayerId?, previousName: String?) {
        val wall = clock.wall()
        holderSince = clock.now()
        update {
            copy(
                receivedCount = receivedCount + 1,
                cooldowns = if (previous != null) cooldowns + (previous to wall + config.cooldownMs) else cooldowns,
            )
        }
        notifier.tagReceived(previousName ?: previous?.let { registry.name(it) ?: Ids.fallbackName(it) } ?: "?")
    }

    // ---------------------------------------------------------------- синхронізація запису

    private fun onHello(m: Message.Hello) {
        registry.setName(m.from, m.name)
        merge(m.record, m.from)
        if (!m.reply) transport.send(m.from, Message.Hello(selfId, name, p.record, reply = true))
    }

    private fun merge(remote: TagRecord, from: PlayerId) {
        val u = p.unconfirmed
        if (u != null && from == u.to && remote.owner == u.to && remote.epoch >= u.epoch) confirm()
        val local = p.record
        if (remote.epoch < local.epoch) { transport.send(from, Message.State(selfId, local)); return }
        if (remote.epoch == local.epoch) return
        val wasHolder = isHolder
        p = p.copy(record = remote)
        if (remote.owner == selfId) gainedTag(remote.previous, null)            // пропущений COMMIT, дізналися з обміну
        else if (wasHolder) outgoing = null                                      // захисно: нова епоха з іншим власником
        if (p.unconfirmed != null && remote.epoch > p.unconfirmed!!.epoch) confirm() // мітка пішла далі — одержувач її мав
        incoming?.let { if (it.epoch <= remote.epoch) incoming = null }
        persist()
    }

    private fun broadcastState(except: PlayerId?) {
        registry.visible(clock.now()).filter { it.id != except }.forEach { transport.send(it.id, Message.State(selfId, p.record)) }
    }

    private fun maybeHello(id: PlayerId, now: Long) {
        val peer = registry.peer(id) ?: return
        if (peer.name != null) return
        if (peer.lastHello != PeerRegistry.NEVER && now - peer.lastHello < config.helloRetryMs) return
        peer.lastHello = now
        transport.send(id, Message.Hello(selfId, name, p.record, reply = false))
    }

    // ---------------------------------------------------------------- автопередача

    private fun autoTransfer(now: Long) {
        if (!p.autoEnabled || !isHolder || outgoing != null || p.unconfirmed != null) return
        if (now - holderSince < config.autoHoldMs) return
        val best = registry.visible(now)
            .filter { it.name != null && cooldownLeft(it.id) == 0L && registry.stableFor(it.id, now) >= config.autoStableMs && it.rssi >= config.autoMinRssi }
            .maxByOrNull { it.rssi } ?: return
        requestTransfer(best.id, auto = true)
    }

    // ---------------------------------------------------------------- допоміжне

    private fun cooldownLeft(peer: PlayerId): Long = maxOf(0L, (p.cooldowns[peer] ?: 0L) - clock.wall())

    private inline fun update(block: Persisted.() -> Persisted) { p = p.block(); persist() }
    private fun persist() = storage.save(p)

    fun snapshot(): Snapshot {
        val now = clock.now()
        val wall = clock.wall()
        val holder = isHolder
        val peers = registry.visible(now).sortedBy { it.name ?: "~" }.map {
            val left = cooldownLeft(it.id)
            PeerView(
                id = it.id, name = it.name, rssi = it.rssi.roundToInt(), isOwner = it.id == p.record.owner,
                blockedMsLeft = (left + 999) / 1000 * 1000,
                canTransfer = holder && outgoing == null && p.unconfirmed == null && it.name != null && left == 0L,
            )
        }
        val cd = p.cooldowns.filterValues { it > wall }.maxByOrNull { it.value }
        return Snapshot(
            selfId = selfId, selfName = name, isHolder = holder, ownerId = p.record.owner,
            ownerName = p.record.owner?.let { if (it == selfId) name else registry.name(it) },
            peers = peers, receivedCount = p.receivedCount,
            cooldownPeerName = cd?.let { registry.name(it.key) ?: Ids.fallbackName(it.key) },
            cooldownMsLeft = cd?.let { (it.value - wall + 999) / 1000 * 1000 } ?: 0L,
            awaitingConfirm = p.unconfirmed != null, transferInProgress = outgoing != null,
            autoEnabled = p.autoEnabled, epoch = p.record.epoch,
        )
    }

    private fun emit() {
        val s = snapshot()
        if (s != lastSnapshot) { lastSnapshot = s; listener(s) }
    }
}
