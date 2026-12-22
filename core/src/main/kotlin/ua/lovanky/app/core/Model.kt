package ua.lovanky.app.core

/** Монотонний годинник (для видимості й таймаутів) і настінний (для 5-хвилинного захисту, переживає перезапуск). */
interface Clock {
    fun now(): Long
    fun wall(): Long
}

interface Transport {
    /** Best-effort доставка одному гравцю. Повторні спроби та ідемпотентність — на боці рушія. */
    fun send(to: PlayerId, message: Message)
}

interface Notifier {
    /** Одержувач: «Тобі передали мітку» + нік попереднього ловця. */
    fun tagReceived(fromName: String)
    /** Відправник: «Мітку передано» + нік нового ловця (після підтвердження одержувача). */
    fun tagPassed(toName: String)
    fun status(status: Status, name: String?)
}

interface Storage {
    fun save(state: Persisted)
}

enum class Status { TRANSFER_STARTED, TRANSFER_CANCELLED_NOT_VISIBLE, TRANSFER_TIMEOUT, TRANSFER_REJECTED }

enum class TransferCheck { OK, SELF, NOT_HOLDER, BUSY, NOT_VISIBLE, NAME_UNKNOWN, COOLDOWN }

enum class RejectReason(val code: Int) {
    STALE(1), COOLDOWN(2), BUSY(3);
    companion object { fun of(code: Int): RejectReason? = values().firstOrNull { it.code == code } }
}

/**
 * Єдине джерело правди про мітку. [epoch] зростає лише при передачі; перемагає більша епоха,
 * тому запізніле/повторне повідомлення ніколи не «воскрешає» старого власника.
 */
data class TagRecord(val owner: PlayerId?, val epoch: Long, val previous: PlayerId?) {
    companion object { val EMPTY = TagRecord(null, 0L, null) }
}

/** Передача, яку відправник уже зафіксував локально, але одержувач ще не підтвердив. */
data class Unconfirmed(val tid: Long, val to: PlayerId, val toName: String, val epoch: Long)

data class Persisted(
    val record: TagRecord = TagRecord.EMPTY,
    /** peer -> настінний дедлайн (мс). Захист від прямого повернення: 5 хв. */
    val cooldowns: Map<PlayerId, Long> = emptyMap(),
    val receivedCount: Int = 0,
    val unconfirmed: Unconfirmed? = null,
    val autoEnabled: Boolean = true,
) {
    companion object {
        fun forCreator(id: PlayerId) = Persisted(record = TagRecord(id, 1L, null))
        fun forJoiner() = Persisted()
    }
}

data class Config(
    val visibleMs: Long = 8_000,
    val cooldownMs: Long = 300_000,
    val offerTimeoutMs: Long = 12_000,
    val retryMs: Long = 2_000,
    val incomingTimeoutMs: Long = 15_000,
    val helloRetryMs: Long = 4_000,
    val autoHoldMs: Long = 10_000,
    val autoStableMs: Long = 2_000,
    val autoMinRssi: Int = -70,
)

data class PeerView(
    val id: PlayerId,
    val name: String?,
    val rssi: Int,
    val isOwner: Boolean,
    val blockedMsLeft: Long,
    val canTransfer: Boolean,
)

data class Snapshot(
    val selfId: PlayerId,
    val selfName: String,
    val isHolder: Boolean,
    val ownerId: PlayerId?,
    val ownerName: String?,
    val peers: List<PeerView>,
    val receivedCount: Int,
    val cooldownPeerName: String?,
    val cooldownMsLeft: Long,
    val awaitingConfirm: Boolean,
    val transferInProgress: Boolean,
    val autoEnabled: Boolean,
    val epoch: Long,
) {
    val playerCount: Int get() = peers.size + 1
}
