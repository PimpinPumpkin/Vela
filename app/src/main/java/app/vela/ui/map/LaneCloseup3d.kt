package app.vela.ui.map

import app.vela.core.data.PaintedRoads
import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.core.model.bearingTo
import app.vela.core.nav.LaneFinder
import app.vela.core.nav.RouteProjection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.MultiLineString
import org.maplibre.geojson.Point
import org.maplibre.geojson.Polygon

/**
 * The lane close-up of the 3D drive view (SPEC 4.7c): before a maneuver whose lane list leaves a choice, where the road's painted
 * lanes are drawn ([PaintedRoadsLayer]), the lanes to take are filled up to the stop line ([LaneFinder]) and the camera moves in on
 * them. Nothing happens when the paint and the route disagree on the number of lanes.
 */
internal object LaneCloseup3d {
    private const val SRC = "vela-drive3d-lanes-src"
    private const val LAYER = "vela-drive3d-lanes"
    private const val COLOR = "#f0fdff"
    private const val ALPHA = 0.42f

    /** The approach starts this far before the maneuver, but this far past the one before it, and is at least [MIN_M] long. */
    private const val BEFORE_M = 160.0
    private const val AFTER_PREVIOUS_M = 15.0
    private const val MIN_M = 40.0
    private const val PAST_M = 12.0
    /** The paint is read from here on: its tiles are loaded by then. Tried a few times while they load. */
    private const val READ_AHEAD_M = 320.0
    private const val READ_UNTIL_M = 20.0
    private const val TRIES = 5
    private const val TRY_GAP_MS = 1200L
    private const val CROSSWALK_M = 3.0
    private const val STOP_LINE_M = 0.6

    private val TYPES = setOf(
        ManeuverType.TURN_LEFT, ManeuverType.TURN_RIGHT, ManeuverType.SLIGHT_LEFT, ManeuverType.SLIGHT_RIGHT, ManeuverType.SHARP_LEFT, ManeuverType.SHARP_RIGHT,
        ManeuverType.RAMP_LEFT, ManeuverType.RAMP_RIGHT, ManeuverType.FORK_LEFT, ManeuverType.FORK_RIGHT, ManeuverType.KEEP_LEFT, ManeuverType.KEEP_RIGHT, ManeuverType.MERGE,
    )

    /** The route's [line] up to a little past the maneuver, which is [turnAt] meters along it and [routeAt] along the whole route; [valid]: its lanes, left to right. */
    class Approach(val line: List<LatLng>, val turnAt: Double, val routeAt: Double, val valid: List<Boolean>) {
        /** The compass heading over the 25 m before the stop line. */
        val heading: Double = RouteProjection.cumulative(line).let { cum ->
            val end = (turnAt - 12.0).coerceAtLeast(0.0)
            RouteProjection.pointAt(line, cum, (end - 25.0).coerceAtLeast(0.0)).bearingTo(RouteProjection.pointAt(line, cum, end))
        }
    }

    /** The approach to [m] at [atM] meters along [route], after the maneuver at [previousAtM]; null without a choice of lanes or room for one. */
    fun approachOf(m: Maneuver?, atM: Double, previousAtM: Double?, route: List<LatLng>, cum: DoubleArray): Approach? {
        if (m == null || m.type !in TYPES || atM.isNaN()) return null
        val valid = m.lanes.map { it.valid }
        if (valid.size < 2 || valid.all { it } || valid.none { it }) return null
        val from = maxOf(atM - BEFORE_M, (previousAtM ?: Double.NEGATIVE_INFINITY) + AFTER_PREVIOUS_M, 0.0)
        if (atM - from < MIN_M) return null
        return Approach(Overpasses3d.slice(route, cum, from, atM + PAST_M), atM - from, atM, valid)
    }

    /** The painted [marks] as lane boundaries and as the crossings and stop lines that end them. */
    fun paint(marks: List<Feature>): Pair<List<LaneFinder.PaintLine>, List<List<LatLng>>> {
        val lines = ArrayList<LaneFinder.PaintLine>()
        val stops = ArrayList<List<LatLng>>()
        for (f in marks) {
            val kind = PaintedRoads.Kind.entries.firstOrNull { it.name == f.getStringProperty("k") } ?: continue
            val pieces = when (val g = f.geometry()) {
                is LineString -> listOf(g.coordinates())
                is MultiLineString -> g.coordinates()
                else -> continue
            }
            fun num(name: String) = if (f.hasNonNullValueForProperty(name)) f.getNumberProperty(name).toDouble() else 0.0
            for (p in pieces) {
                if (p.size < 2) continue
                val line = p.map { LatLng(it.latitude(), it.longitude()) }
                val ky = 111_320.0
                val kx = ky * Math.cos(Math.toRadians(line[0].lat))
                fun boundary(k: LaneFinder.Kind, offsetM: Double) { Overpasses3d.beside(line, offsetM, kx, ky)?.let { lines += LaneFinder.PaintLine(k, it) } }
                when (kind) {
                    PaintedRoads.Kind.SURFACE, PaintedRoads.Kind.MEDIAN -> { boundary(LaneFinder.Kind.CURB, -num("w") / 2); boundary(LaneFinder.Kind.CURB, num("w") / 2) }
                    PaintedRoads.Kind.LANE -> boundary(LaneFinder.Kind.DASH, num("off"))
                    PaintedRoads.Kind.CENTER -> boundary(LaneFinder.Kind.CENTER, num("off"))
                    PaintedRoads.Kind.CROSSWALK -> Overpasses3d.widened(line, CROSSWALK_M, kx, ky)?.let { stops += it }
                    PaintedRoads.Kind.STOP -> Overpasses3d.widened(line, STOP_LINE_M, kx, ky)?.let { stops += it }
                    else -> {}
                }
            }
        }
        return lines to stops
    }

    /** Runs for one maneuver, until it is cancelled: reads the paint once the car is near, fills the lanes and lets the camera in. */
    suspend fun run(style: Style, a: Approach, progressM: () -> Double) {
        if (!PaintedRoadsLayer.drawn(style)) return
        try {
            while (a.routeAt - progressM() > READ_AHEAD_M) delay(500)
            var left = TRIES
            while (left-- > 0 && a.routeAt - progressM() > READ_UNTIL_M) {
                val marks = runCatching { PaintedRoadsLayer.marks(style) }.getOrDefault(emptyList())
                val found = withContext(Dispatchers.Default) {
                    val (lines, stops) = paint(marks)
                    LaneFinder.find(a.line, a.turnAt, a.valid, lines, stops)
                }
                if (found.reason == null && runCatching { draw(style, found.highlight) }.isSuccess) {
                    Drive3dState.laneHeading = a.heading
                    Drive3dState.laneAtM = a.routeAt
                    awaitCancellation()
                }
                delay(TRY_GAP_MS)
            }
        } finally {
            Drive3dState.laneAtM = Double.NaN
            runCatching { style.removeLayer(LAYER); style.removeSource(SRC) }
        }
    }

    private fun draw(style: Style, rings: List<List<LatLng>>) {
        val shape = FeatureCollection.fromFeatures(rings.map { r -> Feature.fromGeometry(Polygon.fromLngLats(listOf(r.map { Point.fromLngLat(it.lng, it.lat) }))) })
        style.addSource(GeoJsonSource(SRC, shape))
        style.place(
            FillLayer(LAYER, SRC).withProperties(PropertyFactory.fillColor(COLOR), PropertyFactory.fillOpacity(ALPHA), PropertyFactory.fillAntialias(true)),
            MapLayerOrder.lanesToTake(StyleStack(style)),
        )
    }
}
