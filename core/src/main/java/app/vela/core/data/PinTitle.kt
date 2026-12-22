package app.vela.core.data

import app.vela.core.model.LatLng
import java.util.Locale

/** What a dropped pin's sheet is titled with, and which address lines name a house. */
object PinTitle {
    /** "123", "42B", and the joined forms "120-124", "12/3" and "1-chōme-9-1". Not "128th". */
    private val HOUSE_NUMBER = Regex("^\\d+[A-Za-z]?([-/].+)?$")

    /** A number behind one of these words is a road's, not a house's ("Highway 99", "Calle 14"). */
    private val NUMBERED_ROADS = setOf(
        "highway", "hwy", "route", "rt", "rte", "road", "rd", "interstate", "sr", "us", "state", "county",
        "calle", "carrera", "avenida", "avenue", "ave", "street", "st", "ruta", "autopista", "km", "exit", "no", "#",
    )

    /** True when [street] has a house number: in front ("123 Main St", "42B 1st St"), or behind the name as most of
     *  Europe and Latin America write it ("Unter den Linden 77"). A numbered street ("128th St") has none. */
    fun hasHouseNumber(street: String): Boolean {
        val words = street.trim().split(' ').filter { it.isNotEmpty() }
        if (words.size < 2) return false
        return HOUSE_NUMBER.matches(words.first()) || numberBehind(street)
    }

    /** True when the house number stands behind the street's name. */
    fun numberBehind(street: String): Boolean {
        val words = street.trim().split(' ').filter { it.isNotEmpty() }
        return words.size > 1 && !HOUSE_NUMBER.matches(words.first()) && HOUSE_NUMBER.matches(words.last()) &&
            words[words.size - 2].lowercase().trimEnd('.') !in NUMBERED_ROADS
    }

    /** Coordinates in degrees, minutes and seconds, one axis per line. */
    fun formatDms(at: LatLng): String = axis(at.lat, "N", "S") + "\n" + axis(at.lng, "E", "W")

    private fun axis(value: Double, positive: String, negative: String): String {
        // Counted in tenths of a second, so 59.96 seconds carries into the minutes.
        val tenths = Math.round(kotlin.math.abs(value) * 36_000.0)
        val seconds = (tenths % 600) / 10.0
        return "%d\u00b0%02d'%04.1f\"%s".format(Locale.US, tenths / 36_000, (tenths / 600) % 60, seconds, if (value >= 0.0) positive else negative)
    }
}
