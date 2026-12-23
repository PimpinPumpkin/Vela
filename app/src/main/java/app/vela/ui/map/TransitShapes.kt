package app.vela.ui.map

import androidx.compose.runtime.mutableIntStateOf
import app.vela.core.model.LatLng
import app.vela.core.model.TransitItinerary
import app.vela.core.model.TransitMode
import app.vela.core.model.TransitStep
import app.vela.core.model.distanceTo
import java.util.IdentityHashMap
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

/**
 * Real paths for the legs of the transit trips on the map, looked up after they are on screen
 * (issue #677). Google's itineraries carry stops and no track, so the map joined the stops with
 * straight lines that fly over rivers and blocks; the view model asks for each leg's own path and
 * puts it here, and the map redraws when [version] moves. A ride that nothing knows the way of is
 * not drawn when it would be a straight line of over [STRAIGHT_M].
 *
 * A holder keyed by the step object, not a field on the itinerary: the chooser's rows and the
 * preview are tied to the itinerary's identity, and swapping in a copy would collapse the row.
 * What [load] finds is also kept by line and stops, so the same ride in the next list is known.
 */
object TransitShapes {
    const val STRAIGHT_M = 2_000.0
    private const val ASK_M = 1_000.0 // stops closer than this describe a street well enough
    private const val NEAR_M = 400.0
    private const val MOST = 8

    val version = mutableIntStateOf(0)
    private val paths = IdentityHashMap<TransitStep, List<LatLng>>()
    private val found = java.util.concurrent.ConcurrentHashMap<String, List<LatLng>>()

    private fun key(s: TransitStep) = "${s.line?.name}|${s.boardStop?.location}|${s.alightStop?.location}"

    fun of(step: TransitStep): List<LatLng>? = step.path ?: synchronized(paths) { paths[step] } ?: step.line?.let { found[key(step)] }

    fun put(step: TransitStep, path: List<LatLng>) {
        synchronized(paths) { paths[step] = path }
        version.intValue++
    }

    fun clear() {
        synchronized(paths) { if (paths.isEmpty()) return; paths.clear() }
        version.intValue++
    }

    fun gap(line: List<LatLng>): Double = line.zipWithNext { a, b -> a.distanceTo(b) }.maxOrNull() ?: Double.MAX_VALUE

    /** A line that shows a way: no long straight piece, or a well described one with a long straight track in it (the Yolo causeway, 3.4 km). */
    fun real(line: List<LatLng>): Boolean = line.size >= 2 && (gap(line) <= STRAIGHT_M || line.size >= 20 && gap(line) <= 2 * STRAIGHT_M)

    /** The part of [line] from [a] to [b], or null when it does not pass both; [back]: a track serves both directions, a street's bus line does not. */
    fun between(line: List<LatLng>, a: LatLng, b: LatLng, back: Boolean): List<LatLng>? {
        if (line.size < 2) return null
        val i = line.indices.minBy { line[it].distanceTo(a) }; val j = line.indices.minBy { line[it].distanceTo(b) }
        if (i == j || line[i].distanceTo(a) > NEAR_M || line[j].distanceTo(b) > NEAR_M || i > j && !back) return null
        return listOf(a) + (if (i < j) line.subList(i, j + 1) else line.subList(j, i + 1).reversed()) + b
    }

    /** Looks for the rides of [trips] that have only far apart stops; [drawn] = the transit layer's lines (rails only), [ask] = the path between a ride's stops. */
    suspend fun load(trips: List<TransitItinerary>, drawn: List<List<LatLng>>, ask: suspend (TransitStep, Long?) -> List<LatLng>?) = coroutineScope {
        val rides = trips.flatMap { t -> t.steps.filter { it.line != null && it.boardStop?.location != null && it.alightStop?.location != null }.map { it to t.departureEpochSec } }
            .distinctBy { key(it.first) }.filter { (s, _) -> of(s) == null && gap(TransitOverview.stops(s)) > ASK_M }.take(MOST)
        val gate = kotlinx.coroutines.sync.Semaphore(3)
        val got = rides.map { (s, at) ->
            async {
                // The layer's lines are rails; a bus on a road beside them must not take one.
                val rail = if (s.mode == TransitMode.BUS) null else drawn
                    .mapNotNull { between(it, s.boardStop!!.location!!, s.alightStop!!.location!!, back = true)?.takeIf(::real) }.minByOrNull(::gap)
                val way = rail ?: run {
                    gate.acquire()
                    try { ask(s, at) } finally { gate.release() }
                }?.takeIf { it.size >= 2 }
                if (way != null) found[key(s)] = way // no answer: asked again with the next list
                way != null
            }
        }.awaitAll()
        if (got.any { it }) version.intValue++
    }
}
