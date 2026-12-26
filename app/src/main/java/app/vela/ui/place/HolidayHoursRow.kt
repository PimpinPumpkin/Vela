package app.vela.ui.place

import app.vela.core.data.google.parse.SearchParser

/**
 * One day of the week in the hours card. Google writes a holiday into that day's text
 * ("Closed · Christmas Day"); here it is split into the [times] and the [holiday]'s name.
 * [confirmed]: the times are the holiday's own, not the regular ones, so they can be trusted. A holiday
 * beside the regular times only means that the hours might differ.
 */
internal data class HolidayHoursRow(val times: String, val holiday: String? = null, val confirmed: Boolean = false) {
    companion object {
        private const val MARK = " · "
        private val BARE_HOUR = Regex(
            "(?<![:.\\d])(\\d{1,2})(?![:.\\d])" +
                "(?=[\\s\u202f\u00a0]?[AaPp]\\.?[Mm](?![A-Za-z])|[\\s\u202f\u00a0]*[\u2013-][\\s\u202f\u00a0]*\\d{1,2}(?::\\d{2})?[\\s\u202f\u00a0]?[AaPp]\\.?[Mm](?![A-Za-z]))",
        )

        fun of(text: String): HolidayHoursRow {
            val at = text.lastIndexOf(MARK)
            if (at < 0) return HolidayHoursRow(text.trim())
            return HolidayHoursRow(text.substring(0, at).trim(), SearchParser.dedupeHolidayLabel(text.substring(at + MARK.length).trim()).ifBlank { null })
        }

        /** The rows of a week, in the order given. */
        fun week(texts: List<String>): List<HolidayHoursRow> {
            val rows = texts.map(::of)
            val regular = rows.filter { it.holiday == null }.map { it.times.lowercase() }.toSet()
            return rows.map { r ->
                if (r.holiday == null) r
                else r.copy(confirmed = r.times.equals("Closed", ignoreCase = true) || (regular.isNotEmpty() && r.times.lowercase() !in regular))
            }
        }

        /** Every clock time with its minutes: "7 AM\u201310 PM" as "7:00 AM\u201310:00 PM", so a column of days lines up. */
        fun withMinutes(times: String): String = BARE_HOUR.replace(times) { it.value + ":00" }
    }
}
