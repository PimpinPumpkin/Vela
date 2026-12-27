package app.vela.ui.place

import app.vela.core.area.AreaKind
import app.vela.core.area.AreaText
import app.vela.core.model.Place

/**
 * The lines under an area's title when the shown place has not yet got the details reply's own parent line (a restored place, a
 * suggestion row, a reply that carried no address components): the sheet's own focused lookup fills what it can, and when
 * there is still no parent line the country comes from the saved address or the place's label ("Seoul, South Korea" gives
 * "South Korea"), so the line is never blank just because the details have not landed.
 */
internal object AreaHeaderFallback {
    fun lines(place: Place, focused: Place?, kind: AreaKind): List<String> {
        val filled = place.copy(nativeName = place.nativeName ?: focused?.nativeName, parentLine = place.parentLine ?: focused?.parentLine)
        val base = AreaText.headerLines(filled, kind)
        if (kind == AreaKind.OTHER || kind == AreaKind.COUNTRY || kind == AreaKind.CONTINENT) return base
        if (AreaText.parentLine(filled, kind) != null) return base
        val fallback = fallbackParent(place, focused) ?: return base
        return (base + fallback).distinct()
    }

    /** The last part of a saved address or label that is neither the area's own name nor a street or postcode, else null. */
    fun fallbackParent(place: Place, focused: Place?): String? =
        listOf(place.address, focused?.address).firstNotNullOfOrNull { countryPart(it, place.name) }

    internal fun countryPart(line: String?, name: String): String? {
        val parts = line?.split(",")?.map { it.trim() }?.filter { it.isNotEmpty() && !it.equals(name, ignoreCase = true) }.orEmpty()
        val last = parts.lastOrNull() ?: return null
        return last.takeIf { it.length in 2..40 && it.none { c -> c.isDigit() } }
    }
}
