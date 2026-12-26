package app.vela.core.data.google.parse

import app.vela.core.model.DayBusyness
import app.vela.core.model.HourBusyness
import app.vela.core.model.PopularTimes
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/**
 * Popular times out of a Google Search result page for one place (`/search?q=<name address>`),
 * which Google does not put in Maps' limited view. The page's inline data carries the whole week
 * as `[[1,[[[6,[27,null,"9am","Usually not too busy",null,"6 a.m."]],...]]],[2,...],...[7,...]]`:
 * day 1 = Monday .. 7 = Sunday, then `[hour, [percent, ...]]` per hour.
 */
object SearchPopularTimesParser {
    private val json = Json { ignoreUnknownKeys = true }

    // The week opens with Monday's hour list, or with `[1,[null,1]]` for a place closed on Monday.
    /** Where a week starts: Monday with hours, or Monday closed and Tuesday with hours. */
    val MARKERS = listOf("[[1,[[[", "[[1,[null,1]],[2,[[[")

    /** Whether [page] holds a week's start ([MARKERS]), without parsing it. */
    fun hasWeek(page: String): Boolean = MARKERS.any { page.contains(it) }

    fun parse(page: String): PopularTimes? {
        for (marker in MARKERS) {
            var from = 0
            while (true) {
                val i = page.indexOf(marker, from).takeIf { it >= 0 } ?: break
                from = i + marker.length
                val end = matchBracket(page, i) ?: continue
                val arr = runCatching { json.parseToJsonElement(page.substring(i, end + 1)) as? JsonArray }.getOrNull() ?: continue
                week(arr)?.let { return it }
            }
        }
        return null
    }

    private fun week(arr: JsonArray): PopularTimes? {
        val days = arr.mapNotNull { d ->
            val day = d as? JsonArray ?: return@mapNotNull null
            val dow = (day.getOrNull(0) as? JsonPrimitive)?.intOrNull?.takeIf { it in 1..7 } ?: return@mapNotNull null
            // `[1][0]` is the day's hour list (`[1,[[[6,[..]],[7,[..]],..]]]`).
            val hours = ((day.getOrNull(1) as? JsonArray)?.getOrNull(0) as? JsonArray)?.mapNotNull { h ->
                val e = h as? JsonArray ?: return@mapNotNull null
                // Google's day runs 4 am to 3 am: hours after midnight arrive as 24..27 and map to 0..3.
                val hour = (e.getOrNull(0) as? JsonPrimitive)?.intOrNull?.takeIf { it in 0..27 }?.rem(24) ?: return@mapNotNull null
                val pct = ((e.getOrNull(1) as? JsonArray)?.getOrNull(0) as? JsonPrimitive)?.intOrNull?.takeIf { it in 0..100 } ?: return@mapNotNull null
                HourBusyness(hour, pct)
            }.orEmpty()
            DayBusyness(dow, hours)
        }
        // A real week: days numbered 1..7 with hour buckets and at least one busy hour somewhere.
        if (days.size < 7 || days.map { it.dayOfWeek }.toSet().size < 7) return null
        if (days.all { d -> d.hours.all { it.occupancy == 0 } }) return null
        return PopularTimes(days.sortedBy { it.dayOfWeek })
    }

    /** Index of the bracket closing the one at [start], skipping JSON strings. */
    internal fun matchBracket(s: String, start: Int): Int? {
        var depth = 0
        var inStr = false
        var esc = false
        for (j in start until s.length) {
            val c = s[j]
            if (inStr) {
                when {
                    esc -> esc = false
                    c == '\\' -> esc = true
                    c == '"' -> inStr = false
                }
            } else when (c) {
                '"' -> inStr = true
                '[' -> depth++
                ']' -> {
                    depth--
                    if (depth == 0) return j
                }
            }
        }
        return null
    }
}
