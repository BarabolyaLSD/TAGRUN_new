package ua.lovanky.app.game

import android.content.Context
import ua.lovanky.app.core.Ids
import ua.lovanky.app.core.PlayerId
import ua.lovanky.app.core.Persisted
import ua.lovanky.app.core.PersistedCodec
import java.security.SecureRandom
import java.util.Locale

/** Профіль, код сесії та збережений стан рушія. Уся ігрова логіка живе в core.GameEngine, а не тут. */
object GameRepository {
    private const val PREFS = "tagrun_v2"
    private const val ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"

    private fun localized(context: Context, uk: String, en: String, pl: String): String =
        when (language(context)) { "en" -> en; "pl" -> pl; else -> uk }

    fun playerId(context: Context): PlayerId {
        val saved = prefs(context).getString("player_id", null)
        if (saved != null && Ids.isValid(saved)) return saved
        return Ids.random().also { prefs(context).edit().putString("player_id", it).apply() }
    }

    fun createGame(context: Context, nickname: String): String {
        require(nickname.isNotBlank()) { localized(context, "Вкажи ім’я гравця", "Enter a player name", "Wpisz nazwę gracza") }
        val rng = SecureRandom()
        val code = buildString { repeat(6) { append(ALPHABET[rng.nextInt(ALPHABET.length)]) } }
        prefs(context).edit().putString("session_code", code).putString("player_name", nickname.trim())
            .putString("engine_state", PersistedCodec.encode(Persisted.forCreator(playerId(context)))).apply()
        return code
    }

    fun joinGame(context: Context, code: String, nickname: String): String {
        val normalized = code.trim().uppercase(Locale.ROOT)
        require(normalized.matches(Regex("[A-HJ-NP-Z2-9]{6}"))) {
            localized(context, "Код має містити 6 символів", "The code must contain 6 characters", "Kod musi mieć 6 znaków")
        }
        require(nickname.isNotBlank()) { localized(context, "Вкажи ім’я гравця", "Enter a player name", "Wpisz nazwę gracza") }
        prefs(context).edit().putString("session_code", normalized).putString("player_name", nickname.trim())
            .putString("engine_state", PersistedCodec.encode(Persisted.forJoiner())).apply()
        return normalized
    }

    fun currentCode(context: Context) = prefs(context).getString("session_code", "") ?: ""
    fun currentName(context: Context) = prefs(context).getString("player_name", "") ?: ""
    fun language(context: Context): String = prefs(context).getString("language", "uk") ?: "uk"
    fun saveLanguage(context: Context, language: String) { prefs(context).edit().putString("language", language).apply() }
    fun currentAvatar(context: Context) = prefs(context).getString("player_avatar", "🐺") ?: "🐺"
    fun saveProfile(context: Context, nickname: String, avatar: String) {
        prefs(context).edit().putString("player_name", nickname.trim()).putString("player_avatar", avatar).apply()
    }

    fun loadPersisted(context: Context): Persisted =
        PersistedCodec.decode(prefs(context).getString("engine_state", null)) ?: Persisted.forJoiner()

    fun savePersisted(context: Context, state: Persisted) {
        prefs(context).edit().putString("engine_state", PersistedCodec.encode(state)).apply()
    }

    fun isTagHolder(context: Context): Boolean = loadPersisted(context).record.owner == playerId(context)
    fun receivedTagCount(context: Context): Int = loadPersisted(context).receivedCount

    fun clear(context: Context) {
        prefs(context).edit().remove("session_code").remove("engine_state").apply()
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
