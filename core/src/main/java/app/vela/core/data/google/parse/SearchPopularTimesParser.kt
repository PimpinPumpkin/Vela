package app.vela.core.data.google.parse

import app.vela.core.model.DayBusyness
import app.vela.core.model.HourBusyness
import app.vela.core.model.LiveBusyness
import app.vela.core.model.PopularTimes
import app.vela.core.model.PriceBucket
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull

/**
 * Popular times out of a Google Search result page for one place (`/search?q=<name address>`),
 * which Google does not put in Maps' limited view. The page's inline data carries the whole week
 * as `[[1,[[[6,[27,null,"9am","Usually not too busy",null,"6 a.m."]],...]]],[2,...],...[7,...]]`:
 * day 1 = Monday .. 7 = Sunday, then `[hour, [percent, ...]]` per hour. The current hour of today
 * can carry one more slot, `[percent, "Not too busy"]`: how busy the place is right now.
 */
object SearchPopularTimesParser {
    private val json = Json { ignoreUnknownKeys = true }

    /** Where a week starts: Monday with hours, Monday closed or empty, or a week written Sunday first.
     *  The last one is the drawn chart, for a page without the array. */
    val MARKERS = listOf("[[1,[[[", "[[1,[null,", "[[1,[]", "[[7,[[[", "data-md=\"123\"")

    /** Whether [page] holds a week or a drawn chart ([MARKERS]), without parsing it. */
    fun hasWeek(page: String): Boolean = MARKERS.any { page.contains(it) }

    private val WEEK_START = Regex("""\[\[(?:1,(?:\[\[\[|\[null,\d+\]|\[\]|null)|7,\[\[\[)""")

    private val DOM_LIVE_LABEL = Regex("""Live:\s*</span>\s*([^<]{2,48})<""", RegexOption.IGNORE_CASE)
    private val DOM_HOUR_START = Regex("""data-hour="(\d{1,2})"""")
    private val DOM_HEIGHT = Regex("""style="[^"]*height:\s*([\d.]+)px""")
    private val DOM_LIVE_HEIGHT = Regex("""class="[^"]*c2FRbd[^"]*"[^>]*style="[^"]*height:\s*([\d.]+)px""")

    fun parse(page: String, nowMs: Long = System.currentTimeMillis()): PopularTimes? {
        for (m in WEEK_START.findAll(page)) {
            val i = m.range.first
            val end = matchBracket(page, i) ?: continue
            val arr = runCatching { json.parseToJsonElement(page.substring(i, end + 1)) as? JsonArray }.getOrNull() ?: continue
            week(arr, nowMs)?.let { w ->
                val withLive = if (w.live != null) w else extractDomLive(page, nowMs)?.let { w.copy(live = it) } ?: w
                return withLive.copy(timeSpent = timeSpent(page)).withPrice(page)
            }
        }
        return parseDomFallback(page, nowMs)
    }

    /** The live value from the drawn chart ("Live: Not too busy" and the bar over the usual one), for a
     *  page whose array leaves it out. */
    internal fun extractDomLive(page: String, nowMs: Long = System.currentTimeMillis()): LiveBusyness? {
        val label = DOM_LIVE_LABEL.find(page)?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() && it.length <= 40 } ?: return null
        val starts = DOM_HOUR_START.findAll(page).toList()
        for (i in starts.indices) {
            val m = starts[i]
            val hr = m.groupValues[1].toIntOrNull()?.takeIf { it in 0..23 } ?: continue
            val end = if (i + 1 < starts.size) starts[i + 1].range.first else minOf(page.length, m.range.first + 800)
            val slice = page.substring(m.range.first, minOf(end, m.range.first + 800))
            val livePx = DOM_LIVE_HEIGHT.find(slice)?.groupValues?.get(1)?.toDoubleOrNull()?.takeIf { it > 0.0 } ?: continue
            // The page draws 100 percent as 75 px (50.25px is 67 percent).
            val occ = Math.round(livePx / 0.75).toInt().coerceIn(1, 100)
            return LiveBusyness(hr, occ, label, nowMs)
        }
        return null
    }

    /**
     * For a page that has the drawn bars (`data-md="123"`, `data-hour="N"`, `height:XXpx`) and no week
     * array: the one day it shows, with the live bar. Only that day is returned, because a listed day
     * without hours reads as closed, and nothing when the page does not mark which day it is.
     */
    internal fun parseDomFallback(page: String, nowMs: Long = System.currentTimeMillis()): PopularTimes? {
        val mdIdx = page.indexOf("data-md=\"123\"")
        if (mdIdx < 0) return null
        val block = page.substring(mdIdx, minOf(page.length, mdIdx + 40_000))
        val dayMatch = Regex("""data-day="([1-7])"[^>]*aria-checked="true"|aria-checked="true"[^>]*data-day="([1-7])"""").find(block)
        val activeDow = dayMatch?.let { (it.groupValues[1].ifEmpty { it.groupValues[2] }).toIntOrNull() } ?: return null
        val starts = DOM_HOUR_START.findAll(block).toList()
        val bars = starts.mapIndexedNotNull { i, m ->
            val hr = m.groupValues[1].toIntOrNull()?.takeIf { it in 0..23 } ?: return@mapIndexedNotNull null
            val end = if (i + 1 < starts.size) starts[i + 1].range.first else minOf(block.length, m.range.first + 800)
            val slice = block.substring(m.range.first, minOf(end, m.range.first + 800))
            val px = DOM_HEIGHT.find(slice)?.groupValues?.get(1)?.toDoubleOrNull() ?: return@mapIndexedNotNull null
            val occ = Math.round(px / 0.75).toInt().coerceIn(0, 100)
            HourBusyness(hr, occ)
        }.distinctBy { it.hour }
        if (bars.isEmpty() || bars.all { it.occupancy == 0 }) return null
        val live = extractDomLive(block, nowMs)
        return PopularTimes(listOf(DayBusyness(activeDow, bars)), timeSpent = timeSpent(page), live = live).withPrice(page)
    }

    // "People typically spend 30 min to 2.5 hr here", the range possibly wrapped in bold tags (plain or JSON-escaped as u003c).
    private val SPEND = Regex("""People typically spend ((?:up to )?)(?:<b>|\\u003cb\\u003e)?((?:up to )?[0-9][^<"\\]{2,38}?)(?:</b>|\\u003c/b\\u003e)? here""")

    /** The time-spent range of the place the page is about ("30 min to 2.5 hr"), or null. */
    internal fun timeSpent(page: String): String? = SPEND.find(page)?.let { (it.groupValues[1] + it.groupValues[2]).trim() }?.takeIf { it.isNotEmpty() }
        // The sentence is English, but a region that writes decimals with a comma gives "1,5-3 hours".
        ?.replace(Regex("""(\d),(\d)"""), "$1.$2")

    private fun PopularTimes.withPrice(page: String): PopularTimes {
        val price = price(page) ?: return this
        return copy(priceRange = price.first, priceReports = price.second, priceBuckets = priceBuckets(page))
    }

    // The page's own data row `["$20–60","$20 to $60",559,[["E:USD_20_TO_30",..` (range, spoken range, people who
    // reported it, price buckets), else the "Price per person:" block's text (plain or `\x3c`-escaped markup).
    private val PRICE_ROW = Regex("""\["((?:[^"\\]|\\u[0-9a-fA-F]{4}){2,24})","[^"\\]{2,40}",(\d{1,7}),\[\["E:[A-Z]{3}_""")
    private val PRICE_TEXT = Regex("""Price per person:(?:</span>|\\x3c/span>|\\u003c/span\\u003e)\s*(?:<span>|\\x3cspan>|\\u003cspan\\u003e)?\s*((?:[^<\\"]|\\u[0-9a-fA-F]{4}){2,24}?)\s*(?:<|\\x3c|\\u003c)""")
    private val REPORTED = Regex("""Reported by ([0-9][0-9,]{0,8}) people""")
    private val U_ESC = Regex("""\\u([0-9a-fA-F]{4})""")

    /** The "Price per person" range of the place the page is about ("$20–60") and the number of people who reported it, or null. */
    internal fun price(page: String): Pair<String, Int?>? {
        val row = PRICE_ROW.find(page)
        val text = if (row != null) row.groupValues[1] else PRICE_TEXT.find(page)?.groupValues?.get(1)
        val range = text?.let { t -> U_ESC.replace(t) { it.groupValues[1].toInt(16).toChar().toString() }.trim() }
            ?.takeIf { it.any(Char::isDigit) && it.length <= 24 } ?: return null
        val reports = row?.groupValues?.get(2)?.toIntOrNull()
            ?: REPORTED.find(page)?.groupValues?.get(1)?.replace(",", "")?.toIntOrNull()
        return range to reports
    }

    /** The price histogram that follows the price row, `[["E:USD_20_TO_30","$20–30","$20 to $30",27.2],..]`: the short label as written and the percent of reports. */
    internal fun priceBuckets(page: String): List<PriceBucket> {
        val row = PRICE_ROW.find(page) ?: return emptyList()
        val start = row.range.last - 8 // the row regex ends on `[["E:XXX_` (9 chars); the list opens at its first bracket
        if (start < 0 || page[start] != '[') return emptyList()
        val end = matchBracket(page, start) ?: return emptyList()
        val arr = runCatching { json.parseToJsonElement(page.substring(start, end + 1)) as? JsonArray }.getOrNull() ?: return emptyList()
        return arr.mapNotNull { b ->
            val e = b as? JsonArray ?: return@mapNotNull null
            val label = (e.getOrNull(1) as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.takeIf { it.isNotEmpty() && it.length <= 30 } ?: return@mapNotNull null
            val pct = (e.getOrNull(3) as? JsonPrimitive)?.floatOrNull?.takeIf { it in 0f..100f } ?: return@mapNotNull null
            PriceBucket(label, pct)
        }.take(8)
    }

    private fun week(arr: JsonArray, nowMs: Long): PopularTimes? {
        var live: LiveBusyness? = null
        val days = arr.mapNotNull { d ->
            val day = d as? JsonArray ?: return@mapNotNull null
            val dow = (day.getOrNull(0) as? JsonPrimitive)?.intOrNull?.takeIf { it in 1..7 } ?: return@mapNotNull null
            // [1][0] is the day's hour list (`[1,[[[6,[..]],[7,[..]],..]]]`).
            val hours = ((day.getOrNull(1) as? JsonArray)?.getOrNull(0) as? JsonArray)?.mapNotNull { h ->
                val e = h as? JsonArray ?: return@mapNotNull null
                // Google's day runs 4 am to 3 am: the hours after midnight come as 24..27 and are kept as 0..3, in order after 23.
                val hour = (e.getOrNull(0) as? JsonPrimitive)?.intOrNull?.takeIf { it in 0..27 }?.rem(24) ?: return@mapNotNull null
                val pct = ((e.getOrNull(1) as? JsonArray)?.getOrNull(0) as? JsonPrimitive)?.intOrNull?.takeIf { it in 0..100 } ?: return@mapNotNull null
                // The live bar sits at [1][6] of the current hour.
                if (live == null) {
                    val l = (e.getOrNull(1) as? JsonArray)?.getOrNull(6) as? JsonArray
                    val occ = (l?.getOrNull(0) as? JsonPrimitive)?.intOrNull?.takeIf { it in 0..100 }
                    val label = (l?.getOrNull(1) as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.takeIf { it.isNotEmpty() && it.length <= 40 }
                    if (occ != null && label != null) live = LiveBusyness(hour, occ, label, nowMs)
                }
                val wait = ((e.getOrNull(1) as? JsonArray)?.getOrNull(4) as? JsonPrimitive)?.takeIf { it.isString }?.content
                    ?.trim()?.takeIf { it.isNotEmpty() && it.length <= 40 }
                HourBusyness(hour, pct, wait)
            }.orEmpty()
            DayBusyness(dow, hours)
        }
        // A real week: days numbered 1..7 with hour buckets and at least one busy hour somewhere.
        if (days.size < 7 || days.map { it.dayOfWeek }.toSet().size < 7) return null
        if (days.all { d -> d.hours.all { it.occupancy == 0 } }) return null
        return PopularTimes(days.sortedBy { it.dayOfWeek }, live = live)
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
                ']' -> { depth--; if (depth == 0) return j }
            }
        }
        return null
    }
}
