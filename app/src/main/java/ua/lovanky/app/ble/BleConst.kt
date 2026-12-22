package ua.lovanky.app.ble

import java.util.UUID

/** Проблеми радіо; текст користувачу формує сервіс відповідно до мови. */
enum class Problem { GATT_SERVER, BT_OFF, ADV_UNSUPPORTED, ADV_FAILED, SCAN_FAILED }

object BleConst {
    /** "…TAGRUN" у hex: 54 41 47 52 55 4e */
    val SERVICE_UUID: UUID = UUID.fromString("7a1e0001-6c1e-4f6e-9a55-54414752554e")
    val WRITE_UUID: UUID = UUID.fromString("7a1e0002-6c1e-4f6e-9a55-54414752554e")
    /** 0xFFFF — тестовий ідентифікатор виробника. Payload реклами: токен сесії (4 Б) + playerId (8 Б). */
    const val COMPANY_ID = 0xFFFF
    const val ADV_PAYLOAD = 12
    const val DESIRED_MTU = 185

    // Таймаути клієнтських з'єднань (мс)
    const val CONNECT_TIMEOUT = 10_000L
    const val WRITE_TIMEOUT = 5_000L
    const val IDLE_CLOSE = 20_000L
    const val MESSAGE_TTL = 15_000L
    const val MAX_QUEUE = 8
    const val MAX_CONNECTING = 2

    // Сторожі радіо
    const val SCAN_SILENCE_RESTART = 45_000L          // тиша в скані довше за це → перезапуск
    const val SCAN_PERIODIC_RESTART = 20 * 60_000L    // Android 7+ знижує пріоритет сканів, що тривають понад 30 хв
}
