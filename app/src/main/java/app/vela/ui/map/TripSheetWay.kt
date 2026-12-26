package app.vela.ui.map

import app.vela.core.model.LatLng
import app.vela.core.model.TransitMode
import app.vela.core.model.TransitStep
import app.vela.core.model.distanceTo
import app.vela.core.transit.TrackMatch

/**
 * The way of the run on a line's page. A run that holds only its stops (Google's, or a feed without shapes) would be straight
 * pieces from stop to stop: those are laid along the mapped track (a bus: along the streets) of the map's own tiles, with the
 * transit layer's drawn lines behind them for a train. A run with a path of its own is drawn as it is, without a request.
 */
internal object TripSheetWay {
    private const val SNAP_M = 60.0 // a station's point stands on the platform or its entrance, not on the rail
    private const val TERMINUS_MAX_M = 60_000.0
    val RAILS = setOf("rail", "transit")
    val STREETS = setOf("motorway", "trunk", "primary", "secondary", "tertiary", "minor", "service", "busway", "bus_guideway")

    fun stops(s: TransitStep): List<LatLng> =
        listOfNotNull(s.boardStop?.location) + s.intermediateStops.mapNotNull { it.location } + listOfNotNull(s.alightStop?.location)

    /** The line to draw: the run's own path where there is one, else its stops, the passed ones first. */
    fun coords(s: TransitStep): List<LatLng> = s.path?.takeIf { it.size >= 2 } ?: (s.priorStops.mapNotNull { it.location } + stops(s))

    /** A path with bends between the stops has far more points than stops. */
    private fun shaped(s: TransitStep): Boolean = (s.path?.size ?: 0) > 2 * (s.priorStops.size + stops(s).size)

    /** Of the [stations] (name to place) named after the headsign [dest], the farthest from [from]: the line's end. */
    fun terminus(dest: String, from: LatLng, stations: List<Pair<String, LatLng>>): Pair<String, LatLng>? =
        stations.filter { it.first.contains(dest, ignoreCase = true) && it.second.distanceTo(from) < TERMINUS_MAX_M }
            .maxByOrNull { it.second.distanceTo(from) }

    /** [line] cut at the stop one came from: what the run has passed and what is ahead, both holding the cut point. */
    fun splitAt(line: List<LatLng>, board: LatLng?): Pair<List<LatLng>, List<LatLng>> {
        if (board == null || line.size < 2) return emptyList<LatLng>() to line
        val i = line.indices.minBy { line[it].distanceTo(board) }
        return if (i == 0 || i == line.lastIndex) emptyList<LatLng>() to line else line.subList(0, i + 1) to line.subList(i, line.size)
    }

    /** [s] with its way laid on the map's lines, or null when it has one already or nothing can be added. [ways] reads the
     *  lines of some classes along a path, [drawn] are the transit layer's. */
    suspend fun along(s: TransitStep, drawn: List<List<LatLng>>, ways: suspend (List<LatLng>, Set<String>) -> List<List<LatLng>>?): TransitStep? {
        if (shaped(s) || s.mode == TransitMode.FERRY) return null
        val chord = coords(s)
        if (chord.size < 2) return null
        val bus = s.mode == TransitMode.BUS
        val tracks = ways(chord, if (bus) STREETS else RAILS).orEmpty()
        if (tracks.isEmpty() && (bus || drawn.isEmpty())) return null
        val lat = chord[chord.size / 2].lat
        val behind = if (bus || drawn.isEmpty()) null else TrackMatch.Matcher(drawn, lat, snapM = SNAP_M)
        val way = TrackMatch.Matcher(tracks, lat, behind, snapM = SNAP_M).match(chord)
        return if (way === chord) null else s.copy(path = way)
    }
}
