package ua.lovanky.app.core

import java.security.MessageDigest
import java.security.SecureRandom

/** Стабільний ідентифікатор гравця: 8 випадкових байтів у hex (16 символів). */
typealias PlayerId = String

object Ids {
    const val ID_BYTES = 8
    const val TOKEN_BYTES = 4
    private const val HEX = "0123456789abcdef"

    fun random(rng: java.util.Random = SecureRandom()): PlayerId {
        val b = ByteArray(ID_BYTES)
        rng.nextBytes(b)
        return fromBytes(b, 0)
    }

    fun isValid(id: String): Boolean = id.length == ID_BYTES * 2 && id.all { it in HEX }

    fun toBytes(id: PlayerId): ByteArray {
        require(isValid(id)) { "Невірний id гравця" }
        return ByteArray(ID_BYTES) { i -> ((HEX.indexOf(id[2 * i]) shl 4) or HEX.indexOf(id[2 * i + 1])).toByte() }
    }

    fun fromBytes(b: ByteArray, offset: Int): PlayerId {
        val sb = StringBuilder(ID_BYTES * 2)
        for (i in 0 until ID_BYTES) {
            val v = b[offset + i].toInt() and 0xFF
            sb.append(HEX[v ushr 4]).append(HEX[v and 0x0F])
        }
        return sb.toString()
    }

    /** Короткий токен сесії (4 байти SHA-256 від коду) для BLE-фільтра та всіх повідомлень. */
    fun sessionToken(code: String): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(code.trim().uppercase().toByteArray(Charsets.UTF_8)).copyOf(TOKEN_BYTES)

    fun fallbackName(id: PlayerId): String = "#" + id.take(4)
}
