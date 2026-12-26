package app.vela.core.showtimes

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull

/**
 * Parses the compact JSON [ShowtimesScript] returns into [TheaterShowtimes]. Pure Kotlin;
 * unit-tested against fixtures cut from the saved desktop pages.
 *
 * Policy: a day with no films is dropped; a day whose non-blank `theater` is a different
 * theater than the panel root is dropped too (a multi-theater Search page must never mix
 * Theater B's showtimes under Theater A's name); a film with no formats, and a format with
 * no times, are dropped the same way; an empty panel (no days with films) yields null (no section),
 * never an empty model. Times keep page order sorted by epoch; a film's formats are ordered
 * premium-first ([FormatKinds.rank]); times already past at [nowSec] are kept but flagged.
 * Wrong JSON types are misses, never crashes (safe casts throughout).
 */
object ShowtimesJson {
    private val json = Json { ignoreUnknownKeys = true }

    fun parse(raw: String?, nowSec: Long = System.currentTimeMillis() / 1000): TheaterShowtimes? {
        if (raw.isNullOrBlank() || raw.trim() == "null") return null
        val root = runCatching { json.parseToJsonElement(raw) as? JsonObject }.getOrNull() ?: return null
        val theater = root["theater"]?.takeIf { it !is JsonNull }
            ?.let { it as? JsonPrimitive }?.content?.takeIf { it.isNotBlank() }
        val tz = root["tz"]?.takeIf { it !is JsonNull }
            ?.let { it as? JsonPrimitive }?.content?.takeIf { it.isNotBlank() }
        val days = root["days"]?.takeIf { it !is JsonNull }
            ?.let { it as? JsonArray }?.mapNotNull { parseDay(it, nowSec, theater) }.orEmpty()
        if (days.isEmpty()) return null
        return TheaterShowtimes(theaterName = theater.orEmpty(), timeZoneNote = tz, days = days, source = "Google")
    }

    /** Recompute [ShowTime.past] for a cached model (a reopen past the TTL sees fresh flags). */
    fun refreshPast(model: TheaterShowtimes, nowSec: Long): TheaterShowtimes =
        model.copy(days = model.days.map { d ->
            d.copy(films = d.films.map { f ->
                f.copy(formats = f.formats.map { fmt ->
                    fmt.copy(times = fmt.times.map { t -> t.copy(past = t.epochSeconds < nowSec) })
                })
            })
        })

    private fun parseDay(el: JsonElement, nowSec: Long, rootTheater: String?): ShowDay? {
        val o = el as? JsonObject ?: return null
        val dayTheater = o["theater"]?.takeIf { it !is JsonNull }
            ?.let { it as? JsonPrimitive }?.content?.takeIf { it.isNotBlank() }
        if (!dayTheater.isNullOrBlank() && !rootTheater.isNullOrBlank() &&
            !dayTheater.equals(rootTheater, ignoreCase = true) &&
            !ShowtimesPolicy.nameMatches(rootTheater, dayTheater)
        ) return null
        fun str(key: String): String =
            o[key]?.takeIf { it !is JsonNull }?.let { it as? JsonPrimitive }?.content.orEmpty()
        val films = o["films"]?.takeIf { it !is JsonNull }
            ?.let { it as? JsonArray }?.mapNotNull { parseFilm(it, nowSec) }.orEmpty()
        if (films.isEmpty()) return null
        val label = str("date")
        val anchor = films.minOf { f -> f.formats.minOf { it.times.minOf { t -> t.epochSeconds } } }
        return ShowDay(dateLabel = label, date = anchor, films = films)
    }

    private fun parseFilm(el: JsonElement, nowSec: Long): FilmShows? {
        val o = el as? JsonObject ?: return null
        fun str(key: String): String =
            o[key]?.takeIf { it !is JsonNull }?.let { it as? JsonPrimitive }?.content.orEmpty()
        val id = str("id")
        if (id.isBlank()) return null
        val title = str("title").ifBlank { str("name") }
        if (title.isBlank()) return null
        val formats = o["formats"]?.takeIf { it !is JsonNull }
            ?.let { it as? JsonArray }?.mapNotNull { parseFormat(it, nowSec) }.orEmpty()
        if (formats.isEmpty()) return null
        val ordered = formats.sortedWith(compareBy({ FormatKinds.rank(it.kind) }, { it.label }))
        return FilmShows(filmId = id, title = title, formats = ordered)
    }

    private fun parseFormat(el: JsonElement, nowSec: Long): FormatShows? {
        val o = el as? JsonObject ?: return null
        fun str(key: String): String =
            o[key]?.takeIf { it !is JsonNull }?.let { it as? JsonPrimitive }?.content.orEmpty()
        val label = str("label")
        val times = o["times"]?.takeIf { it !is JsonNull }
            ?.let { it as? JsonArray }?.mapNotNull { parseTime(it, nowSec) }
            ?.sortedBy { it.epochSeconds }.orEmpty()
        if (times.isEmpty()) return null
        val norm = FormatKinds.normalize(label)
        return FormatShows(label = label, kind = norm.kind, tags = norm.tags, times = times)
    }

    private fun parseTime(el: JsonElement, nowSec: Long): ShowTime? {
        val o = el as? JsonObject ?: return null
        val epoch = o["epoch"]?.takeIf { it !is JsonNull }
            ?.let { it as? JsonPrimitive }?.longOrNull ?: return null
        if (epoch <= 0) return null
        val label = o["label"]?.takeIf { it !is JsonNull }
            ?.let { it as? JsonPrimitive }?.content.orEmpty()
        return ShowTime(epochSeconds = epoch, label = label, past = epoch < nowSec)
    }
}
