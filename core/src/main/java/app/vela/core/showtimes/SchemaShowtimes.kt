package app.vela.core.showtimes

import app.vela.core.util.PlaceZone
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.time.LocalDateTime
import java.time.ZoneOffset

/** One screening a theater publishes on its own web page. */
data class SiteShow(
    val title: String,
    /** The `startDate` as written ("2026-12-26T14:00:00-08:00"). */
    val start: String,
    val url: String? = null,
    val format: String = "",
    /** The venue the page names for it; null when it names none. */
    val venue: String? = null,
)

/**
 * The screenings in a web page's schema.org data (JSON-LD `ScreeningEvent`, `VisualArtsEvent`, or an
 * `Event` whose `workPresented` is a `Movie`), the form theaters and their ticket shops publish for
 * machines. Pure.
 */
object SchemaShowtimes {
    /** Days with shows the tab keeps. */
    private const val MAX_DAYS = 14

    private val BLOCK = Regex(
        """<script[^>]*type\s*=\s*["']?application/ld\+json["']?[^>]*>(.*?)</script>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )
    private val SCREENING = setOf("ScreeningEvent", "VisualArtsEvent")
    private val GENERAL = setOf("Event", "TheaterEvent")

    /** A ticket shop's "Title - 12/28/26 @ 4:00 pm" back to the title. */
    private val DATE_TAIL = Regex("""\s+-\s+\d{1,2}/\d{1,2}/\d{2,4}\s*@.*$""")
    private val START = Regex("""^(\d{4}-\d\d-\d\d)[T ](\d\d):(\d\d)(?::\d\d(?:\.\d+)?)?\s*(Z|[+-]\d\d(?::?\d\d)?)?$""")

    fun events(html: String): List<SiteShow> {
        val roots = BLOCK.findAll(html).mapNotNull { m ->
            runCatching { Json.parseToJsonElement(m.groupValues[1].trim().trimEnd(';')) }.getOrNull()
        }.toList()
        val byId = HashMap<String, JsonObject>()
        val all = ArrayList<JsonObject>()
        fun walk(e: JsonElement) {
            when (e) {
                is JsonObject -> {
                    all.add(e)
                    val id = e.str("@id")
                    if (id != null && e.size > 1) byId.putIfAbsent(id, e)
                    e.values.forEach(::walk)
                }
                is JsonArray -> e.forEach(::walk)
                else -> Unit
            }
        }
        roots.forEach(::walk)
        fun deref(e: JsonElement?): JsonObject? {
            val o = ((e as? JsonArray)?.firstOrNull() ?: e) as? JsonObject ?: return null
            return o.str("@id")?.let { byId[it] } ?: o
        }
        return all.mapNotNull { e ->
            val types = e.types()
            val work = deref(e["workPresented"])
            val movie = work?.types()?.contains("Movie") == true
            if (types.none { it in SCREENING } && !(movie && types.any { it in GENERAL })) return@mapNotNull null
            val start = e.str("startDate") ?: return@mapNotNull null
            val status = e.str("eventStatus").orEmpty()
            if ("Cancelled" in status || "Postponed" in status) return@mapNotNull null
            val title = (work?.str("name") ?: e.str("name"))?.let { unescape(it).replace(DATE_TAIL, "").trim() }
            if (title.isNullOrEmpty()) return@mapNotNull null
            SiteShow(
                title = title,
                start = start,
                url = (deref(e["offers"])?.str("url") ?: e.str("url"))?.takeIf { it.startsWith("https://") || it.startsWith("http://") },
                format = unescape(e.str("videoFormat") ?: work?.str("videoFormat") ?: "").trim().take(24),
                venue = deref(e["location"])?.str("name")?.let(::unescape),
            )
        }.distinct()
    }

    /**
     * The screenings still to come as the tab's model, by day and film, or null when none is left. A page that
     * lists several venues keeps only this theater's. Times are the theater's wall clock written as if UTC, the
     * scale the tab reads: the clock the page wrote, or for a time written in UTC the clock of [zone] (the
     * phone's when unknown).
     */
    fun build(shows: List<SiteShow>, placeName: String, zone: PlaceZone?, source: String, nowMs: Long): TheaterShowtimes? {
        val venues = shows.mapNotNull { it.venue }.distinct()
        val ours = venues.filter { v ->
            ShowtimesPolicy.nameMatches(placeName, v) || ShowtimesPolicy.nameMatches(v, placeName) ||
                (venues.size == 1 && ShowtimesPolicy.sharesWord(placeName, v))
        }.toSet()
        if (venues.isNotEmpty() && ours.isEmpty()) return null
        val nowSec = nowMs / 1000
        val nowWall = nowSec + offsetAt(zone, nowSec)
        val timed = shows.filter { it.venue == null || it.venue in ours }
            .mapNotNull { s -> wallEpoch(s.start, zone)?.takeIf { it >= nowWall }?.let { it to s } }
            .distinctBy { (at, s) -> listOf(at, s.title.lowercase(), s.format) }
            .sortedBy { it.first }
        val days = timed.groupBy { Math.floorDiv(it.first, 86_400L) }.entries.take(MAX_DAYS).map { (day, ofDay) ->
            val films = ofDay.groupBy { it.second.title.lowercase() }.map { (key, ofFilm) ->
                val formats = ofFilm.groupBy { it.second.format }.map { (label, times) ->
                    val norm = FormatKinds.normalize(label)
                    FormatShows(label, norm.kind, norm.tags, times.map { (at, s) -> ShowTime(at, "", url = s.url) })
                }.sortedWith(compareBy({ FormatKinds.rank(it.kind) }, { it.label }))
                FilmShows(filmId = key, title = ofFilm.first().second.title, formats = formats)
            }
            ShowDay(dateLabel = (day * 86_400L).toString(), date = ofDay.first().first, films = films)
        }
        if (days.isEmpty()) return null
        return TheaterShowtimes(placeName, timeZoneNote = null, days = days, source = source)
    }

    private fun offsetAt(zone: PlaceZone?, epochSec: Long): Int =
        zone?.offsetSec(epochSec) ?: (java.util.TimeZone.getDefault().getOffset(epochSec * 1000) / 1000)

    /** [start] as the theater's wall clock in epoch seconds; null without a clock time. */
    internal fun wallEpoch(start: String, zone: PlaceZone?): Long? {
        val m = START.find(start.trim()) ?: return null
        val (date, hour, minute, offset) = m.destructured
        val written = runCatching { LocalDateTime.parse("${date}T$hour:$minute").toEpochSecond(ZoneOffset.UTC) }.getOrNull() ?: return null
        // Only a time in UTC has to be moved: any other offset is the theater's own and its clock is the one written.
        val utc = offset == "Z" || (offset.isNotEmpty() && offset.all { it == '+' || it == '-' || it == '0' || it == ':' })
        return if (utc) written + offsetAt(zone, written) else written
    }

    private fun JsonObject.str(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() }

    private fun JsonObject.types(): List<String> = when (val t = this["@type"]) {
        is JsonArray -> t.mapNotNull { (it as? JsonPrimitive)?.content }
        is JsonPrimitive -> listOf(t.content)
        else -> emptyList()
    }

    private val ENTITY = Regex("""&(#x[0-9a-fA-F]+|#\d+|amp|quot|apos|lt|gt);""")

    internal fun unescape(s: String): String = ENTITY.replace(s) { m ->
        val e = m.groupValues[1]
        when {
            e == "amp" -> "&"
            e == "quot" -> "\""
            e == "apos" -> "'"
            e == "lt" -> "<"
            e == "gt" -> ">"
            else -> (if (e[1] == 'x') e.drop(2).toIntOrNull(16) else e.drop(1).toIntOrNull())
                ?.takeIf { it in 32..0x10FFFF }?.let { String(Character.toChars(it)) } ?: m.value
        }
    }
}
