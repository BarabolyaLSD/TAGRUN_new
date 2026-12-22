package ua.lovanky.app.core

import org.junit.Assert.*
import org.junit.Test
import java.util.Random

/** Сценарії 3–5 телефонів на реальному коді ядра. Це симуляція радіо, а не перевірка справжнього BLE. */
class TransferScenarioTest {
    private fun SimWorld.ok() { assertEquals("кілька ловців", emptyList<String>(), holderViolations); assertEquals(emptyList<String>(), epochRegress) }

    @Test fun `ручна передача A до B - нотифікації з ніками, епоха росте, всі зійшлись`() {
        val w = SimWorld(3); w.settle()
        val (a, b, c) = w.phones
        assertEquals(TransferCheck.OK, a.engine.requestTransfer(b.id))
        w.run(8_000)
        assertEquals(listOf(1), w.holders())
        assertEquals(listOf("Борис"), a.passed); assertEquals(listOf("Аня"), b.received)
        assertEquals(TagRecord(b.id, 2, a.id), c.engine.record)             // сторонній теж дізнався
        assertTrue(c.received.isEmpty() && c.passed.isEmpty())
        w.ok()
    }

    @Test fun `невидимому телефону передати не можна`() {
        val w = SimWorld(3); w.setRange(0, 2, false); w.settle()
        val (a, _, c) = w.phones
        assertEquals(TransferCheck.NOT_VISIBLE, a.engine.requestTransfer(c.id))
        assertEquals(TransferCheck.NOT_VISIBLE, a.engine.requestTransfer(Ids.random(Random(9))))
        assertEquals(listOf(0), w.holders())
    }

    @Test fun `гравець відомий лише через чужий телефон не може бути одержувачем`() {
        val w = SimWorld(3); w.setRange(0, 2, false); w.settle(10_000)         // A-B, B-C у радіусі; A-C ні
        val (a, b, c) = w.phones
        assertEquals(setOf(b.id), w.visibleIds(0))                              // A бачить тільки B
        assertEquals(setOf(a.id, c.id), w.visibleIds(1))
        // B знає C і навіть має з ним зв'язок, але ловець A не може передати C
        assertEquals(TransferCheck.NOT_VISIBLE, a.engine.requestTransfer(c.id))
        assertEquals(1, a.engine.snapshot().peers.size)
    }

    @Test fun `гравець зник після пропозиції - передача скасована, мітка у відправника`() {
        val w = SimWorld(3); w.settle()
        val (a, b, _) = w.phones
        w.dropIf = { m, _, _ -> m is Message.Accept }                           // ACCEPT не доходить
        assertEquals(TransferCheck.OK, a.engine.requestTransfer(b.id))
        w.run(1_000); w.isolate(1)                                              // B вийшов із радіусу
        w.run(15_000)
        assertEquals(listOf(0), w.holders())
        assertTrue(a.statuses.any { it.first == Status.TRANSFER_CANCELLED_NOT_VISIBLE || it.first == Status.TRANSFER_TIMEOUT })
        assertEquals(1L, a.engine.record.epoch)
        w.ok()
    }

    @Test fun `втрата лише OFFER - таймаут, мітка лишається, повторна спроба працює`() {
        val w = SimWorld(3); w.settle()
        val (a, b, _) = w.phones
        w.dropIf = { m, _, _ -> m is Message.Offer }
        a.engine.requestTransfer(b.id); w.run(14_000)
        assertTrue(a.statuses.any { it.first == Status.TRANSFER_TIMEOUT })
        assertEquals(listOf(0), w.holders())
        w.dropIf = { _, _, _ -> false }
        assertEquals(TransferCheck.OK, a.engine.requestTransfer(b.id)); w.run(8_000)
        assertEquals(listOf(1), w.holders()); w.ok()
    }

    @Test fun `подвійний клік - одна передача`() {
        val w = SimWorld(3); w.settle()
        val (a, b, c) = w.phones
        assertEquals(TransferCheck.OK, a.engine.requestTransfer(b.id))
        assertEquals(TransferCheck.BUSY, a.engine.requestTransfer(c.id))
        w.run(8_000)
        assertEquals(listOf(1), w.holders()); assertEquals(1, a.passed.size); assertTrue(c.received.isEmpty()); w.ok()
    }

    @Test fun `захист 5 хв - лише пряме повернення, потім дозволено`() {
        val w = SimWorld(3); w.settle()
        val (a, b, c) = w.phones
        a.engine.requestTransfer(b.id); w.run(6_000)
        assertEquals(TransferCheck.COOLDOWN, b.engine.requestTransfer(a.id))     // назад до A — ні
        assertTrue(b.engine.snapshot().peers.first { it.id == a.id }.let { it.blockedMsLeft > 0 && !it.canTransfer })
        assertEquals(TransferCheck.OK, b.engine.requestTransfer(c.id))           // а іншим — так
        w.run(8_000)
        assertEquals(listOf(2), w.holders())
        assertEquals(TransferCheck.COOLDOWN, c.engine.requestTransfer(b.id))     // ланцюг: C→B теж пряме повернення
        assertEquals(TransferCheck.OK, c.engine.requestTransfer(a.id))           // C→A не пряме повернення (A передавала B)
        w.run(8_000); assertEquals(listOf(0), w.holders()); w.ok()
    }

    @Test fun `після 5 хв повернення попередньому ловцю дозволене, якщо він видимий`() {
        val w = SimWorld(2); w.settle()
        val (a, b) = w.phones
        a.engine.requestTransfer(b.id); w.run(6_000)
        w.run(250_000)                                                            // 4 хв 10 с
        assertEquals(TransferCheck.COOLDOWN, b.engine.requestTransfer(a.id))
        w.run(60_000)                                                             // > 5 хв від передачі
        assertEquals(0L, b.engine.snapshot().peers.first().blockedMsLeft)
        assertEquals(TransferCheck.OK, b.engine.requestTransfer(a.id)); w.run(8_000)
        assertEquals(listOf(0), w.holders()); assertEquals(2, a.engine.persisted.receivedCount + 1)  // A отримала мітку вдруге
        w.ok()
    }

    @Test fun `повернення після 5 хв заборонене, якщо попередній ловець невидимий`() {
        val w = SimWorld(2); w.settle()
        val (a, b) = w.phones
        a.engine.requestTransfer(b.id); w.run(6_000)
        w.isolate(0); w.run(320_000)
        assertEquals(TransferCheck.NOT_VISIBLE, b.engine.requestTransfer(a.id))
    }

    @Test fun `одержувач сам відхиляє пряме повернення, навіть якщо відправник забув про захист`() {
        val w = SimWorld(3); w.settle()
        val (a, b, _) = w.phones
        a.engine.requestTransfer(b.id); w.run(6_000)
        // B «перевстановив» застосунок: власник і епоха відомі, а захист втрачено
        b.boot(Persisted(record = b.engine.record, autoEnabled = false)); w.run(3_000)
        assertEquals(TransferCheck.OK, b.engine.requestTransfer(a.id))
        w.run(10_000)
        assertEquals(listOf(1), w.holders())
        assertTrue(b.statuses.any { it.first == Status.TRANSFER_REJECTED })
        w.ok()
    }

    @Test fun `захист переживає перезапуск`() {
        val w = SimWorld(2); w.settle()
        val (a, b) = w.phones
        a.engine.requestTransfer(b.id); w.run(6_000)
        b.boot(PersistedCodec.decode(PersistedCodec.encode(b.saved))!!.copy(autoEnabled = false)); w.run(4_000)
        assertEquals(TransferCheck.COOLDOWN, b.engine.requestTransfer(a.id))
    }

    @Test fun `втрата COMMIT - тимчасово без ловця, але ніколи двох, і мітка доходить`() {
        val w = SimWorld(3); w.settle()
        val (a, b, _) = w.phones
        var until = w.clock.t + 6_000
        w.dropIf = { m, _, _ -> m is Message.Commit && w.clock.t < until }
        a.engine.requestTransfer(b.id); w.run(5_000)
        assertTrue(w.holders().isEmpty()); assertTrue(a.engine.snapshot().awaitingConfirm)
        w.run(10_000)
        assertEquals(listOf(1), w.holders()); assertEquals(1, a.passed.size); assertEquals(1, b.received.size)
        assertFalse(a.engine.snapshot().awaitingConfirm); w.ok()
    }

    @Test fun `втрата COMMITTED - повтор COMMIT, сповіщення рівно по одному`() {
        val w = SimWorld(3); w.settle()
        val (a, b, _) = w.phones
        val until = w.clock.t + 9_000
        w.dropIf = { m, _, _ -> m is Message.Committed && w.clock.t < until }
        a.engine.requestTransfer(b.id); w.run(20_000)
        assertEquals(listOf(1), w.holders()); assertEquals(1, a.passed.size); assertEquals(1, b.received.size); w.ok()
    }

    @Test fun `одержувач зник після комміту - передача завершується після повернення і після рестарту відправника`() {
        val w = SimWorld(3); w.settle()
        val (a, b, _) = w.phones
        w.dropIf = { m, _, _ -> m is Message.Commit }
        a.engine.requestTransfer(b.id); w.run(4_000)
        assertTrue(a.engine.snapshot().awaitingConfirm)
        w.isolate(1); w.run(60_000)
        a.boot(PersistedCodec.decode(PersistedCodec.encode(a.saved))!!)           // відправник перезапустився
        assertTrue(a.engine.snapshot().awaitingConfirm)
        w.dropIf = { _, _, _ -> false }; w.isolate(1, true); w.run(20_000)
        assertEquals(listOf(1), w.holders()); assertEquals(1, b.received.size)
        assertEquals(1, a.passed.size); assertFalse(a.engine.snapshot().awaitingConfirm); w.ok()
    }

    @Test fun `автопередача - найближчому, не далекому, із затримкою утримання`() {
        val w = SimWorld(4, auto = true)
        for (i in 0 until 4) for (j in 0 until 4) w.rssi[i][j] = -85
        w.rssi[0][1] = -50; w.rssi[0][3] = -62                                    // B найближчий, C (idx 2) далеко
        w.run(6_000)
        assertEquals(listOf(0), w.holders())                                      // ще тримає (10 с утримання)
        w.run(10_000)
        assertEquals(listOf(1), w.holders()); assertEquals(listOf("Борис"), w.phones[0].passed)
        assertTrue(w.phones[2].received.isEmpty()); w.ok()
    }

    @Test fun `автопередача не повертає мітку попередньому і не віддає далеким`() {
        val w = SimWorld(3, auto = true)
        for (i in 0 until 3) for (j in 0 until 3) w.rssi[i][j] = -85
        w.rssi[0][1] = -50; w.rssi[1][0] = -50                                    // A↔B близько, C далеко від обох
        w.run(120_000)
        assertEquals(listOf(1), w.holders())                                      // A→B, а B→A заблоковано, C далеко
        assertEquals(1, w.phones[0].passed.size); assertTrue(w.phones[2].received.isEmpty()); w.ok()
    }

    @Test fun `вимкнена автопередача не передає ніколи`() {
        val w = SimWorld(3, auto = false); w.run(60_000)
        assertEquals(listOf(0), w.holders())
    }

    @Test fun `пауза сканера довша за вікно ховає гравця лише на цей час`() {
        val w = SimWorld(3); w.settle()
        val (_, b, _) = w.phones
        w.pause(0, 12_000)
        w.run(9_000); assertFalse(b.id in w.visibleIds(0))
        w.run(5_000);  assertTrue(b.id in w.visibleIds(0))
    }

    @Test fun `повна відмова GATT не прибирає гравців зі списку - присутність залежить лише від реклами`() {
        val w = SimWorld(5, seed = 3); w.settle(10_000)                       // усі побачили одне одного й обмінялись іменами
        w.dropRate = 1.0                                                      // жодне GATT-повідомлення не доходить 90 с
        w.run(90_000)
        for (i in 0 until 5) assertEquals("телефон $i", 4, w.visibleIds(i).size)
        val (a, b, _) = w.phones
        assertEquals(TransferCheck.OK, a.engine.requestTransfer(b.id))        // спроба передачі при мертвому каналі...
        w.run(15_000)
        assertEquals(listOf(0), w.holders())                                  // ...скасовується чисто, мітка лишається
        for (i in 0 until 5) assertEquals("телефон $i після спроби", 4, w.visibleIds(i).size)
        w.dropRate = 0.0
        assertEquals(TransferCheck.OK, a.engine.requestTransfer(b.id)); w.run(8_000)
        assertEquals(listOf(1), w.holders()); w.ok()
    }

    @Test fun `регресія - попередній гравець не зникає зі списку при передачах, втратах і паузах до 5 с`() {
        val w = SimWorld(5, seed = 11); w.dropRate = 0.15; w.settle(10_000)
        val rnd = Random(4)
        var missing = 0
        for (step in 1..400) {                                                     // 200 с по 0,5 с
            if (step % 30 == 0) w.holders().firstOrNull()?.let { h ->
                val e = w.phones[h].engine
                e.snapshot().peers.firstOrNull { it.canTransfer }?.let { e.requestTransfer(it.id) }
            }
            if (step % 23 == 0) w.pause(rnd.nextInt(5), 3_000L + rnd.nextInt(2_000))
            w.run(500)
            for (i in 0 until 5) if (w.visibleIds(i).size != 4 && w.clock.t >= w.scanGapUntil[i] + 3_000) missing++
        }
        assertEquals(0, missing)
        assertTrue("передач мало: ${w.phones.sumOf { it.passed.size }}", w.phones.sumOf { it.passed.size } >= 3)
        w.ok()
    }

    @Test fun `п'ять телефонів, 300 с хаосу - один ловець, епохи монотонні, сповіщення збігаються з передачами`() {
        for (seed in listOf(1L, 2L, 3L, 4L, 5L)) {
            val w = SimWorld(5, seed = seed, auto = seed % 2 == 0L)
            w.dropRate = 0.2; w.settle(8_000)
            val rnd = Random(seed)
            for (step in 1..300) {
                if (step % 6 == 0) w.holders().firstOrNull()?.let { h ->
                    val e = w.phones[h].engine
                    e.snapshot().peers.filter { it.canTransfer }.let { l -> if (l.isEmpty()) null else l[rnd.nextInt(l.size)] }?.let { e.requestTransfer(it.id) }
                }
                if (step % 9 == 0) w.pause(rnd.nextInt(5), rnd.nextInt(4_000).toLong())
                if (step % 13 == 0) { val i = rnd.nextInt(5); val j = (i + 1 + rnd.nextInt(4)) % 5; w.setRange(i, j, false); w.run(1_500); w.setRange(i, j, true) }
                if (step % 41 == 0) { val k = rnd.nextInt(5); w.phones[k].boot(PersistedCodec.decode(PersistedCodec.encode(w.phones[k].saved))!!) }   // випадковий перезапуск
                w.run(1_000)
            }
            w.dropRate = 0.0; w.dropIf = { _, _, _ -> false }
            for (i in 0 until 5) w.phones[i].engine.setAutoEnabled(false)
            w.run(60_000)
            assertEquals("seed $seed", emptyList<String>(), w.holderViolations)
            assertEquals("seed $seed", emptyList<String>(), w.epochRegress)
            assertEquals("seed $seed: один ловець", 1, w.holders().size)
            val rec = w.phones.map { it.engine.record }.toSet()
            assertEquals("seed $seed: всі згодні", 1, rec.size)
            val transfers = rec.first().epoch - 1
            assertEquals("seed $seed: отримань", transfers, w.phones.sumOf { it.received.size }.toLong())
            assertEquals("seed $seed: підтверджень", transfers, w.phones.sumOf { it.passed.size }.toLong())
            assertTrue("seed $seed: були передачі", transfers >= 3)
        }
    }
}
