package ua.lovanky.app.game

import ua.lovanky.app.core.Snapshot
import ua.lovanky.app.core.Status
import ua.lovanky.app.core.TransferCheck
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Міст сервіс → UI. Сервіс завжди публікує ПОВНИЙ знімок стану; UI при відкритті бере [latest],
 * тому список гравців ніколи не «застрягає» після повернення з фону (на відміну від одноразових broadcast).
 * Усі виклики — з main thread.
 */
object GameBus {
    sealed class Event {
        data class Check(val check: TransferCheck, val name: String?) : Event()
        data class TransferStatus(val status: Status, val name: String?) : Event()
        data class Radio(val message: String) : Event()
    }

    interface Listener {
        fun onSnapshot(snapshot: Snapshot)
        fun onEvent(event: Event)
    }

    @Volatile var latest: Snapshot? = null
    @Volatile var serviceRunning: Boolean = false
    private val listeners = CopyOnWriteArrayList<Listener>()

    fun add(l: Listener) { listeners.addIfAbsent(l) }
    fun remove(l: Listener) { listeners.remove(l) }
    fun publish(s: Snapshot) { latest = s; listeners.forEach { it.onSnapshot(s) } }
    fun post(e: Event) { listeners.forEach { it.onEvent(e) } }
    fun reset() { latest = null }
}
