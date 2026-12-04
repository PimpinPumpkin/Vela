package app.vela.ui.place

import app.vela.core.model.Department

/** The "Kitchen: Open · Closes 8:30 p.m." lines under the main status on the hours card. Google ships these extra hour
 *  sets in the same list as the in-store departments, each with its own ready status line, so no status is computed here. */
internal object SecondaryHoursLines {
    /** Most lines the card shows. */
    const val MAX_LINES = 3

    /** The labels Google uses for its secondary hour sets; a pharmacy or fuel desk is a department, not a line here. */
    private val LABELS = setOf(
        "kitchen", "delivery", "takeout", "pickup", "drive through", "drive-through", "happy hours", "brunch",
        "breakfast", "lunch", "dinner", "senior hours", "access", "online service hours",
    )

    private val WEEKDAY_TAIL = Regex("\\b(Mon|Tue|Wed|Thu|Fri|Sat|Sun)\\w*\\.?$")

    /** The sets worth a line today, in Google's order: a known label with a status, minus a set that is closed until a later day. */
    fun forCard(departments: List<Department>): List<Department> =
        departments.filter { d ->
            val s = d.statusText?.trim().orEmpty()
            d.name.trim().lowercase() in LABELS && s.isNotEmpty() &&
                !(s.startsWith("Closed", ignoreCase = true) && WEEKDAY_TAIL.containsMatchIn(s))
        }.take(MAX_LINES)
}
