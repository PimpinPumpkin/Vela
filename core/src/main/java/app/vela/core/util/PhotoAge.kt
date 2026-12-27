package app.vela.core.util

import java.time.LocalDate
import java.time.temporal.ChronoUnit

/**
 * A photo's posting date as the parser stores it ("2026-09-12", or "2026-09" when Google sent no
 * day), read back for display: how long ago it was posted, in days under a month,
 * then months, then years, and its year and month. Older cached strings ("May 2026") are not
 * ISO and read as null, so the caller shows them as they are.
 */
object PhotoAge {
    enum class Unit { TODAY, DAYS, MONTHS, YEARS }

    data class Age(val unit: Unit, val count: Int)

    private val ISO = Regex("""^(\d{4})-(\d{2})(?:-(\d{2}))?$""")

    /** Year, month and (when known) day of a stored date, or null for a non-ISO string. */
    fun parts(text: String?): Triple<Int, Int, Int?>? {
        val m = ISO.matchEntire(text?.trim() ?: return null) ?: return null
        val year = m.groupValues[1].toInt()
        val month = m.groupValues[2].toInt().takeIf { it in 1..12 } ?: return null
        val day = m.groupValues[3].toIntOrNull()?.takeIf { it in 1..31 }
        return Triple(year, month, day)
    }

    /** How long before [today] the photo was posted. A month-only date counts from the 15th. */
    fun of(text: String?, today: LocalDate): Age? {
        val (y, mo, d) = parts(text) ?: return null
        val posted = runCatching { LocalDate.of(y, mo, d ?: 15) }.getOrNull() ?: return null
        val days = ChronoUnit.DAYS.between(posted, today)
        return when {
            days <= 0 -> Age(Unit.TODAY, 0)
            days < 31 -> Age(Unit.DAYS, days.toInt())
            else -> {
                val months = ChronoUnit.MONTHS.between(posted, today).toInt().coerceAtLeast(1)
                if (months < 12) Age(Unit.MONTHS, months) else Age(Unit.YEARS, months / 12)
            }
        }
    }
}
