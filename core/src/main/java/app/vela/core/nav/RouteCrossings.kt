package app.vela.core.nav

import app.vela.core.model.LatLng
import app.vela.core.safety.SafetyCountryOutlines
import app.vela.core.util.PlaceZone
import app.vela.core.util.PlaceZones
import app.vela.core.util.SingleZoneCountry

/**
 * What the phone can say itself about the borders on a drive (SPEC 4.9b): the countries it passes through, and a destination
 * on another clock. For a route that came without Google's own remarks.
 */
object RouteCrossings {
    class Found(val through: List<String>, val otherClock: Boolean)

    /** At most this many points of the line are looked up. */
    private const val MAX_SAMPLES = 1200

    fun of(line: List<LatLng>, nowSec: Long = System.currentTimeMillis() / 1000L): Found =
        if (line.size < 2) Found(emptyList(), false) else Found(countriesThrough(line), clockDiffers(zoneAt(line.first()), zoneAt(line.last()), nowSec))

    /**
     * The countries, as ISO codes, that the line passes through and neither starts nor ends in, in travel order: a drive from
     * one country into the next names none.
     */
    fun countriesThrough(
        line: List<LatLng>, isoAt: (Double, Double) -> String? = { lat, lng -> SafetyCountryOutlines.isoAt(lat, lng) },
    ): List<String> {
        if (line.size < 2) return emptyList()
        val step = maxOf(1, line.size / MAX_SAMPLES)
        val isos = ArrayList<String>()
        for (p in line.indices.step(step).map { line[it] } + line.last()) isoAt(p.lat, p.lng)?.let { if (isos.lastOrNull() != it) isos.add(it) }
        if (isos.size < 3) return emptyList()
        return isos.filter { it != isos.first() && it != isos.last() }.distinct()
    }

    /** The zone at [p] as far as it is known for sure: a place described near by, or a country with one clock. */
    fun zoneAt(p: LatLng): PlaceZone? = PlaceZones.zoneFor(null, p.lat, p.lng, PlaceZones.SURE_M) ?: SingleZoneCountry.zoneFor(p.lat, p.lng)

    /** Whether the clock at the end reads differently from the one at the start at [nowSec]. False when either is unknown: the
     *  phone's own zone does not stand in for the start's, since the phone can be set to a third one. */
    fun clockDiffers(start: PlaceZone?, end: PlaceZone?, nowSec: Long): Boolean =
        start != null && end != null && start.offsetSec(nowSec) != end.offsetSec(nowSec)
}
