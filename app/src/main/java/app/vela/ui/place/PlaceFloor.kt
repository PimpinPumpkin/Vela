package app.vela.ui.place

/**
 * The floor a place's address names ("100 Main St, Floor 2, Davis, CA"), so the sheet can show it as its
 * own "Floor 2" row the way Google Maps does and keep the street line clean. The place model has no
 * floor field; an address that carries none yields null and no row.
 */
internal object PlaceFloor {
    /** [address] without its floor part, and the floor label ("2", "G1") that was in it. */
    data class Split(val address: String, val floor: String)

    private val FLOOR = Regex(
        """^(?:(?:floor|level|lvl|fl\.?)\s*#?\s*([A-Za-z]?\d{1,3}[A-Za-z]?)|(\d{1,3})(?:st|nd|rd|th)\s+(?:floor|level|lvl|fl\.?))$""",
        RegexOption.IGNORE_CASE,
    )

    private val COMMA = Regex(""",\s*""")

    fun split(address: String?): Split? {
        if (address.isNullOrBlank()) return null
        val parts = address.split(COMMA)
        if (parts.size < 2) return null
        val at = parts.indexOfFirst { FLOOR.matches(it.trim()) }
        if (at < 0) return null
        val m = FLOOR.matchEntire(parts[at].trim()) ?: return null
        val floor = (m.groupValues[1].ifEmpty { m.groupValues[2] }).uppercase()
        return Split(parts.filterIndexed { i, _ -> i != at }.joinToString(", "), floor)
    }
}
