package app.vela.ui.place

import app.vela.core.model.DayBusyness
import java.time.DayOfWeek
import java.time.format.TextStyle
import java.util.Locale

/**
 * What the popular times show in place of a flat row of bars on a day the place is shut (issue
 * #1537): that day's own words from [hours] ("Closed"), which Google sent in the app's language.
 * Null, and the chart stays, for a day with any busyness, for one whose hours carry a digit or an
 * unknown name, and for a place with no hours.
 */
internal fun closedDayText(day: DayBusyness, hours: List<String>, locale: Locale): String? {
    if (day.hours.any { it.occupancy > 0 }) return null
    val dow = DayOfWeek.of(day.dayOfWeek)
    val names = listOf(dow.getDisplayName(TextStyle.FULL, locale), dow.getDisplayName(TextStyle.FULL_STANDALONE, locale))
    val row = hours.firstOrNull { line ->
        val name = line.substringBefore(": ", "").trim()
        name.isNotEmpty() && names.any { it.equals(name, ignoreCase = true) }
    } ?: return null
    // "Closed · Christmas Day": the part after the dot is a holiday's name.
    val text = row.substringAfter(": ").substringBefore(" · ").trim()
    return text.takeIf { it.isNotEmpty() && it.none(Char::isDigit) }
}
