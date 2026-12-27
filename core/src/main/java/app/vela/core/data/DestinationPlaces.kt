package app.vela.core.data

import app.vela.core.config.CalibrationStore
import app.vela.core.model.LatLng
import app.vela.core.model.distanceTo

/**
 * The Google place a route's destination point stands for, when it is one. Google's own page asks
 * for a place by its text and feature id, and the route then ends at the place's own entrance point.
 * Asked for the bare point, it ends on the road nearest the pin, which for a large store can be the
 * road behind the building. Kept by point, so a reroute or a recheck to the same point (NavSession
 * holds only the point) asks for the place too.
 */
object DestinationPlaces {
    data class Ref(val text: String, val featureId: String)

    /** A point within this of a remembered one is that place. */
    private const val SAME_POINT_M = 2.0
    private const val MAX_KEPT = 16

    private val refs = ArrayList<Pair<LatLng, Ref>>()

    @Synchronized fun remember(at: LatLng, text: String, featureId: String) {
        if (text.isBlank() || featureId.isBlank()) return
        refs.removeAll { it.first.distanceTo(at) <= SAME_POINT_M }
        refs += at to Ref(text, featureId)
        while (refs.size > MAX_KEPT) refs.removeAt(0)
    }

    @Synchronized fun at(p: LatLng): Ref? = refs.lastOrNull { it.first.distanceTo(p) <= SAME_POINT_M }?.second

    /** The place a route to [at] stands for, asked for by its [name] and [address] as Google's
     *  page asks, when it has a [featureId]. The phone's chooser and the car's route preview
     *  both remember it this way, so the two end a trip at the same entrance. */
    fun rememberPlace(at: LatLng, name: String?, address: String?, featureId: String?) {
        val fid = featureId?.takeIf { it.isNotBlank() } ?: return
        remember(at, listOfNotNull(name, address).filter { it.isNotBlank() }.joinToString(", "), fid)
    }

    @Synchronized fun clear() { refs.clear(); drive = null }

    /** Without the rule ([endOn]), Google's end this far from the pin or less is the place's entrance. */
    const val END_MAX_M = 400.0

    private fun endOn() = CalibrationStore.latest.tune("placeEnd", 1.0) >= 0.5
    private fun endMaxM() = CalibrationStore.latest.tune("placeEndMaxM", 5_000.0).coerceIn(500.0, 30_000.0)

    /**
     * Whether [end], the last point of Google's line, is where a trip to the place at
     * [destination] ends. Google drives a place asked for as a place to its entrance, and a large
     * one's is far from its pin: the route to San Francisco's airport ends on its access road,
     * 1,573 m from the pin. False for a destination that was not asked for as a place.
     */
    fun isEnd(end: LatLng?, destination: LatLng): Boolean =
        end != null && at(destination) != null && end.distanceTo(destination) <= if (endOn()) endMaxM() else END_MAX_M

    /**
     * Where an open-router route that follows Google's [line] to [destination] must end: Google's
     * own last point when that is the place's entrance ([isEnd]), else [destination]. The snap
     * that names Google's course ran its last leg to the pin, so a route Google ended at the front
     * of a large store ended on the road behind it.
     */
    fun routeEnd(line: List<LatLng>?, destination: LatLng): LatLng = line?.lastOrNull()?.takeIf { isEnd(it, destination) } ?: destination

    /** Whether a route ending at [last], built along Google's [line], reaches [destination]: within
     *  [withinM] of it, or of where Google's line ends at the place ([isEnd]). */
    fun reaches(last: LatLng?, line: List<LatLng>?, destination: LatLng, withinM: Double): Boolean = last != null &&
        (last.distanceTo(destination) <= withinM || endOn() && line?.lastOrNull()?.let { isEnd(it, destination) && last.distanceTo(it) <= withinM } == true)

    /** The place being driven to and where Google's route to it ends, while a drive is on. */
    private var drive: Pair<LatLng, LatLng>? = null

    /** The drive to [destination] runs on Google's line, which ends at [end]. */
    @Synchronized fun driveEndsAt(destination: LatLng, end: LatLng?) { if (isEnd(end, destination)) drive = destination to end!! }

    /** The drive is over, or goes somewhere else. */
    @Synchronized fun driveOver() { drive = null }

    /** Where Google's route to [destination] ends on the drive under way, or null. The open router and
     *  the phone's are asked for this point too, so a route of theirs that stands in for Google's
     *  goes to the same door. */
    @Synchronized fun driveEnd(destination: LatLng): LatLng? =
        drive?.takeIf { endOn() && it.first.distanceTo(destination) <= SAME_POINT_M }?.second
}
