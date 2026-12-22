package ua.lovanky.app.core

import org.junit.Assert.*
import org.junit.Test

class PeerRegistryTest {
    private val a = "aaaaaaaaaaaaaaaa"

    @Test fun `видимий лише доки свіжий скан у межах вікна`() {
        val r = PeerRegistry(8_000)
        assertFalse(r.isVisible(a, 0))
        r.onSighting(a, -50, 1_000)
        assertTrue(r.isVisible(a, 1_000)); assertTrue(r.isVisible(a, 9_000)); assertFalse(r.isVisible(a, 9_001))
    }

    @Test fun `ім'я з повідомлення НЕ робить гравця видимим`() {
        val r = PeerRegistry(8_000)
        r.setName(a, "Борис")
        assertFalse(r.isVisible(a, 0)); assertTrue(r.visible(0).isEmpty())
    }

    @Test fun `стабільність скидається після розриву й не залежить від GATT`() {
        val r = PeerRegistry(8_000)
        r.onSighting(a, -50, 1_000); r.onSighting(a, -50, 5_000)
        assertEquals(4_000, r.stableFor(a, 5_000))
        r.onSighting(a, -50, 20_000)       // пауза 15 с > вікна — відлік спочатку
        assertEquals(0, r.stableFor(a, 20_000))
    }

    @Test fun `rssi згладжується`() {
        val r = PeerRegistry(8_000)
        r.onSighting(a, -50, 0); r.onSighting(a, -90, 100)
        assertTrue(r.peer(a)!!.rssi < -50 && r.peer(a)!!.rssi > -90)
    }
}
