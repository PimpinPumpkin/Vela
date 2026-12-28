package app.vela.core.util

import app.vela.core.model.LatLng
import app.vela.core.model.distanceTo

/**
 * The clock a picked Depart at / Arrive by time is read in: the wall clock where the trip starts, as Google's picker
 * shows it, not the phone's. A trip planned from another time zone was asked for at a shifted time. Null = not known,
 * and the phone's clock stands in (right when the trip is where the phone is).
 */
object DepartTimeZone {
    /** A destination's zone stands in for a start no reply has described only this near it. */
    const val DEST_ZONE_MAX_M = 150_000.0

    fun of(origin: LatLng?, destination: LatLng?): PlaceZone? {
        origin ?: return null
        return at(origin) ?: destination?.takeIf { origin.distanceTo(it) <= DEST_ZONE_MAX_M }?.let(::at)
    }

    /** The zone a reply has described near [p], else the one clock of the country that holds it. */
    private fun at(p: LatLng): PlaceZone? = PlaceZones.zoneFor(null, p.lat, p.lng) ?: SingleZoneCountry.zoneFor(p.lat, p.lng)
}
