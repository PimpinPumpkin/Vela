package app.vela.core.data

import app.vela.core.config.CalibrationStore
import app.vela.core.model.LatLng
import app.vela.core.model.Place
import app.vela.core.model.distanceTo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * The parts of a large place that Google lists beside a route to it: an airport's terminals with
 * their arrivals and departures, its garages and its waiting lot, a hospital's emergency
 * department, a theme park's parking. They come in the directions reply Vela already asks for, so
 * offering them costs no request. The route to the place itself often ends on its access road
 * ([DestinationPlaces.isEnd]); the route to a part ends at its door.
 */
object PlaceParts {
    /** What the last route's reply listed for the place at [destination]. */
    data class Found(val destination: LatLng, val parts: List<Place>)

    private val _latest = MutableStateFlow<Found?>(null)
    val latest: StateFlow<Found?> = _latest

    /** The most parts offered. The longest list seen has 26 (Los Angeles International Airport). */
    const val MAX_PARTS = 40

    private fun on() = CalibrationStore.latest.tune("placeParts", 1.0) >= 0.5

    /** The reply for the place at [destination] listed [parts]. A reply with none changes nothing. */
    fun found(destination: LatLng, parts: List<Place>) {
        if (parts.isEmpty() || !on()) return
        _latest.value = Found(destination, apart(parts.take(MAX_PARTS)))
    }

    fun clear() { _latest.value = null }

    /**
     * Two parts can share one point: an arrivals hall above a departures hall. A route's
     * destination is known by its point alone ([DestinationPlaces]), so the later one moves
     * [APART_M] north for each part already there. Google is asked by feature id, so its route
     * does not change.
     */
    internal fun apart(parts: List<Place>): List<Place> {
        val out = ArrayList<Place>(parts.size)
        for (p in parts) {
            var at = p.location
            while (out.any { it.location.distanceTo(at) < APART_M - 0.5 }) at = LatLng(at.lat + APART_M / 111_320.0, at.lng)
            out += if (at == p.location) p else p.copy(location = at)
        }
        return out
    }

    private const val APART_M = 3.0

    /**
     * [part] as a destination of its own. Google's address starts with the part's own name and
     * does not name the place it belongs to ("Terminal 1, France"), so the address line gets
     * [whole]'s name in its stead.
     */
    fun asDestination(part: Place, whole: Place): Place {
        val rest = part.address.orEmpty().removePrefix(part.name).trimStart(',', ' ')
        val named = part.name.contains(whole.name, ignoreCase = true) || rest.contains(whole.name, ignoreCase = true)
        return part.copy(address = listOfNotNull(whole.name.takeUnless { named }, rest).filter { it.isNotBlank() }.joinToString(", ").ifBlank { null })
    }
}
