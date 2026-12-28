package app.vela.core.data.transit

import app.vela.core.model.LatLng
import app.vela.core.model.StopDepartures
import app.vela.core.model.TransitMode

/** One line that calls at the open stop, as the map draws it: its color ("RRGGBB" with or without #) and its path. */
data class StopLine(val name: String, val color: String, val points: List<LatLng>)

/** Which runs of a stop's board stand for its lines, and what the map draws of them (SPEC 8, Lines of a stop). Pure. */
object StopLines {
    /** At most this many lines, so this many requests, for one stop. */
    const val MAX_LINES = 8
    /** A path this close to one already drawn, end to end, is the same track the other way. */
    private const val SAME_M = 60.0
    private const val TOLERANCE_M = 6.0

    data class Run(val name: String, val color: String?, val mode: TransitMode, val tripId: String)

    /** The next run of each line and direction, the soonest lines first. */
    fun runs(board: StopDepartures): List<Run> = board.lines
        .mapNotNull { l ->
            val name = l.label?.trim()?.ifEmpty { null } ?: return@mapNotNull null
            val next = l.upcoming.firstOrNull { !it.tripId.isNullOrBlank() } ?: return@mapNotNull null
            Triple(name.lowercase() to l.headsign?.trim()?.lowercase(), next.epochSec ?: Long.MAX_VALUE, Run(name, l.colorHex, l.mode, next.tripId!!))
        }
        .sortedBy { it.second }.distinctBy { it.first }.take(MAX_LINES).map { it.third }

    /** The lines to draw for [runs] with the paths found so far, by trip id. A line whose other direction runs the same way is drawn once. */
    fun lines(runs: List<Run>, paths: Map<String, List<LatLng>>): List<StopLine> {
        val out = ArrayList<StopLine>()
        for (r in runs) {
            val p = paths[r.tripId]?.takeIf { it.size >= 2 }?.let { Transitous.simplify(it, TOLERANCE_M) } ?: continue
            if (out.none { it.name == r.name && sameTrack(it.points, p) }) out += StopLine(r.name, r.color?.trim()?.removePrefix("#")?.takeIf(HEX::matches) ?: colorOf(r.mode), p)
        }
        return out
    }

    private val HEX = Regex("[0-9a-fA-F]{6}")

    private fun colorOf(mode: TransitMode): String = when (mode) {
        TransitMode.SUBWAY, TransitMode.TRAM -> "12B5A5"
        TransitMode.TRAIN -> "7E57C2"
        TransitMode.FERRY -> "00897F"
        else -> "4285F4"
    }

    /** Whether [b] runs along [a], either way: its ends and its middle lie on it. */
    private fun sameTrack(a: List<LatLng>, b: List<LatLng>): Boolean =
        listOf(b.first(), b[b.size / 2], b.last()).all { p -> awayM(p, a) <= SAME_M }

    /** Meters from [p] to the nearest point of [line], on a flat map around [p]. */
    private fun awayM(p: LatLng, line: List<LatLng>): Double {
        val k = Math.cos(Math.toRadians(p.lat)) * 111_320.0
        return line.zipWithNext().minOf { (a, b) ->
            val ax = (a.lng - p.lng) * k; val ay = (a.lat - p.lat) * 110_540.0
            val dx = (b.lng - a.lng) * k; val dy = (b.lat - a.lat) * 110_540.0
            val l2 = dx * dx + dy * dy
            val t = if (l2 == 0.0) 0.0 else (-(ax * dx + ay * dy) / l2).coerceIn(0.0, 1.0)
            Math.hypot(ax + t * dx, ay + t * dy)
        }
    }
}
