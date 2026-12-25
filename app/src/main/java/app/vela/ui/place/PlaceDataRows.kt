package app.vela.ui.place

import app.vela.core.model.SpecialHoursRow
import java.time.LocalDate

/**
 * What the place page says about the fields other sources filled (SPEC 5.9): the extra hours lines ("Emergency room: Open
 * 24 hours") and the "From Apple Maps" notes. No Compose here, so the rules are unit tested.
 */
internal object PlaceDataRows {
    /** What [row] says for the day at [dayIndex] (0 = Monday): the one shared text when every day agrees
     *  ("Open 24 hours"), else that day's line without its day name. A full week is read by index; a SHORT list
     *  (a dated holiday set, "Dec 25: Closed") is never indexed: the line dated [today], else the first
     *  upcoming dated line, else the line named for the weekday, else the first. Null when the row carries no text. */
    fun specialText(row: SpecialHoursRow, dayIndex: Int, today: LocalDate = LocalDate.now()): String? {
        row.uniformText?.takeIf { it.isNotBlank() }?.let { return it }
        val line = (if (row.lines.size >= 7) row.lines.getOrNull(dayIndex) else shortLine(row.lines, dayIndex, today))
            ?: row.lines.firstOrNull() ?: return null
        return line.substringAfter(": ", line).trim().ifEmpty { null }
    }

    /** The line of a short list that speaks for [today]; null when the list has nothing to choose by. */
    private fun shortLine(lines: List<String>, dayIndex: Int, today: LocalDate): String? {
        val dated = lines.mapNotNull { l -> lineDate(l, today)?.let { it to l } }
        if (dated.isNotEmpty()) return (dated.firstOrNull { it.first == today } ?: dated.minByOrNull { it.first })?.second
        val day = DAY_PREFIXES.getOrNull(dayIndex) ?: return null
        return lines.firstOrNull { it.trimStart().startsWith(day, ignoreCase = true) }
    }

    /** The next date (today or later) a line like "Dec 25: Closed" or "25 December: Closed" names; null when undated. */
    internal fun lineDate(line: String, today: LocalDate): LocalDate? {
        val label = line.substringBefore(": ", line)
        val m = MONTH_FIRST.find(label)?.let { it.groupValues[1] to it.groupValues[2] }
            ?: DAY_FIRST.find(label)?.let { it.groupValues[2] to it.groupValues[1] } ?: return null
        val month = MONTH_PREFIXES.indexOf(m.first.take(3).lowercase()) + 1
        val day = m.second.toIntOrNull() ?: return null
        if (month == 0) return null
        fun on(year: Int): LocalDate? = runCatching { LocalDate.of(year, month, day) }.getOrNull()
        val here = on(today.year) ?: return null
        return if (here >= today) here else on(today.year + 1) ?: here
    }

    /** One header line per extra hours row: (label, text for today). Rows with no text are dropped. */
    fun specialLines(rows: List<SpecialHoursRow>, dayIndex: Int, today: LocalDate = LocalDate.now()): List<Pair<String, String>> =
        rows.mapNotNull { r ->
            val label = r.label.trim()
            val text = specialText(r, dayIndex, today)
            if (label.isEmpty() || text == null) null else label to text
        }

    /** Whether an extra hours text reads as open, so the header can color "Open 24 hours" green. */
    fun readsOpen(text: String): Boolean = text.trimStart().startsWith("Open", ignoreCase = true)

    /** The sources ("Apple Maps", "Bing") that supplied any of [keys] in [fallbackSources], in key order and
     *  without repeats; empty when every shown field came from Google. */
    fun sourcesFor(fallbackSources: Map<String, String>, keys: List<String>): List<String> =
        keys.mapNotNull { fallbackSources[it]?.takeIf { s -> s.isNotBlank() } }.distinct()

    /** Fields under the hours card ([sourcesFor] keys). */
    val HOURS_KEYS = listOf("hours", "statusText", "specialHours", "closure")

    /** The field behind the rating card. */
    val REVIEW_KEYS = listOf("rating")

    /** The fields of the About block. */
    val ABOUT_KEYS = listOf("editorialSummary", "about")

    /** Fields behind the address, phone and website rows. */
    val CONTACT_KEYS = listOf("address", "phone", "website", "category")

    private val DAY_PREFIXES = listOf("mon", "tue", "wed", "thu", "fri", "sat", "sun")
    private val MONTH_PREFIXES = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")
    private const val MONTH_NAMES = "(Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Oct|Nov|Dec)[a-z]*\\.?"
    private val MONTH_FIRST = Regex("\\b$MONTH_NAMES\\s+(\\d{1,2})\\b", RegexOption.IGNORE_CASE)
    private val DAY_FIRST = Regex("\\b(\\d{1,2})(?:st|nd|rd|th)?\\s+$MONTH_NAMES", RegexOption.IGNORE_CASE)
}
