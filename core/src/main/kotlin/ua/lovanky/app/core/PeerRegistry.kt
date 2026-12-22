package ua.lovanky.app.core

/**
 * Реєстр гравців, яких БЕЗПОСЕРЕДНЬО бачить BLE-сканер цього телефона.
 * Видимість визначається лише свіжістю результатів сканування й не залежить від GATT-з'єднань.
 */
class PeerRegistry(private val visibleMs: Long) {
    class Peer(val id: PlayerId) {
        var name: String? = null
        var lastSeen: Long = NEVER
        var visibleSince: Long = 0L
        var rssi: Double = -100.0
        var lastHello: Long = NEVER
    }

    private val peers = LinkedHashMap<PlayerId, Peer>()

    fun onSighting(id: PlayerId, rssi: Int, now: Long) {
        val p = peers.getOrPut(id) { Peer(id) }
        val gap = p.lastSeen == NEVER || now - p.lastSeen > visibleMs
        if (gap) { p.visibleSince = now; p.rssi = if (rssi in -127..20) rssi.toDouble() else -100.0 }
        else if (rssi in -127..20) p.rssi = p.rssi * 0.7 + rssi * 0.3
        p.lastSeen = now
    }

    fun setName(id: PlayerId, name: String) {
        if (name.isBlank()) return
        peers.getOrPut(id) { Peer(id) }.name = name.trim()
    }

    fun peer(id: PlayerId): Peer? = peers[id]
    fun name(id: PlayerId): String? = peers[id]?.name

    fun isVisible(id: PlayerId, now: Long): Boolean {
        val p = peers[id] ?: return false
        return p.lastSeen != NEVER && now - p.lastSeen <= visibleMs
    }

    fun visible(now: Long): List<Peer> = peers.values.filter { isVisible(it.id, now) }

    fun stableFor(id: PlayerId, now: Long): Long = if (isVisible(id, now)) now - (peers[id]?.visibleSince ?: now) else 0L

    fun clear() = peers.clear()

    companion object { const val NEVER = -1L }
}
