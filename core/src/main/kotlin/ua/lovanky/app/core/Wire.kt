package ua.lovanky.app.core

import java.nio.ByteBuffer

/** Повідомлення протоколу. Ростер гравців по мережі не передається: одержувачем може бути лише побачений сканером. */
sealed class Message {
    abstract val sender: PlayerId

    data class Hello(val from: PlayerId, val name: String, val record: TagRecord, val reply: Boolean) : Message() {
        override val sender get() = from
    }
    data class State(val from: PlayerId, val record: TagRecord) : Message() {
        override val sender get() = from
    }
    data class Offer(val tid: Long, val from: PlayerId, val fromName: String, val to: PlayerId, val toName: String, val epoch: Long) : Message() {
        override val sender get() = from
    }
    data class Accept(val tid: Long, val from: PlayerId, val to: PlayerId) : Message() {
        override val sender get() = from
    }
    data class Reject(val tid: Long, val from: PlayerId, val to: PlayerId, val reason: RejectReason) : Message() {
        override val sender get() = from
    }
    data class Cancel(val tid: Long, val from: PlayerId, val to: PlayerId) : Message() {
        override val sender get() = from
    }
    data class Commit(val tid: Long, val from: PlayerId, val fromName: String, val to: PlayerId, val epoch: Long) : Message() {
        override val sender get() = from
    }
    data class Committed(val tid: Long, val from: PlayerId, val to: PlayerId, val epoch: Long) : Message() {
        override val sender get() = from
    }
}

/** Компактний бінарний формат (усі повідомлення < 120 байтів) із токеном сесії, щоб чужі сесії ігнорувались. */
object Wire {
    private const val MAGIC: Byte = 0x54
    private const val VERSION: Byte = 1
    const val MAX_NAME_BYTES = 40

    private const val T_HELLO = 1
    private const val T_STATE = 2
    private const val T_OFFER = 3
    private const val T_ACCEPT = 4
    private const val T_REJECT = 5
    private const val T_CANCEL = 6
    private const val T_COMMIT = 7
    private const val T_COMMITTED = 8

    fun encode(m: Message, token: ByteArray): ByteArray {
        val b = ByteBuffer.allocate(256)
        b.put(MAGIC).put(VERSION).put(token, 0, Ids.TOKEN_BYTES)
        when (m) {
            is Message.Hello -> { b.put(T_HELLO.toByte()); id(b, m.from); str(b, m.name); rec(b, m.record); b.put(if (m.reply) 1 else 0) }
            is Message.State -> { b.put(T_STATE.toByte()); id(b, m.from); rec(b, m.record) }
            is Message.Offer -> { b.put(T_OFFER.toByte()); b.putLong(m.tid); id(b, m.from); str(b, m.fromName); id(b, m.to); str(b, m.toName); b.putLong(m.epoch) }
            is Message.Accept -> { b.put(T_ACCEPT.toByte()); b.putLong(m.tid); id(b, m.from); id(b, m.to) }
            is Message.Reject -> { b.put(T_REJECT.toByte()); b.putLong(m.tid); id(b, m.from); id(b, m.to); b.put(m.reason.code.toByte()) }
            is Message.Cancel -> { b.put(T_CANCEL.toByte()); b.putLong(m.tid); id(b, m.from); id(b, m.to) }
            is Message.Commit -> { b.put(T_COMMIT.toByte()); b.putLong(m.tid); id(b, m.from); str(b, m.fromName); id(b, m.to); b.putLong(m.epoch) }
            is Message.Committed -> { b.put(T_COMMITTED.toByte()); b.putLong(m.tid); id(b, m.from); id(b, m.to); b.putLong(m.epoch) }
        }
        return b.array().copyOf(b.position())
    }

    /** null — пошкоджене, іншої версії або з чужої сесії. */
    fun decode(bytes: ByteArray, token: ByteArray): Message? = try {
        val b = ByteBuffer.wrap(bytes)
        if (b.get() != MAGIC || b.get() != VERSION) null
        else {
            val t = ByteArray(Ids.TOKEN_BYTES); b.get(t)
            if (!t.contentEquals(token.copyOf(Ids.TOKEN_BYTES))) null
            else when (b.get().toInt()) {
                T_HELLO -> { val f = rid(b); val n = rstr(b); val r = rrec(b); Message.Hello(f, n, r, b.get().toInt() == 1) }
                T_STATE -> Message.State(rid(b), rrec(b))
                T_OFFER -> { val tid = b.long; val f = rid(b); val fn = rstr(b); val to = rid(b); val tn = rstr(b); Message.Offer(tid, f, fn, to, tn, b.long) }
                T_ACCEPT -> Message.Accept(b.long, rid(b), rid(b))
                T_REJECT -> { val tid = b.long; val f = rid(b); val to = rid(b); val reason = RejectReason.of(b.get().toInt()); if (reason == null) null else Message.Reject(tid, f, to, reason) }
                T_CANCEL -> Message.Cancel(b.long, rid(b), rid(b))
                T_COMMIT -> { val tid = b.long; val f = rid(b); val fn = rstr(b); val to = rid(b); Message.Commit(tid, f, fn, to, b.long) }
                T_COMMITTED -> { val tid = b.long; val f = rid(b); val to = rid(b); Message.Committed(tid, f, to, b.long) }
                else -> null
            }
        }
    } catch (_: Exception) { null }

    /** Обрізає нік до [MAX_NAME_BYTES] байтів UTF-8 по межі символу (емодзі = 4 байти). */
    fun clampName(name: String): String {
        var out = name.trim()
        while (out.toByteArray(Charsets.UTF_8).size > MAX_NAME_BYTES) out = out.substring(0, out.offsetByCodePoints(out.length, -1))
        return out
    }

    private fun id(b: ByteBuffer, v: PlayerId) { b.put(Ids.toBytes(v)) }
    private fun rid(b: ByteBuffer): PlayerId { val a = ByteArray(Ids.ID_BYTES); b.get(a); return Ids.fromBytes(a, 0) }
    private fun str(b: ByteBuffer, s: String) { val bytes = clampName(s).toByteArray(Charsets.UTF_8); b.put(bytes.size.toByte()); b.put(bytes) }
    private fun rstr(b: ByteBuffer): String { val n = b.get().toInt() and 0xFF; require(n <= MAX_NAME_BYTES); val a = ByteArray(n); b.get(a); return String(a, Charsets.UTF_8) }
    private fun rec(b: ByteBuffer, r: TagRecord) {
        b.put(((if (r.owner != null) 1 else 0) or (if (r.previous != null) 2 else 0)).toByte())
        b.putLong(r.epoch)
        r.owner?.let { id(b, it) }
        r.previous?.let { id(b, it) }
    }
    private fun rrec(b: ByteBuffer): TagRecord {
        val flags = b.get().toInt()
        val epoch = b.long
        val owner = if (flags and 1 != 0) rid(b) else null
        val prev = if (flags and 2 != 0) rid(b) else null
        return TagRecord(owner, epoch, prev)
    }
}

/** Фрагментація під ATT MTU: кадр = [seq][index][count][дані]. Працює і при MTU 23 (20 байтів на запис). */
object Frames {
    const val HEADER = 3

    fun split(payload: ByteArray, maxFrame: Int, seq: Int): List<ByteArray> {
        require(maxFrame > HEADER) { "MTU занадто малий" }
        val chunk = maxFrame - HEADER
        val count = maxOf(1, (payload.size + chunk - 1) / chunk)
        require(count <= 255) { "Повідомлення завелике" }
        return (0 until count).map { i ->
            val from = i * chunk
            val to = minOf(payload.size, from + chunk)
            ByteArray(HEADER + (to - from)).also {
                it[0] = seq.toByte(); it[1] = i.toByte(); it[2] = count.toByte()
                System.arraycopy(payload, from, it, HEADER, to - from)
            }
        }
    }
}

class Reassembler(private val maxBytes: Int = 1024) {
    private class State(val seq: Int, val count: Int) { var next = 0; val data = java.io.ByteArrayOutputStream() }
    private val states = HashMap<String, State>()

    /** Повертає повне повідомлення, коли прийшов останній кадр; збій послідовності скидає стан. */
    fun accept(key: String, frame: ByteArray): ByteArray? {
        if (frame.size < Frames.HEADER) { states.remove(key); return null }
        val seq = frame[0].toInt() and 0xFF
        val idx = frame[1].toInt() and 0xFF
        val count = frame[2].toInt() and 0xFF
        if (count == 0 || idx >= count) { states.remove(key); return null }
        var st = states[key]
        if (idx == 0) { st = State(seq, count); states[key] = st }
        else if (st == null || st.seq != seq || st.count != count || st.next != idx) { states.remove(key); return null }
        st.data.write(frame, Frames.HEADER, frame.size - Frames.HEADER)
        if (st.data.size() > maxBytes) { states.remove(key); return null }
        st.next = idx + 1
        if (st.next == st.count) { states.remove(key); return st.data.toByteArray() }
        return null
    }

    fun clear(key: String) { states.remove(key) }
}
