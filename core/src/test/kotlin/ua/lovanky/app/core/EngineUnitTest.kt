package ua.lovanky.app.core

import org.junit.Assert.*
import org.junit.Test
import java.util.Random

/** Точні перевірки правил на одному рушії з підробним транспортом (без випадковості симулятора). */
class EngineUnitTest {
    private class Fake : Transport, Notifier, Storage {
        val sent = mutableListOf<Pair<PlayerId, Message>>()
        val passed = mutableListOf<String>(); val received = mutableListOf<String>(); val statuses = mutableListOf<Status>()
        override fun send(to: PlayerId, message: Message) { sent += to to message }
        override fun tagReceived(fromName: String) { received += fromName }
        override fun tagPassed(toName: String) { passed += toName }
        override fun status(status: Status, name: String?) { statuses += status }
        override fun save(state: Persisted) {}
        inline fun <reified T : Message> last(): T? = sent.map { it.second }.filterIsInstance<T>().lastOrNull()
    }

    private val a = "a".repeat(16)
    private val b = "b".repeat(16)
    private val clock = SimClock(1_000)
    private val fa = Fake()
    private val ea = GameEngine(a, "Аня", clock, fa, fa, fa, Config(), Persisted.forCreator(a).copy(autoEnabled = false), Random(1))

    private fun meet(sightRssi: Int = -50) { ea.onSighting(b, sightRssi); ea.onMessage(Message.Hello(b, "Борис", TagRecord(a, 1, null), reply = true)) }

    @Test fun `немає імені - немає передачі`() {
        ea.onSighting(b, -50)
        assertEquals(TransferCheck.NAME_UNKNOWN, ea.requestTransfer(b))
        assertTrue(fa.last<Message.Hello>() != null)   // ім'я запитано через HELLO
    }

    @Test fun `ім'я з чужого повідомлення без скану не дає права на передачу`() {
        ea.onMessage(Message.Hello(b, "Борис", TagRecord(a, 1, null), reply = true))
        assertEquals(TransferCheck.NOT_VISIBLE, ea.requestTransfer(b))
    }

    @Test fun `сам собі, не ловець, подвійний запит`() {
        meet()
        assertEquals(TransferCheck.SELF, ea.requestTransfer(a))
        assertEquals(TransferCheck.OK, ea.requestTransfer(b))
        assertEquals(TransferCheck.BUSY, ea.requestTransfer(b))
        val eb = GameEngine(b, "Борис", clock, Fake(), fa, fa, Config(), Persisted.forJoiner(), Random(2))
        assertEquals(TransferCheck.NOT_HOLDER, eb.requestTransfer(a))
    }

    @Test fun `ACCEPT після зникнення гравця не комітить передачу`() {
        meet()
        ea.requestTransfer(b)
        val offer = fa.last<Message.Offer>()!!
        clock.t += 9_000                                   // скан не бачив B понад вікно; tick ще не встиг скасувати
        ea.onMessage(Message.Accept(offer.tid, b, a))
        assertTrue(ea.isHolder)
        assertEquals(1L, ea.record.epoch)
        assertNotNull(fa.last<Message.Cancel>())
        assertNull(fa.last<Message.Commit>())
        assertTrue(Status.TRANSFER_CANCELLED_NOT_VISIBLE in fa.statuses)
    }

    @Test fun `ACCEPT від видимого комітить, а Мітку передано лише після COMMITTED`() {
        meet()
        ea.requestTransfer(b)
        val offer = fa.last<Message.Offer>()!!
        clock.t += 500; ea.onSighting(b, -50)
        ea.onMessage(Message.Accept(offer.tid, b, a))
        assertFalse(ea.isHolder)
        assertEquals(TagRecord(b, 2, a), ea.record)
        assertTrue(ea.snapshot().awaitingConfirm)
        assertTrue(fa.passed.isEmpty())                       // ще рано казати «передано»
        val commit = fa.last<Message.Commit>()!!
        ea.onMessage(Message.Committed(commit.tid, b, a, commit.epoch))
        assertEquals(listOf("Борис"), fa.passed)
        assertFalse(ea.snapshot().awaitingConfirm)
        ea.onMessage(Message.Committed(commit.tid, b, a, commit.epoch))   // дублікат
        assertEquals(1, fa.passed.size)
    }

    @Test fun `ACCEPT з чужим tid або від чужого ігнорується`() {
        meet(); ea.requestTransfer(b)
        val offer = fa.last<Message.Offer>()!!
        ea.onMessage(Message.Accept(offer.tid + 1, b, a))
        ea.onMessage(Message.Accept(offer.tid, "c".repeat(16), a))
        assertTrue(ea.isHolder)
    }

    @Test fun `одержувач не змінює стан від OFFER - лише від COMMIT`() {
        val fb = Fake()
        val eb = GameEngine(b, "Борис", clock, fb, fb, fb, Config(), Persisted.forJoiner(), Random(2))
        eb.onMessage(Message.Offer(5, a, "Аня", b, "Борис", 2))
        assertNotNull(fb.last<Message.Accept>())
        assertFalse(eb.isHolder); assertEquals(TagRecord.EMPTY, eb.record)        // раніше OFFER одразу переписував власника
        eb.onMessage(Message.Commit(5, a, "Аня", b, 2))
        assertTrue(eb.isHolder); assertEquals(listOf("Аня"), fb.received)
    }

    @Test fun `OFFER від того, кому щойно передали, відхиляється одержувачем`() {
        val fb = Fake()
        val eb = GameEngine(b, "Борис", clock, fb, fb, fb, Config(), Persisted(TagRecord(b, 2, a), mapOf(a to clock.wall() + 200_000), 1), Random(2))
        eb.onMessage(Message.Offer(9, a, "Аня", b, "Борис", 3))
        assertEquals(RejectReason.STALE, fb.last<Message.Reject>()!!.reason)       // B ще ловець
        val ec = GameEngine(a, "Аня", clock, fb, fb, fb, Config(), Persisted(TagRecord("c".repeat(16), 3, b), mapOf(b to clock.wall() + 200_000), 1), Random(3))
        ec.onMessage(Message.Offer(10, b, "Борис", a, "Аня", 4))
        assertEquals(RejectReason.COOLDOWN, fb.last<Message.Reject>()!!.reason)
        assertNull(fb.sent.map { it.second }.filterIsInstance<Message.Accept>().lastOrNull { it.tid == 10L })
    }

    @Test fun `зайнятий одержувач відхиляє другу пропозицію, але повторну з тим самим tid приймає`() {
        val fb = Fake()
        val eb = GameEngine(b, "Борис", clock, fb, fb, fb, Config(), Persisted.forJoiner(), Random(2))
        val c = "c".repeat(16)
        eb.onMessage(Message.Offer(1, a, "Аня", b, "Борис", 2))
        eb.onMessage(Message.Offer(2, c, "Віка", b, "Борис", 2))
        assertEquals(RejectReason.BUSY, fb.last<Message.Reject>()!!.reason)
        eb.onMessage(Message.Offer(1, a, "Аня", b, "Борис", 2))
        assertEquals(2, fb.sent.count { it.second is Message.Accept })
    }

    @Test fun `запізнілий COMMIT і застарілий STATE не відкочують власника`() {
        val fb = Fake()
        val c = "c".repeat(16)
        val eb = GameEngine(b, "Борис", clock, fb, fb, fb, Config(), Persisted(TagRecord(c, 3, b), emptyMap(), 1), Random(2))   // B вже передав далі C
        eb.onMessage(Message.Commit(1, a, "Аня", b, 2))
        assertFalse(eb.isHolder); assertEquals(3L, eb.record.epoch)
        eb.onMessage(Message.State(a, TagRecord(a, 1, null)))
        assertEquals(TagRecord(c, 3, b), eb.record)
        assertNotNull(fb.last<Message.State>())        // відправнику повідомлено актуальний стан
    }

    @Test fun `пропущений COMMIT лікується через обмін записом`() {
        val fb = Fake()
        val eb = GameEngine(b, "Борис", clock, fb, fb, fb, Config(), Persisted.forJoiner(), Random(2))
        eb.onMessage(Message.State(a, TagRecord(b, 2, a)))
        assertTrue(eb.isHolder); assertEquals(1, fb.received.size)
        eb.onMessage(Message.State(a, TagRecord(b, 2, a)))
        assertEquals(1, fb.received.size)
    }

    @Test fun `непідтверджена передача підтверджується записом одержувача`() {
        meet(); ea.requestTransfer(b)
        val offer = fa.last<Message.Offer>()!!
        clock.t += 300; ea.onSighting(b, -50)
        ea.onMessage(Message.Accept(offer.tid, b, a))
        ea.onMessage(Message.State(b, TagRecord(b, 2, a)))
        assertEquals(listOf("Борис"), fa.passed)
    }

    @Test fun `ніка обрізає при створенні рушія`() {
        val e = GameEngine(a, "😀".repeat(30), clock, fa, fa, fa, Config(), Persisted.forJoiner(), Random(2))
        assertTrue(e.snapshot().selfName.toByteArray().size <= Wire.MAX_NAME_BYTES)
    }
}
