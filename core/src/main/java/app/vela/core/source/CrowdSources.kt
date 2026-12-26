package app.vela.core.source

import app.vela.core.model.DayBusyness
import app.vela.core.model.HourBusyness
import app.vela.core.model.Place
import app.vela.core.model.PopularTimes
import app.vela.core.source.SourceText.at
import app.vela.core.source.SourceText.number
import app.vela.core.source.SourceText.rows
import app.vela.core.source.SourceText.text
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import kotlin.math.roundToInt

/** How busy a place was at [atMs], as [label] counted it: [percent] of its room, with the [people] in it where it says so, or the [waitMin] at its door.
 *  [word] = what is waited for, or a level the operator gives in words; [lifts] a mountain's, the longest wait first; [measuredMs] where the
 *  operator says when it measured. */
data class Crowd(
    val key: String, val label: String, val percent: Int?, val people: Int?, val waitMin: Int?, val atMs: Long,
    val word: CrowdWord? = null, val lifts: List<LiftWait> = emptyList(), val measuredMs: Long = atMs,
)

/** How full [place], a gym, a library or a museum, is now, or how long people wait there: an emergency room, a border, a ski lift, a Tube station; null for any other place and when nobody has counted within [CROWD_FRESH_MS]. */
suspend fun LiveSources.crowd(place: Place, enabled: (String) -> Boolean = { true }): Crowd? = withContext(Dispatchers.IO) {
    fun suits(key: String) = serves(key, place.location, enabled) && CrowdReaders.suits(place, rules(key))
    val got = listOf("crunch", "magicline", "fitx").firstOrNull { suits(it) }?.let { ask(it, place.category) { CrowdReaders.gym(this, place) } }
        ?: (if (suits("affluences")) ask("affluences", place.category) { CrowdReaders.affluences(this, place) } else null)
        ?: WaitDefaults.LIVE.keys.filter { suits(it) }.firstNotNullOfOrNull { key -> ask(key, place.category) { WaitReaders.read(this, place) } }
        ?: if (suits("tfl")) ask("tfl", place.category) { WaitReaders.station(this, place) }?.now else null
    got?.takeIf { now() - it.atMs in 0..CROWD_FRESH_MS } // a kept one from an hour ago says nothing about now
}

/** The usual week of [place] in percent of its busiest hour, and who counted it: Transport for London a Tube station, Yandex Maps the rest. */
class SourceWeek(val label: String, val times: PopularTimes)

suspend fun LiveSources.week(place: Place, enabled: (String) -> Boolean = { true }): SourceWeek? = withContext(Dispatchers.IO) {
    fun suits(key: String) = serves(key, place.location, enabled) && CrowdReaders.suits(place, rules(key))
    if (suits("tfl")) ask("tfl", place.category) { WaitReaders.station(this, place) }?.let { SourceWeek(rules("tfl").text("label"), it.week) }
    else if (suits("yandexweek")) ask("yandexweek", place.category) { CrowdReaders.week(this, place) }?.let { SourceWeek("Yandex Maps", it) }
    else null
}

const val CROWD_FRESH_MS = 30 * 60_000L

internal object CrowdReaders {
    private const val WEEK_MS = 7 * 86_400_000L
    private val WEEKDAYS = listOf("monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday")

    /** By the place's kind or, for a chain, its name; a source with `always` boxes takes every place in those. */
    fun suits(place: Place, r: SourceRules): Boolean =
        r.text("always").let { it.isNotEmpty() && LiveText.inBoxes(it, place.location) } ||
            r.list("kinds").any { place.category?.contains(it, ignoreCase = true) == true } || chain(place, r) != null

    private fun chain(place: Place, r: SourceRules): String? = r.list("names").takeIf { r.text("kinds").isEmpty() }?.firstOrNull { place.name.contains(it, ignoreCase = true) }

    private fun hourAt(zone: String?, at: Long): Int? = runCatching { Instant.ofEpochMilli(at).atZone(ZoneId.of(zone.orEmpty())).hour }.getOrNull()

    /** [word] and [percent] say the same ("light=0-45,moderate=10-75"): the second reading of one number. */
    private fun fits(r: SourceRules, word: String?, percent: Double): Boolean =
        r.list("words").firstOrNull { it.substringBefore('=') == word }?.substringAfter('=')?.split('-')?.let { (a, b) -> percent in a.toDouble()..b.toDouble() } == true

    // --- libraries, museums

    suspend fun affluences(ask: LiveAsk, place: Place): Crowd? = ask.reply(ask.url("url", place.location), ask.keep(5)) { body, at ->
        val r = ask.rules
        listOf(LiveText.rows(body, r.text("rows")).toList().firstNotNullOfOrNull { e -> // a list: "nobody here" is an answer, not a failure
            val hits = r.list("names").mapNotNull { n -> e.text(n)?.let { SourceHit(it, LiveText.point(e, r), e.text(r.text("address")), city = e.text(r.text("city"))) } }
            if (hits.none { SourceMatch.score(place, it) > 0.0 } || !sameTown(place, e, r)) null else fill(e, r, at)
        })
    }?.first()

    /** A library can be pinned at its head office in another town: with both addresses known, the town or the postcode must agree. */
    private fun sameTown(place: Place, e: JsonElement, r: SourceRules): Boolean {
        val mine = place.address?.takeIf { a -> a.any { it.isDigit() } } ?: return true
        val zip = LiveText.plain(e, r.text("zip")); val city = e.text(r.text("city"))
        if (zip == null && city == null || !Regex("""\b\d{4,5}\b""").containsMatchIn(mine)) return true
        return zip != null && zip in mine || city != null && mine.contains(city, ignoreCase = true)
    }

    private fun fill(e: JsonElement, r: SourceRules, at: Long): Crowd? {
        val f = e.at(r.text("now"))
        if (e.text(r.text("level")) != r.text("counted") || LiveText.plain(e, r.text("closed")) != "false" || LiveText.plain(f, r.text("opened")) != "true") return null
        val full = f.number(r.text("fill")); val wait = f.number(r.text("wait"))
        return when {
            full != null -> if (full in 0.0..100.0) Crowd(r.key, "Affluences", full.roundToInt(), null, null, at) else null
            wait != null -> if (wait in 0.0..300.0) Crowd(r.key, "Affluences", null, null, wait.roundToInt(), at) else null
            else -> null
        }
    }

    // --- gyms

    suspend fun gym(ask: LiveAsk, place: Place): Crowd? {
        val r = ask.rules
        val chain = chain(place, r) ?: return null
        val listDays = if (r.key == "crunch") 1 else 7
        // The chain is known, so the club is the one of that chain at this street, phone or spot.
        val club = ask.reply(r.text("urlList"), listDays * 86_400_000L, r.text("markList")) { body, _ ->
            val rows = LiveText.rows(body, r.text("rows")).filter { r.key == "crunch" || it.text(r.text("name"))?.contains(chain, ignoreCase = true) == true }.toList()
            if (rows.isEmpty()) null else rows.filter { LiveText.holds(it, r.text("ok")) }
                .map { it to PlaceMatcher.evaluate(place, place.name, LiveText.point(it, r), LiveText.joined(it, r.text("address")), it.text(r.text("phone"))) }
                .filter { it.second.accepted && it.second.distanceM != null }.sortedByDescending { it.second.confidence }.take(1).map { it.first }
        }?.firstOrNull() ?: return null
        val id = LiveText.plain(club, r.text("id")) ?: return null
        return ask.reply(r.url("url", "ID" to id), ask.keep(5)) { body, at ->
            if (r.key == "crunch") listOf(counted(body, r, at)) else SourceText.json(body)?.let { listOf(hourly(it, r, chain, club.text(r.text("zone")), at)) }
        }?.first()
    }

    /** One field of the JSON that stands, escaped, in the club's page. */
    private fun field(body: String, name: String): String? = Regex(Regex.escape(name) + "(?:\"|&quot;):(?:\"|&quot;)?([A-Za-z0-9_]+)").find(body)?.groupValues?.get(1)

    private fun counted(body: String, r: SourceRules, at: Long): Crowd? {
        val people = field(body, r.text("people"))?.toIntOrNull() ?: throw SourceStop(SourceTrouble.BROKEN)
        val room = field(body, r.text("room"))?.toIntOrNull() ?: throw SourceStop(SourceTrouble.BROKEN)
        if (room !in 20..r.number("maxRoom", 1_500L).toInt()) return null
        val percent = people * 100.0 / room
        return if (fits(r, field(body, r.text("word")), percent)) Crowd(r.key, "Crunch Fitness", percent.roundToInt(), people, null, at) else null
    }

    private fun hourly(e: JsonElement, r: SourceRules, chain: String, zone: String?, at: Long): Crowd? {
        val hours = e.rows(r.text("hours")).ifEmpty { throw SourceStop(SourceTrouble.BROKEN) }
        val fills = hours.map { it.number(r.text("fill")) ?: throw SourceStop(SourceTrouble.BROKEN) }
        if (fills.all { it == 0.0 }) return null // a counter that is switched off
        val now = hours.singleOrNull { LiveText.plain(it, r.text("current")) == "true" } ?: return null
        val percent = now.number(r.text("fill"))?.takeIf { it in 0.0..100.0 && fits(r, now.text(r.text("word")), it) } ?: return null
        // Their clock and ours must mean the same hour.
        val hour = now.text(r.text("from"))?.let { runCatching { LocalTime.parse(it).hour }.getOrNull() }
        return if (hour != null && hour == hourAt(zone, at)) Crowd(r.key, NAMES[chain] ?: chain, percent.roundToInt(), null, null, at) else null
    }

    private val NAMES = mapOf("mcfit" to "McFIT", "john reed" to "John Reed", "heimat" to "Heimat", "fitx" to "FitX")

    // --- the usual week

    suspend fun week(ask: LiveAsk, place: Place): PopularTimes? {
        val r = ask.rules
        return ask.reply(ask.url("url", place.location, "NAME" to place.name), WEEK_MS) { body, _ ->
            val items = SourceText.jsonAfter(body, r.text("mark")).at(r.text("items")) as? JsonArray ?: return@reply null
            val mine = SourceMatch.best(place, items.filter { it.text(r.text("name")) != null }) { e ->
                SourceHit(e.text(r.text("name")).orEmpty(), LiveText.point(e, r), e.text(r.text("address")), e.rows(r.text("phones")).mapNotNull { it.text(r.text("phone")) })
            }
            listOf(mine?.let { days(it, r) })
        }?.first()?.let { PopularTimes(it) }
    }

    /** Seven days of 24 shares, as percent of the busiest hour; nothing when a day is short, or when it is busy at more than two hours it is closed. */
    internal fun days(e: JsonElement, r: SourceRules): List<DayBusyness>? {
        val week = WEEKDAYS.map { d -> e.rows(r.text("week") + "." + d).map { it.num() ?: return null } }
        if (week.any { d -> d.size != 24 || d.any { it < 0 } }) return null
        val top = week.maxOf { it.max() }.takeIf { it > 0 } ?: return null
        val open = e.rows(r.text("open")).takeIf { o -> o.size == 7 && o.any { it.rows0().isNotEmpty() } } // from Sunday; all empty = not known
        if (open != null) week.forEachIndexed { i, d ->
            val spans = open[(i + 1) % 7].rows0().map { minutes(it, "from") to minutes(it, "to") }
            val before = open[i].rows0().map { minutes(it, "from") to minutes(it, "to") }.filter { it.second <= it.first } // yesterday's night
            if (d.indices.count { h -> d[h] > 0 && spans.none { (a, b) -> h * 60 + 59 >= a && (b <= a || h * 60 < b) } && before.none { h * 60 < it.second } } > 2) return null
        }
        return week.mapIndexed { i, d -> DayBusyness(i + 1, d.mapIndexed { h, v -> HourBusyness(h, (v / top * 100).roundToInt()) }) }
    }

    private fun JsonElement.rows0(): List<JsonElement> = (this as? JsonArray).orEmpty()
    private fun minutes(e: JsonElement, side: String): Int = ((e.number("$side.hours") ?: 0.0) * 60 + (e.number("$side.minutes") ?: 0.0)).toInt()
}
