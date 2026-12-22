package ua.lovanky.app.core

import org.junit.Assert.*
import org.junit.Test
import java.util.Random

class WireTest {
    private val token = Ids.sessionToken("ABC234")
    private val rng = Random(5)
    private fun id() = Ids.random(rng)
    private val rec = TagRecord(id(), 7L, id())

    private fun messages(name: String): List<Message> {
        val a = id(); val b = id()
        return listOf(
            Message.Hello(a, name, rec, true), Message.Hello(a, name, TagRecord.EMPTY, false), Message.State(a, rec),
            Message.Offer(-5L, a, name, b, name, 9L), Message.Accept(1L, a, b), Message.Reject(2L, a, b, RejectReason.COOLDOWN),
            Message.Cancel(3L, a, b), Message.Commit(4L, a, name, b, 10L), Message.Committed(5L, a, b, 10L),
        )
    }

    @Test fun `усі повідомлення кодуються й розкодовуються без втрат`() {
        for (m in messages("Олександр")) assertEquals(m, Wire.decode(Wire.encode(m, token), token))
    }

    @Test fun `найгірший випадок, емодзі в ніку, повідомлення менші за 130 байтів`() {
        val worst = "😀".repeat(20)   // 20 символів = 80 байтів UTF-8, буде обрізано до 40
        for (m in messages(worst)) {
            val bytes = Wire.encode(m, token)
            assertTrue("${m::class.simpleName}: ${bytes.size}", bytes.size < 130)
            assertNotNull(Wire.decode(bytes, token))
        }
    }

    @Test fun `старий PEERS-ростер більше не потрібен - ріст кількості телефонів не збільшує повідомлення`() {
        val sizes = (3..5).map { Wire.encode(Message.Hello(id(), "A".repeat(20), rec, false), token).size }.toSet()
        assertEquals(1, sizes.size)
    }

    @Test fun `чужа сесія, сміття та інша версія відкидаються`() {
        val m = Message.State(id(), rec)
        assertNull(Wire.decode(Wire.encode(m, token), Ids.sessionToken("ZZZZZ9")))
        assertNull(Wire.decode(byteArrayOf(1, 2, 3), token))
        assertNull(Wire.decode(ByteArray(0), token))
        val bad = Wire.encode(m, token).also { it[1] = 99 }
        assertNull(Wire.decode(bad, token))
        val truncated = Wire.encode(Message.Offer(1, id(), "a", id(), "b", 3), token).let { it.copyOf(it.size - 3) }
        assertNull(Wire.decode(truncated, token))
    }

    @Test fun `clampName не рве емодзі навпіл`() {
        val s = Wire.clampName("ab" + "😀".repeat(15))
        assertTrue(s.toByteArray(Charsets.UTF_8).size <= Wire.MAX_NAME_BYTES)
        assertTrue(s.endsWith("😀"))
    }

    private fun roundTrip(mtu: Int) {
        val reassembler = Reassembler()
        for (m in messages("Олександр")) {
            val payload = Wire.encode(m, token)
            val frames = Frames.split(payload, mtu - 3, seq = 7)
            frames.forEach { assertTrue(it.size <= mtu - 3) }
            var out: ByteArray? = null
            frames.forEach { out = reassembler.accept("dev", it) ?: out }
            assertArrayEquals(payload, out)
        }
    }

    @Test fun `фрагментація працює при MTU 23 і 247`() { roundTrip(23); roundTrip(247) }

    @Test fun `втрата кадру скидає збірку й не склеює сміття`() {
        val payload = Wire.encode(Message.Offer(1, id(), "Олександр", id(), "Борис", 2), token)
        val frames = Frames.split(payload, 20, 1)
        assertTrue(frames.size > 2)
        val r = Reassembler()
        assertNull(r.accept("d", frames[0])); assertNull(r.accept("d", frames[2]))          // кадр 1 загублено
        frames.drop(1).forEach { assertNull(r.accept("d", it)) }                             // хвіст без голови не збирається
        var out: ByteArray? = null
        frames.forEach { out = r.accept("d", it) ?: out }                                    // повтор з початку — збирається
        assertArrayEquals(payload, out)
    }

    @Test fun `PersistedCodec зберігає стан включно з непідтвердженою передачею`() {
        val a = id(); val b = id()
        val p = Persisted(TagRecord(a, 12, b), mapOf(b to 123456L), 4, Unconfirmed(99L, b, "Бор=ис&co", 12), autoEnabled = false)
        assertEquals(p, PersistedCodec.decode(PersistedCodec.encode(p)))
        assertEquals(Persisted.forJoiner(), PersistedCodec.decode(PersistedCodec.encode(Persisted.forJoiner())))
        assertNull(PersistedCodec.decode("сміття"))
        assertNull(PersistedCodec.decode(null))
    }
}
