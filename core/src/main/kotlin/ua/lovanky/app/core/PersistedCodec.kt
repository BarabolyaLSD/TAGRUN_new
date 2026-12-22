package ua.lovanky.app.core

import java.net.URLDecoder
import java.net.URLEncoder

/** Текстове збереження стану (SharedPreferences) без залежності від org.json — щоб тестувалось на JVM. */
object PersistedCodec {
    fun encode(p: Persisted): String = buildString {
        append("v1\n")
        append("owner=").append(p.record.owner ?: "-").append('\n')
        append("prev=").append(p.record.previous ?: "-").append('\n')
        append("epoch=").append(p.record.epoch).append('\n')
        append("count=").append(p.receivedCount).append('\n')
        append("auto=").append(if (p.autoEnabled) 1 else 0).append('\n')
        p.cooldowns.forEach { (id, until) -> append("cd=").append(id).append(':').append(until).append('\n') }
        p.unconfirmed?.let { u ->
            append("unc=").append(u.tid).append(':').append(u.to).append(':').append(u.epoch).append(':')
                .append(URLEncoder.encode(u.toName, "UTF-8")).append('\n')
        }
    }

    fun decode(text: String?): Persisted? {
        if (text.isNullOrBlank()) return null
        return try {
            val lines = text.lines().filter { it.isNotBlank() }
            if (lines.firstOrNull() != "v1") return null
            val kv = lines.drop(1).map { it.substringBefore('=') to it.substringAfter('=') }
            fun one(k: String) = kv.firstOrNull { it.first == k }?.second
            fun id(v: String?) = if (v == null || v == "-") null else v.also { require(Ids.isValid(it)) }
            val cds = kv.filter { it.first == "cd" }.associate { (_, v) ->
                val (i, t) = v.split(':'); require(Ids.isValid(i)); i to t.toLong()
            }
            val unc = one("unc")?.let { v ->
                val parts = v.split(':', limit = 4)
                require(Ids.isValid(parts[1]))
                Unconfirmed(parts[0].toLong(), parts[1], URLDecoder.decode(parts[3], "UTF-8"), parts[2].toLong())
            }
            Persisted(
                record = TagRecord(id(one("owner")), one("epoch")!!.toLong(), id(one("prev"))),
                cooldowns = cds, receivedCount = one("count")!!.toInt(), unconfirmed = unc, autoEnabled = one("auto") != "0",
            )
        } catch (_: Exception) { null }
    }
}
