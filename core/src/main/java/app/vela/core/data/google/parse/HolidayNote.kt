package app.vela.core.data.google.parse

import app.vela.core.data.google.at
import app.vela.core.data.google.int
import app.vela.core.data.google.str
import java.time.LocalDate
import kotlinx.serialization.json.JsonElement

/**
 * Google's warning on a holiday ("Christmas might affect these hours"), read off a result's day of
 * today (calibration path "holidayDay": the date in `[2]`, `[6]` = sentence, holiday name, and 1 when
 * the hours are confirmed for the holiday, 2 when they are not). Only an unconfirmed day warns.
 */
object HolidayNote {
    private const val UNCONFIRMED = 2

    /** The last sentence met and its date: a list of hotels, which have no hours, shows it too. */
    @Volatile private var last: Pair<String, LocalDate>? = null

    fun of(day: JsonElement?): String? {
        val text = day.at(6, 0).str()?.takeIf { day.at(6, 2).int() == UNCONFIRMED && it.isNotBlank() } ?: return null
        runCatching { LocalDate.of(day.at(2, 0).int()!!, day.at(2, 1).int()!!, day.at(2, 2).int()!!) }.getOrNull()?.let { last = text to it }
        return text
    }

    fun today(now: LocalDate = LocalDate.now()): String? = last?.takeIf { it.second == now }?.first

    /** What stands over a result list: a result's own sentence, else the one met earlier today. */
    fun over(notes: List<String?>, now: LocalDate = LocalDate.now()): String? = notes.firstNotNullOfOrNull { it } ?: today(now)
}
