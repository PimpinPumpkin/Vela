package app.vela.ui.place

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * The clock window of a transit option A trip inside one day reads "9:25 a.m. - 10:37 p.m.";
 * a trip that leaves on another day than [today] or arrives on another day than it leaves puts the weekday after each
 * end: "9:25 a.m. (Fri) - 10:37 p.m. (Sun)". The ends are read in their own zones by the caller; [today] is the
 * current date in the departure zone (null: no day is "today", so only a trip over midnight shows weekdays).
 */
internal fun transitRange(dep: LocalDateTime, arr: LocalDateTime, today: LocalDate?, clock: DateTimeFormatter, locale: Locale = Locale.getDefault()): String {
    val showDays = dep.toLocalDate() != arr.toLocalDate() || (today != null && dep.toLocalDate() != today)
    val day = DateTimeFormatter.ofPattern("EEE", locale)
    fun end(t: LocalDateTime) = t.format(clock) + if (showDays) " (" + t.format(day) + ")" else ""
    return end(dep) + " \u2013 " + end(arr)
}

/** A feed epoch as a local date and time in [zone] (the device's zone when none is known). */
internal fun epochLocal(epochSec: Long, zone: app.vela.core.util.PlaceZone?): LocalDateTime =
    zone?.localDateTime(epochSec * 1000L)
        ?: java.time.Instant.ofEpochSecond(epochSec).atZone(java.time.ZoneId.systemDefault()).toLocalDateTime()

/** A mode tab's time for a trip of days: "2 days 12 hr" and "75 h" read "3 days", so four tabs fit on one line. Anything
 *  under two days, and any other language's text, stays as it is. */
internal fun tabEta(text: String): String {
    val t = text.replace('\u00A0', ' ').replace('\u202F', ' ')
    val hours = Regex("""^(\d+) d(?:ays?)?(?: (\d+) h(?:rs?)?)?$""").matchEntire(t)?.let { m -> m.groupValues[1].toInt() * 24 + (m.groupValues[2].toIntOrNull() ?: 0) }
        ?: Regex("""^(\d+) h(?:rs?)?(?: \d+ mins?)?$""").matchEntire(t)?.groupValues?.get(1)?.toInt()
    return if (hours == null || hours < 48) text else "${kotlin.math.floor(hours / 24.0 + 0.5).toInt()} days"
}
