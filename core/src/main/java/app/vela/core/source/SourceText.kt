package app.vela.core.source

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.round

/** Reading a field out of a reply. Everything answers null for "not there", never a guess. */
internal object SourceText {
    private val THOUSANDS = Regex("\\d{1,3}(?:,\\d{3})+")
    private val SCHEMA = Regex("application/ld\\+json[^>]*>(.*?)</script>", RegexOption.DOT_MATCHES_ALL)

    fun json(body: String?): JsonElement? = body?.let { runCatching { Json.parseToJsonElement(it) }.getOrNull() }

    /** The JSON object or array that starts at the first bracket after [mark], or null when it is missing or cut off. */
    fun jsonAfter(body: String, mark: String): JsonElement? {
        val from = body.indexOf(mark).takeIf { mark.isNotEmpty() && it >= 0 } ?: return null
        val start = body.indexOfAny(charArrayOf('{', '['), from + mark.length).takeIf { it >= 0 } ?: return null
        var depth = 0; var quoted = false; var i = start
        while (i < body.length) {
            when (body[i]) {
                '\\' -> if (quoted) i++
                '"' -> quoted = !quoted
                '{', '[' -> if (!quoted) depth++
                '}', ']' -> if (!quoted && --depth == 0) return json(body.substring(start, i + 1))
            }
            i++
        }
        return null
    }

    /** The schema.org entries of a page, one by one; a block that does not parse is skipped. */
    fun schemaBlocks(body: String): List<JsonElement> =
        SCHEMA.findAll(body).mapNotNull { json(it.groupValues[1]) }.flatMap { if (it is JsonArray) it.asSequence() else sequenceOf(it) }.toList()

    /** The value at `a.b.0.c`, or at the first of several such paths (`|`) that has one. */
    fun JsonElement?.at(paths: String): JsonElement? = paths.split('|').firstNotNullOfOrNull { path ->
        path.split('.').fold(this) { e, k ->
            when (e) {
                is JsonObject -> e[k]
                is JsonArray -> k.toIntOrNull()?.let { e.getOrNull(it) }
                else -> null
            }
        }?.takeIf { it !is JsonNull }
    }

    fun JsonElement?.text(path: String): String? = SourceCheck.text(at(path).str())
    /** Also a count written "12,562". */
    fun JsonElement?.number(path: String): Double? = at(path).let { e -> e.num() ?: e.str()?.takeIf { it.matches(THOUSANDS) }?.replace(",", "")?.toDoubleOrNull() }
    fun JsonElement?.rows(path: String): List<JsonElement> = (at(path) as? JsonArray).orEmpty()
}

/** Whether a value can be true at all. What fails here is treated as if the source had not sent it. */
object SourceCheck {
    private const val DAY_MS = 86_400_000L
    private val EPOCH = Regex("^/Date\\((\\d{12,13})")
    private val MONTH = DateTimeFormatter.ofPattern("MMM yyyy", Locale.US)
    private val TAG = Regex("<[^>]{1,200}>")

    /** On a scale of 1 to [best]; a source that says 0 has no rating. */
    fun rating(value: Double?, best: Double?, count: Double?): SourceRating? {
        if (value == null || best == null || best !in 5.0..100.0 || value !in 1.0..best || count == 0.0) return null
        return SourceRating(round(value * 10) / 10, best, whole(count))
    }

    fun whole(n: Double?): Int? = n?.takeIf { it in 1.0..100_000_000.0 && floor(it) == it }?.toInt()

    /** A site's own number for something, as text. */
    fun id(n: Double?): String? = n?.takeIf { it in 1.0..9e15 && floor(it) == it }?.toLong()?.toString()

    /** Two readings of one rating: the one there is, or null when they contradict each other. */
    fun agree(a: SourceRating?, b: SourceRating?): SourceRating? {
        if (a == null || b == null) return a ?: b
        if (abs(a.value / a.best - b.value / b.best) > 0.015) return null
        if (a.count != null && b.count != null && abs(a.count - b.count) > max(2.0, a.count * 0.02)) return null
        return if (a.count != null) a else a.copy(count = b.count)
    }

    /** The day of a time ("2026-10-24T15:54:39.000Z", "2026-12-22 00:00:56", "/Date(1797924351000+0800)/"), not before 2000 and not in the
     *  future (a day's grace for time zones). */
    fun date(s: String?, nowMs: Long): String? {
        val t = s?.let { v ->
            EPOCH.find(v)?.let { Instant.ofEpochMilli(it.groupValues[1].toLong()) }
                ?: runCatching { LocalDate.parse(v.take(10)).atStartOfDay(ZoneOffset.UTC).toInstant() }.getOrNull()
        } ?: return null
        if (t.toEpochMilli() !in 946_684_800_000L..nowMs + DAY_MS) return null
        return t.truncatedTo(ChronoUnit.DAYS).atZone(ZoneOffset.UTC).toLocalDate().toString()
    }

    /** "Oct 2024" as it is, unless it is another wording or a month still to come. */
    fun month(s: String?, nowMs: Long): String? {
        val m = s?.let { runCatching { YearMonth.parse(it, MONTH) }.getOrNull() } ?: return null
        return s.takeIf { m.year >= 2000 && !m.isAfter(YearMonth.from(Instant.ofEpochMilli(nowMs + DAY_MS).atZone(ZoneOffset.UTC))) }
    }

    fun phone(s: String?): String? = s?.trim()?.takeIf { p -> p.length <= 40 && p.count { it.isDigit() } in 5..20 && p.none { it.isLetter() } }

    fun link(s: String?): String? = s?.takeIf { it.startsWith("https://") && it.length < 2_000 && it.none { c -> c.isWhitespace() || c == '"' || c == '<' } }

    /** Plain words: tags taken out, trimmed, at most 6,000 letters; null when nothing is left. */
    fun text(s: String?): String? = s?.let { PlaceMatcher.unescapeEntities(it.replace(TAG, " ")) }?.trim()?.takeIf { it.isNotEmpty() }?.take(6_000)
}

/** Opening hours in the app's form ("Monday: 7 AM–10 PM", Monday first), each kind read in two ways. */
internal object SourceHours {
    private val HALF = Regex("""(?<![\d:])(\d{1,2}(?::\d\d)?)–(\d{1,2}(?::\d\d)?) (AM|PM)""")
    private val DAYS = Regex("""(daily|[A-Z][a-z]{2}(?:[-,][A-Z][a-z]{2})*),? (.+)""")
    private val CLOCK = Regex("([01][0-9]|2[0-4]):?([0-5][0-9])")
    private const val KOREAN_DAYS = "월화수목금토일"
    private const val DAY = 86_400
    private val ROUND_THE_CLOCK = HoursText.range(0, DAY - 60)
    private val SPAN = Regex("""(\d{1,2})[:.](\d\d) ?(am|pm)?\s*[-\u2013]\s*(\d{1,2})[:.](\d\d) ?(am|pm)?""", RegexOption.IGNORE_CASE)

    /** Two readings of one week: the one there is, or null when they contradict each other. */
    fun agree(a: List<String>?, b: List<String>?): List<String> = if (a == null || b == null) a ?: b ?: emptyList() else if (a == b) a else emptyList()

    private fun clean(s: String): String =
        s.replace(Regex("[\\u202F\\u00A0\\u2009]"), " ").replace(Regex(" *[\u2013\u2014] *"), "–").replace(Regex("""(\d{1,2}):00\b"""), "$1").trim()

    /** A week without one open day is "not known" in these sources, not a place that never opens. 0:00 to 23:59 on some days only is how a
     *  directory fills "by appointment": such a week is not known either. */
    private fun week(perDay: List<List<String>>): List<String>? =
        if (perDay.all { it.isEmpty() } || perDay.count { ROUND_THE_CLOCK in it } in 1..6) null else HoursText.lines(perDay)

    /** Google's own lines, "2–9:30 PM" written out as "2 PM–9:30 PM". */
    fun ofGoogleText(lines: List<String>): List<String>? {
        if (lines.size != 7) return null
        return lines.mapIndexed { i, l -> if (l.startsWith(HoursText.DAYS[i] + ": ")) clean(l).replace(HALF, "$1 $3–$2 $3") else return null }
    }

    /** Google's periods: day 0 is Sunday, times "0730", no close = around the clock. */
    fun ofPeriods(periods: List<JsonElement>): List<String>? = with(SourceText) {
        val days = List(7) { ArrayList<Pair<Int, Int>>() }
        for (p in periods) {
            val day = p.number("open.day")?.toInt()?.takeIf { it in 0..6 } ?: return null
            val from = seconds(p.text("open.time")) ?: return null
            val shut = p.text("close.time")
            var to = if (shut == null) DAY else seconds(shut) ?: return null
            if (shut != null && (p.number("close.day")?.toInt() != day || to <= from)) to += DAY
            days[(day + 6) % 7].add(from to to)
        }
        week(days.map { d -> d.sortedBy { it.first }.map { HoursText.range(it.first, it.second) } })
    }

    private fun seconds(hhmm: String?): Int? = CLOCK.matchEntire(hhmm.orEmpty())?.let { it.groupValues[1].toInt() * 3_600 + it.groupValues[2].toInt() * 60 }

    /** schema.org openingHoursSpecification; a day it does not name is closed, a day or time it words otherwise makes the week unknown. */
    fun ofSchema(specs: List<JsonElement>): List<String>? = with(SourceText) {
        val days = List(7) { ArrayList<Pair<Int, Int>>() }
        for (s in specs) {
            val from = seconds(s.text("opens")) ?: return null
            val to = seconds(s.text("closes")) ?: return null
            for (d in s.rows("dayOfWeek").ifEmpty { listOfNotNull(s.at("dayOfWeek")) }) {
                val day = HoursText.DAYS.indexOf(d.str().orEmpty().substringAfterLast('/')).takeIf { it >= 0 } ?: return null
                days[day].add(from to if (to <= from) to + DAY else to)
            }
        }
        week(days.map { d -> d.distinct().sortedBy { it.first }.map { HoursText.range(it.first, it.second) } })
    }

    /** A page's own table, a day's word and its times a row ("Montag" to "08:30 – 13:00 15:00 – 18:30", "Mo" to "9:00am-6:00pm"); [days] are the
     *  words' beginnings from Monday. A day without a row or without times is closed, a day it words otherwise makes the week unknown. */
    fun ofTable(rows: List<Pair<String, String>>, days: List<String>): List<String>? {
        val out = List(7) { ArrayList<Pair<Int, Int>>() }
        for ((word, times) in rows) {
            val day = days.indexOfFirst { word.trim().startsWith(it, ignoreCase = true) }.takeIf { it in 0..6 } ?: return null
            for (m in SPAN.findAll(times.replace("&nbsp;", " ").replace("&ndash;", "\u2013").replace('\u00a0', ' '))) {
                val v = m.groupValues
                val from = seconds(v[1], v[2], v[3]) ?: return null; val to = seconds(v[4], v[5], v[6]) ?: return null
                out[day].add(from to if (to <= from) to + DAY else to)
            }
        }
        return week(out.map { d -> d.distinct().sortedBy { it.first }.map { HoursText.range(it.first, it.second) } })
    }

    private fun seconds(hour: String, minute: String, half: String): Int? {
        val h = hour.toInt(); val m = minute.toInt()
        if (m > 59 || (if (half.isEmpty()) h > 24 else h !in 1..12)) return null
        return (if (half.isEmpty()) h else h % 12 + if (half.equals("pm", ignoreCase = true)) 12 else 0) * 3_600 + m * 60
    }

    /** local.ch's week: days by their English names, spans with an hour and a minute; a day it leaves out is closed, a span of another kind
     *  ("by appointment") makes this reading unknown. */
    fun ofClockWeek(days: List<JsonElement>, r: SourceRules): List<String>? = with(SourceText) {
        if (days.size !in 1..7) return null
        val out = List(7) { ArrayList<Pair<Int, Int>>() }
        for (d in days) {
            val day = HoursText.DAYS.indexOfFirst { it.equals(d.text(r.text("day")), ignoreCase = true) }.takeIf { it >= 0 } ?: return null
            for (s in d.rows(r.text("spans"))) {
                if (s.text(r.text("spanKind")) != r.text("spanOpen")) return null
                val (h, m, toH, toM) = r.list("clock").map { s.number(it)?.toInt()?.takeIf { n -> n in 0..59 } ?: return null }
                val from = h * 3_600 + m * 60; val to = toH * 3_600 + toM * 60
                out[day].add(from to if (to <= from) to + DAY else to)
            }
        }
        week(out.map { d -> d.sortedBy { it.first }.map { HoursText.range(it.first, it.second) } })
    }

    /** Kakao's seven days from today: "수(12/23)" with "10:30 ~ 21:00", or with the word that it is closed. */
    fun ofKoreanWeek(days: List<JsonElement>, day: String, time: String, closed: String): List<String>? = with(SourceText) {
        val out = arrayOfNulls<List<String>>(7)
        for (d in days) {
            val i = KOREAN_DAYS.indexOf(d.text(day)?.firstOrNull() ?: return null).takeIf { it >= 0 } ?: return null
            val clock = d.text(time)?.split(" ~ ")?.map { seconds(it) ?: return null }
            out[i] = if (clock == null) { if (d.text(closed) == null) return null else emptyList() }
            else if (clock.size != 2) return null else listOf(HoursText.range(clock[0], if (clock[1] <= clock[0]) clock[1] + DAY else clock[1]))
        }
        return if (out.any { it == null }) null else week(out.map { it.orEmpty() })
    }

    /** Yandex's week: seven days from Sunday, each null or a list of from/to. */
    fun ofYandexWeek(fromSunday: List<JsonElement>): List<String>? = with(SourceText) {
        if (fromSunday.size != 7) return null
        val sunday = fromSunday.map { d ->
            if (d !is JsonArray && d !is JsonNull) return null
            (d as? JsonArray).orEmpty().map { r ->
                val (h, m, toH, toM) = listOf("from.hours", "from.minutes", "to.hours", "to.minutes").map { r.number(it)?.toInt()?.takeIf { n -> n in 0..59 } ?: return null }
                val from = h * 3_600 + m * 60; val to = toH * 3_600 + toM * 60
                HoursText.range(from, if (to <= from) to + DAY else to)
            }
        }
        week(sunday.drop(1) + sunday.take(1))
    }

    /** Yandex's line, "Mon-Thu 8:00 AM–11:00 PM; Sat 24 hours". Any other wording is not read. */
    fun ofYandexText(line: String?): List<String>? {
        val out = List(7) { ArrayList<String>() }
        val short = HoursText.DAYS.map { it.take(3) }
        for (part in clean(line ?: return null).split(';')) {
            val (days, time) = DAYS.matchEntire(part.trim())?.destructured ?: return null
            val hit = if (days == "daily") (0..6).toList() else days.split(',').flatMap { r ->
                val a = short.indexOf(r.take(3)); val b = short.indexOf(r.takeLast(3))
                if (a < 0 || b < 0) return null
                (a..(if (b < a) b + 7 else b)).map { it % 7 }
            }
            hit.forEach { out[it].add(if (time == "24 hours") HoursText.ALL_DAY else time) }
        }
        return week(out)
    }
}
