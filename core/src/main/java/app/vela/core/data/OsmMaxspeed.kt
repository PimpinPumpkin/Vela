package app.vela.core.data

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.Month
import java.time.MonthDay
import kotlin.text.RegexOption.IGNORE_CASE

/** Parses posted speeds from the hosted tiles and timed limits from both tiles and OBF files. */
object OsmMaxspeed {
    private const val MPH_TO_KMH = 1.609344
    // A list such as "50; 30" uses its first value.
    private val NUM = Regex("""(\d+(?:\.\d+)?)\s*(mph|km/?h|kph)?""")

    /** A posted speed in 1..200 km/h, or null for values such as `none` and `DE:urban`. */
    fun parseKmh(raw: String?): Double? {
        val s = raw?.trim()?.lowercase() ?: return null
        if (s == "walk") return 7.0 // OSM's living-street "walking pace" convention
        val m = NUM.matchAt(s, 0) ?: return null
        val num = m.groupValues[1].toDoubleOrNull() ?: return null
        val kmh = if (m.groupValues[2] == "mph") num * MPH_TO_KMH else num
        return kmh.takeIf { it in 1.0..200.0 }
    }

    /** Pick the best posted value from a maxspeed feature's tags, preferring the plain `maxspeed`, then a
     *  directional one (we don't yet know travel direction on the overlay, so forward wins as the common
     *  carriageway sense). Returns km/h or null. */
    fun fromTags(maxspeed: String?, forward: String? = null, backward: String? = null): Double? =
        parseKmh(maxspeed) ?: parseKmh(forward) ?: parseKmh(backward)

    /** [fromTags] with a `maxspeed:conditional` applied at local time [at]: the conditional value
     *  when one of its time rules holds, else the plain limit. A road with only a conditional limit
     *  and no rule in force has no known limit. */
    fun fromTags(maxspeed: String?, forward: String?, backward: String?, conditional: String?, at: LocalDateTime): Double? =
        conditionalKmh(conditional, at) ?: fromTags(maxspeed, forward, backward)

    /** The last matching timed limit in km/h at local time [at], or null. */
    fun conditionalKmh(raw: String?, at: LocalDateTime): Double? {
        if (raw.isNullOrBlank()) return null
        var result: Double? = null
        for (rule in splitRules(raw)) {
            if ('"' in rule) continue
            val atSign = rule.indexOf('@')
            if (atSign < 0) continue
            val kmh = parseKmh(rule.substring(0, atSign)) ?: continue
            val condition = rule.substring(atSign + 1).trim().removeSurrounding("(", ")")
            if (condition.split(AND).all { scheduleHolds(it, at) }) result = kmh
        }
        return result
    }

    private val RULE_HEADER = Regex("""[^;@()"]+@""")
    private val AND = Regex("""\s+AND\s+""", IGNORE_CASE)
    private const val MINUTES_PER_DAY = 24 * 60
    private const val WEEKDAY = "Mo|Tu|We|Th|Fr|Sa|Su"
    private const val DAY = """(?:(?:$WEEKDAY)(?:\s*-\s*(?:$WEEKDAY))?|PH|SH)\b"""
    private const val DAY_LIST = """$DAY(?:\s*,\s*$DAY)*"""
    private const val DATE = """(?:Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Oct|Nov|Dec)\b(?:\s+\d{1,2}(?!\d|:\d))?"""
    private const val DATE_RANGE = """$DATE(?:\s*-\s*$DATE)?"""
    private const val TIME = """\d{1,2}:\d{2}"""
    private const val TIME_RANGE = """$TIME\s*-\s*$TIME"""
    private const val TIME_LIST = """$TIME_RANGE(?:\s*,\s*$TIME_RANGE)*"""

    // A comma before another day after hours or "off" starts a new part.
    private val NEXT_PART = Regex(""";|(?<=\d|off)\s*,(?=\s*(?:$WEEKDAY|PH|SH)\b)""", IGNORE_CASE)
    private val SCHEDULE = Regex(
        """(?:(?<dates>$DATE_RANGE)\s*:?\s*)?(?:(?<days>$DAY_LIST)\s*:?\s*)?(?<hours>$TIME_LIST)?""" +
            """(?:\s*,\s*(?<trailingDates>$DATE_RANGE))?(?:(?:\s+|^)(?<off>off))?""",
        IGNORE_CASE,
    )
    private val HOLIDAY_ONLY = Regex(
        """(?:PH|SH)(?:\s*[+-]\s*\d+\s+days?|\s+$DAY_LIST)(?:\s+$TIME_LIST)?(?:\s+off)?""",
        IGNORE_CASE,
    )
    private val DATES = Regex("""($DATE)(?:\s*-\s*($DATE))?""", IGNORE_CASE)
    private val DAY_RANGE = Regex("""($WEEKDAY)(?:\s*-\s*($WEEKDAY))?""", IGNORE_CASE)
    private val RANGE = Regex("""(\d{1,2}):(\d{2})\s*-\s*(\d{1,2}):(\d{2})""")
    private val DAYS = listOf("mo", "tu", "we", "th", "fr", "sa", "su")
    private val MONTHS = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")

    // Unparenthesized schedules can also contain semicolons ("Mo-Fr 08:00-16:00; PH off").
    private fun splitRules(raw: String): List<String> {
        val rules = mutableListOf<String>()
        var start = 0
        var depth = 0
        var quoted = false
        var escaped = false
        for ((i, char) in raw.withIndex()) {
            when {
                escaped -> escaped = false
                quoted && char == '\\' -> escaped = true
                char == '"' -> quoted = !quoted
                quoted -> continue
                char == '(' -> depth++
                char == ')' -> depth--
                char == ';' && depth <= 0 -> {
                    val rule = raw.substring(start, i).trimEnd()
                    if (rule.endsWith(')') || RULE_HEADER.matchAt(raw, i + 1) != null) {
                        rules += rule
                        start = i + 1
                        depth = 0
                    }
                }
            }
        }
        rules += raw.substring(start)
        return rules
    }

    // A later matching part can close the schedule. Skip holiday offsets and qualifiers.
    private fun scheduleHolds(condition: String, at: LocalDateTime): Boolean {
        var holds = false
        for (raw in condition.split(NEXT_PART)) {
            val part = raw.trim()
            if (part.isEmpty() || HOLIDAY_ONLY.matches(part)) continue
            val groups = (SCHEDULE.matchEntire(part) ?: return false).groups
            val dates = groups["dates"]?.value
            val trailingDates = groups["trailingDates"]?.value
            val days = groups["days"]?.value
            val hours = groups["hours"]?.value
            val off = groups["off"] != null
            if (dates != null && trailingDates != null) return false
            if (dates == null && trailingDates == null && days == null && hours == null && !off) return false
            val range = (dates ?: trailingDates)?.let { dateRange(it) ?: return false }
            val matches = inHours(hours, at) { day ->
                (range == null || inSeason(range, MonthDay.from(day))) &&
                    (days == null || inDays(days, day))
            } ?: return false
            if (matches) holds = !off
        }
        return holds
    }

    private fun dateRange(dates: String): Pair<MonthDay, MonthDay>? {
        val (first, last) = (DATES.matchEntire(dates) ?: return null).destructured
        val start = monthDay(first, endOfMonth = false) ?: return null
        val end = monthDay(last.ifEmpty { first }, endOfMonth = true) ?: return null
        return start to end
    }

    private fun monthDay(value: String, endOfMonth: Boolean): MonthDay? {
        val month = Month.of(MONTHS.indexOf(value.take(3).lowercase()) + 1)
        val day = value.drop(3).trim().toIntOrNull() ?: if (endOfMonth) month.maxLength() else 1
        return if (day in 1..month.maxLength()) MonthDay.of(month, day) else null
    }

    private fun inSeason(range: Pair<MonthDay, MonthDay>, day: MonthDay): Boolean {
        val (from, to) = range
        return if (from <= to) day in from..to else day >= from || day <= to
    }

    private fun inDays(list: String, date: LocalDate): Boolean {
        val day = date.dayOfWeek.value - 1
        return DAY_RANGE.findAll(list).any { match ->
            val (first, last) = match.destructured
            val from = DAYS.indexOf(first.lowercase())
            val to = if (last.isEmpty()) from else DAYS.indexOf(last.lowercase())
            if (from <= to) day in from..to else day >= from || day <= to
        }
    }

    // After midnight, check the date and weekday on which the range started.
    private fun inHours(ranges: String?, at: LocalDateTime, onDay: (LocalDate) -> Boolean): Boolean? {
        val today = at.toLocalDate()
        if (ranges == null) return onDay(today)
        val minute = at.hour * 60 + at.minute
        var holds = false
        for (range in RANGE.findAll(ranges)) {
            val startMinute = range.groupValues[2].toInt()
            val endMinute = range.groupValues[4].toInt()
            val start = range.groupValues[1].toInt() * 60 + startMinute
            val end = range.groupValues[3].toInt() * 60 + endMinute
            if (startMinute >= 60 || endMinute >= 60 ||
                start > MINUTES_PER_DAY || end > 2 * MINUTES_PER_DAY
            ) return null
            val endFromStartDay = if (end < start) end + MINUTES_PER_DAY else end
            if (minute in start until endFromStartDay && onDay(today) ||
                minute + MINUTES_PER_DAY in start until endFromStartDay && onDay(today.minusDays(1))
            ) holds = true
        }
        return holds
    }
}
