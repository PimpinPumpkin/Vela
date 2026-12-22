package app.vela.ui

import app.vela.ui.map.ensureEmptyGeoJson
import app.vela.ui.map.emptyKeepingGeoJson
import android.content.Context
import app.vela.core.model.LatLng
import app.vela.ui.map.transit3d.Transit3d
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point

/**
 * Tap-to-focus on a live vehicle: its route drawn in the line color (solid ahead of the vehicle,
 * faded behind, a short bright trail), its stops as dots, and the data the card shows (headsign,
 * the next stops with times).
 *
 * Everything the focus knows is in ONE object, [FocusState] (the route, the split at the vehicle,
 * the next stops with their times, the vehicle's place and heading, the line color), published on
 * [state]. Layer and source ids are in [VehicleIds].
 *
 * Route data: Transitous `/api/v1/trip?tripId=` for a vehicle the fallback draws (one request per
 * tap, cached per trip 10 minutes); for a direct feed's vehicle the schedule's shape file the
 * app already loaded (no stops there: the app keeps no stop_times). The route line is set once
 * per tap; the ahead/behind split moves at most every [UPDATE_MS] and only after the vehicle has
 * moved [MIN_MOVE_M], never per frame.
 */
internal object VehicleFocus {
    private val TRIP_URL get() = app.vela.core.data.OpenServiceDials.transitousBase() + "/api/v1/trip"
    const val CACHE_TTL_MS = 10L * 60 * 1000
    const val TRIP_MAX_BYTES = 2 * 1024 * 1024
    const val TRAIL_M = 250.0
    const val UPDATE_MS = 1_500L
    const val MIN_MOVE_M = 20.0
    const val OFF_ROUTE_M = 300.0       // farther off the line than this the vehicle is not on it: all ahead
    const val NEXT_STOPS = 3
    const val MAX_ROUTE_POINTS = 2_500
    const val PAST_STOP_SLACK_S = 30L
    const val FOLLOW_YIELD_PX = 15.0

    /** One stop of the trip: the time is the arrival (or departure for the first stop), real-time when the trip is. */
    data class Stop(val name: String, val lat: Double, val lng: Double, val timeS: Long?, val schedS: Long?)

    /** The trip's line and stops, loaded once per tap (or taken from the 10 minute cache). */
    class Route(
        val vid: String, val tripId: String, val headsign: String, val color: String?,
        val pts: List<LatLng>, val cumM: DoubleArray, val totalM: Double,
        val stops: List<Stop>, val stopAlongM: DoubleArray, val realTime: Boolean,
    )

    /** The vehicle's place against its route, as of the last split update. */
    class Live(
        val lat: Double, val lng: Double, val headingDeg: Double, val distM: Double, val onRoute: Boolean,
        val behind: List<LatLng>, val ahead: List<LatLng>, val trail: List<LatLng>,
        val nextStops: List<Stop>, val passedStops: Int,
    )

    /** The one object the card reads. [live] is null until the first split. */
    class FocusState(val vid: String, val line: String, val color: String, val headsign: String, val route: Route, val live: Live?)

    private val _state = MutableStateFlow<FocusState?>(null)
    val state: StateFlow<FocusState?> = _state

    /** The picked vehicle's place and heading, refreshed every drawn frame (the glide's cadence), for a camera or an overlay that must not wait for [state]. */
    @Volatile var lat = Double.NaN
    @Volatile var lng = Double.NaN
    @Volatile var headingDeg = 0.0

    // ---- Pure parts (unit tested) ----

    /** With a vehicle picked, every other vehicle dims unless it runs the same line (same label and color; a vehicle with no label never counts as the same line). */
    fun dimmed(selId: String?, selLabel: String, selColor: String, vid: String, label: String, color: String): Boolean =
        selId != null && vid != selId && !(selLabel.isNotEmpty() && label == selLabel && color == selColor)

    /** The first [n] stops that have a time not yet past (by [PAST_STOP_SLACK_S]). */
    fun nextStops(stops: List<Stop>, nowS: Long, n: Int = NEXT_STOPS): List<Stop> {
        val out = ArrayList<Stop>(n)
        for (s in stops) {
            val t = s.timeS ?: continue
            if (t < nowS - PAST_STOP_SLACK_S) continue
            out += s
            if (out.size == n) break
        }
        return out
    }

    /** The line between [fromM] and [toM] along it, with exact cut points; empty when shorter than half a meter. */
    fun slice(pts: List<LatLng>, cum: DoubleArray, total: Double, fromM: Double, toM: Double): List<LatLng> {
        if (pts.size < 2) return emptyList()
        val a = fromM.coerceIn(0.0, total)
        val b = toM.coerceIn(0.0, total)
        if (b - a < 0.5) return emptyList()
        val out = ArrayList<LatLng>()
        fun at(d: Double): LatLng { val (la, ln) = VehicleTrack.pointAtDistance(pts, cum, total, d); return LatLng(la, ln) }
        out += at(a)
        var i = VehicleShapes.firstAbove(cum, pts.size, a)
        while (i < pts.size && cum[i] < b) { out += pts[i]; i++ }
        out += at(b)
        return out
    }

    class Split(val behind: List<LatLng>, val ahead: List<LatLng>, val trail: List<LatLng>)

    /** The route cut at [distM]: what is behind, what is ahead, and the last [trailM] behind. */
    fun splitAt(pts: List<LatLng>, cum: DoubleArray, total: Double, distM: Double, trailM: Double = TRAIL_M): Split =
        Split(
            behind = slice(pts, cum, total, 0.0, distM),
            ahead = slice(pts, cum, total, distM, total),
            trail = slice(pts, cum, total, distM - trailM, distM),
        )

    /** Keeps at most [max] points, evenly spaced in index, always the first and the last. */
    fun thin(pts: List<LatLng>, max: Int): List<LatLng> {
        if (pts.size <= max || max < 2) return pts
        val stride = Math.ceil(pts.size.toDouble() / (max - 1)).toInt()
        val out = ArrayList<LatLng>(max + 1)
        var i = 0
        while (i < pts.size - 1) { out += pts[i]; i += stride }
        out += pts.last()
        return out
    }

    /** True when something else moved the camera: it is farther from where Follow put it than [FOLLOW_YIELD_PX] pixels. */
    fun followDisturbed(distM: Double, metersPerPixel: Double): Boolean = distM > Math.max(5.0, FOLLOW_YIELD_PX * metersPerPixel)

    /** The direction of the line at [distM], degrees clockwise from north. */
    fun headingAt(pts: List<LatLng>, cum: DoubleArray, total: Double, distM: Double): Double {
        val s = DoubleArray(4)
        VehicleShapes.sample(pts, cum, total, distM, s)
        return VehicleShapes.bearingDeg(s[2], s[3])
    }

    /** Parses a Transitous trip reply (one leg) into a route; null when it has neither a line nor stops. */
    fun parseTrip(text: String, vid: String, tripId: String, fallbackColor: String?): Route? {
        val root = runCatching { org.json.JSONObject(text) }.getOrNull() ?: return null
        val legs = root.optJSONArray("legs") ?: return null
        val leg = legs.optJSONObject(0) ?: return null
        fun str(o: org.json.JSONObject?, k: String): String = if (o == null || o.isNull(k)) "" else o.optString(k, "")
        fun iso(s: String): Long? = if (s.isBlank()) null else runCatching { java.time.OffsetDateTime.parse(s).toEpochSecond() }.getOrNull()
        val stops = ArrayList<Stop>()
        fun add(p: org.json.JSONObject?, first: Boolean) {
            if (p == null || p.optBoolean("cancelled", false)) return
            val lat = p.optDouble("lat", Double.NaN); val lng = p.optDouble("lon", Double.NaN)
            if (!lat.isFinite() || !lng.isFinite()) return
            val arr = iso(str(p, "arrival")); val dep = iso(str(p, "departure"))
            val sArr = iso(str(p, "scheduledArrival")); val sDep = iso(str(p, "scheduledDeparture"))
            stops += Stop(str(p, "name"), lat, lng, arr ?: dep, if (arr != null) sArr else sDep)
        }
        add(leg.optJSONObject("from"), true)
        val mid = leg.optJSONArray("intermediateStops")
        if (mid != null) for (i in 0 until mid.length()) add(mid.optJSONObject(i), false)
        add(leg.optJSONObject("to"), false)
        val geo = leg.optJSONObject("legGeometry")
        var pts: List<LatLng> = if (geo != null) {
            val enc = str(geo, "points")
            val prec = geo.optInt("precision", 7)
            if (enc.isBlank()) emptyList() else runCatching { app.vela.core.data.google.PolylineCodec.decode(enc, prec) }.getOrDefault(emptyList())
        } else emptyList()
        pts = pts.filter { it.lat in -90.0..90.0 && it.lng in -180.0..180.0 }
        if (pts.size < 2) pts = stops.map { LatLng(it.lat, it.lng) } // no geometry: a straight line through the stops
        if (pts.size < 2 && stops.isEmpty()) return null
        pts = thin(pts, MAX_ROUTE_POINTS)
        val (cumL, total) = VehicleTrack.trackLengths(pts)
        val cum = cumL.toDoubleArray()
        val along = DoubleArray(stops.size) { VehicleTrack.projectOntoShape(stops[it].lat, stops[it].lng, pts, cum).distM }
        return Route(
            vid = vid, tripId = tripId, headsign = str(leg, "headsign"),
            color = VehicleColors.normColor(str(leg, "routeColor")) ?: fallbackColor,
            pts = pts, cumM = cum, totalM = total, stops = stops, stopAlongM = along,
            realTime = leg.optBoolean("realTime", false),
        )
    }

    /** Recently loaded routes by trip id, expiring after [ttlMs]; at most [max] kept. */
    class TripCache(private val ttlMs: Long = CACHE_TTL_MS, private val max: Int = 16) {
        private class E(val at: Long, val route: Route)
        private val map = LinkedHashMap<String, E>()
        fun get(tripId: String, nowMs: Long): Route? {
            val e = map[tripId] ?: return null
            if (nowMs - e.at > ttlMs) { map.remove(tripId); return null }
            return e.route
        }
        fun put(tripId: String, route: Route, nowMs: Long) {
            map.remove(tripId)
            map[tripId] = E(nowMs, route)
            while (map.size > max) map.remove(map.keys.first())
        }
        val size get() = map.size
    }

    private val cache = TripCache()

    // ---- Loading ----

    /** Loads the picked vehicle's route and publishes it on [state]; one network request at most. */
    suspend fun load(context: Context, sel: LiveVehicles.SelectedVehicle) {
        _state.value = null
        val route = routeFor(context, sel) ?: return
        _state.value = FocusState(sel.id, sel.line, route.color ?: sel.color, route.headsign.ifEmpty { sel.dest }, route, null)
    }

    private suspend fun routeFor(context: Context, sel: LiveVehicles.SelectedVehicle): Route? {
        if (sel.feedId.isNotEmpty()) return directRoute(sel)
        val trip = sel.tripId.takeIf { it.isNotEmpty() } ?: return null
        val now = System.currentTimeMillis()
        cache.get(trip, now)?.let { return it }
        // The same gates as the polling: offline, in the background and in picture-in-picture send nothing.
        if (!LiveVehicles.online(context) || !AppVisibility.foreground.value || PipMode.active.value) return null
        val url = TRIP_URL + "?tripId=" + java.net.URLEncoder.encode(trip, "UTF-8")
        val text = withContext(Dispatchers.IO) {
            runCatching { VehicleFeedReader.fetch(url, TRIP_MAX_BYTES).toString(Charsets.UTF_8) }.getOrNull()
        } ?: return null
        val route = withContext(Dispatchers.Default) { parseTrip(text, sel.id, trip, sel.color) } ?: return null
        cache.put(trip, route, System.currentTimeMillis())
        return route
    }

    /** A direct feed's vehicle: the schedule's shape for its trip, no stops. */
    private fun directRoute(sel: LiveVehicles.SelectedVehicle): Route? {
        val info = LiveVehicles.indexes[sel.feedId]?.get(sel.tripId) ?: return null
        val track = info.shapeId?.let { LiveVehicles.shapeIndexes[sel.feedId]?.get(it) } ?: return null
        return Route(sel.id, sel.tripId, sel.dest, sel.color, track.pts, track.cumM, track.totalM, emptyList(), DoubleArray(0), true)
    }

    // ---- Painting (main thread) ----

    private var paintedStyle: Style? = null
    private var paintedVid: String? = null
    private var paintedCyber = false
    private var lastUpdateMs = 0L
    private var lastDistM = -1.0
    private var lastPassed = -1
    private var hintM: Double? = null

    private fun g(k: String) = Expression.get(k)

    /** Removes the route layers and sources from [style]. */
    fun clear(style: Style?) {
        if (style != null) {
            for (id in (VehicleIds.CYBER_LINE_LAYERS + VehicleIds.FOCUS_LAYERS + VehicleIds.CYBER_PACKET_LAYERS).asReversed()) runCatching { style.removeLayer(id) }
            for (id in listOf(VehicleIds.FOCUS_LINE_SRC, VehicleIds.FOCUS_STOP_SRC, VehicleIds.CYBER_DIM_SRC, VehicleIds.CYBER_PACKET_SRC)) style.emptyKeepingGeoJson(id) // kept: a removed source may still have a setGeoJson in flight
        }
        CyberFocus.reset()
        lat = Double.NaN; lng = Double.NaN
        paintedStyle = null; paintedVid = null; paintedCyber = false
        lastUpdateMs = 0L; lastDistM = -1.0; lastPassed = -1; hintM = null
    }

    /** Drops the loaded route (the pick ended). */
    fun reset() { _state.value = null }

    private fun install(style: Style, route: Route, color: String, cyber: Boolean) {
        if (cyber) {
            style.ensureEmptyGeoJson(VehicleIds.CYBER_DIM_SRC)
            style.ensureEmptyGeoJson(VehicleIds.CYBER_PACKET_SRC)
        }
        style.ensureEmptyGeoJson(VehicleIds.FOCUS_LINE_SRC)
        style.ensureEmptyGeoJson(VehicleIds.FOCUS_STOP_SRC)
        val below = VehicleIds.SHAPE_FILL
        fun lw(a: Float, b: Float) = Expression.interpolate(Expression.linear(), Expression.zoom(), Expression.stop(11, a), Expression.stop(17, b))
        fun part(p: String) = Expression.eq(g("part"), Expression.literal(p))
        fun addLine(id: String, filter: Expression, width: Expression, opacity: Float, white: Boolean) {
            val l = LineLayer(id, VehicleIds.FOCUS_LINE_SRC).withProperties(
                PropertyFactory.lineColor(if (white) Expression.color(android.graphics.Color.WHITE) else Expression.toColor(g("color"))),
                PropertyFactory.lineWidth(width),
                PropertyFactory.lineOpacity(opacity),
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
            )
            l.setFilter(filter)
            style.addLayerBelow(l, below)
        }
        if (cyber) CyberFocus.installLines(style, below) else {
            addLine(VehicleIds.FOCUS_CASING, part("ahead"), lw(5f, 12f), 0.75f, true) // not under the trail: its white would show through the dimmed trail
            // The traveled part is dimmed, trail included: the 250 m trail is brighter than the rest behind, but well under the way ahead
            // (a solid trail over a faded line read as "not faded" at street zoom, where it fills the screen).
            addLine(VehicleIds.FOCUS_BEHIND, part("behind"), lw(3.5f, 7f), 0.3f, false)
            addLine(VehicleIds.FOCUS_AHEAD, part("ahead"), lw(4f, 9f), 0.95f, false)
            addLine(VehicleIds.FOCUS_TRAIL, part("trail"), lw(4.5f, 9f), 0.5f, false)
        }
        style.addLayerBelow(
            CircleLayer(VehicleIds.FOCUS_STOPS, VehicleIds.FOCUS_STOP_SRC).withProperties(
                PropertyFactory.circleColor("#FFFFFF"),
                PropertyFactory.circleRadius(Expression.interpolate(Expression.linear(), Expression.zoom(), Expression.stop(11, 2.5f), Expression.stop(17, 6.5f))),
                PropertyFactory.circleStrokeColor(Expression.toColor(g("color"))),
                PropertyFactory.circleStrokeWidth(2f),
                PropertyFactory.circleOpacity(Expression.switchCase(g("past"), Expression.literal(0.4f), Expression.literal(1f))),
                PropertyFactory.circleStrokeOpacity(Expression.switchCase(g("past"), Expression.literal(0.4f), Expression.literal(1f))),
                PropertyFactory.circlePitchAlignment("map"),
            ),
            below,
        )
        val names = SymbolLayer(VehicleIds.FOCUS_STOP_LABELS, VehicleIds.FOCUS_STOP_SRC).withProperties(
            PropertyFactory.textField(g("name")),
            PropertyFactory.textFont(arrayOf("Noto Sans Bold")),
            PropertyFactory.textSize(10.5f),
            PropertyFactory.textColor(if (cyber) "#BFF8FF" else "#202124"),
            PropertyFactory.textHaloColor(if (cyber) "#02060B" else "#FFFFFF"),
            PropertyFactory.textHaloWidth(1.6f),
            PropertyFactory.textAnchor(Property.TEXT_ANCHOR_TOP),
            PropertyFactory.textOffset(arrayOf(0f, 0.9f)),
            PropertyFactory.textOpacity(Expression.switchCase(g("past"), Expression.literal(0.5f), Expression.literal(1f))),
            PropertyFactory.textOptional(true),
        )
        names.minZoom = 14f
        style.addLayerBelow(names, below)
        if (cyber) CyberFocus.installPackets(style, color, below)
        paintStops(style, route, if (cyber) CyberFocus.CYAN else color, 0)
    }

    private fun paintStops(style: Style, route: Route, color: String, passed: Int) {
        val feats = ArrayList<Feature>(route.stops.size)
        for ((i, s) in route.stops.withIndex()) {
            feats += Feature.fromGeometry(Point.fromLngLat(s.lng, s.lat)).apply {
                addStringProperty("name", s.name)
                addStringProperty("color", color)
                addBooleanProperty("past", i < passed)
            }
        }
        style.getSourceAs<GeoJsonSource>(VehicleIds.FOCUS_STOP_SRC)?.setGeoJson(FeatureCollection.fromFeatures(feats))
    }

    private fun line(part: String, color: String, pts: List<LatLng>): Feature? {
        if (pts.size < 2) return null
        return Feature.fromGeometry(LineString.fromLngLats(pts.map { Point.fromLngLat(it.lng, it.lat) })).apply {
            addStringProperty("part", part)
            addStringProperty("color", color)
        }
    }

    /**
     * Draws the route of the picked vehicle ([sel] at [vLat], [vLng], heading [hd]) or removes it when
     * nothing is picked. Called each frame; the work is a few field writes unless the throttle
     * ([UPDATE_MS] and [MIN_MOVE_M]) has opened.
     */
    fun paint(style: Style, sel: LiveVehicles.SelectedVehicle?, vLat: Double, vLng: Double, hd: Double, haveSel: Boolean, nowMs: Long) {
        val st = _state.value
        if (sel == null || !haveSel || st == null || st.vid != sel.id) {
            if (paintedVid != null) clear(style)
            return
        }
        // While the 3D overlay draws the picked vehicle it writes its place itself, every display frame.
        if (!Transit3d.pickedDrawn) { lat = vLat; lng = vLng; headingDeg = hd }
        val route = st.route
        val cyber = FocusStylePref.cyber.value
        if (paintedStyle !== style || paintedVid != route.vid || paintedCyber != cyber || style.getSource(VehicleIds.FOCUS_LINE_SRC) == null) {
            clear(style)
            lat = vLat; lng = vLng; headingDeg = hd
            install(style, route, st.color, cyber)
            paintedStyle = style; paintedVid = route.vid; paintedCyber = cyber
            if (cyber) CyberFocus.installed(nowMs)
            lastUpdateMs = 0L
        }
        if (cyber) CyberFocus.frame(style, route, vLat, vLng, nowMs)
        if (lastUpdateMs != 0L && nowMs - lastUpdateMs < UPDATE_MS) return
        val proj = if (route.pts.size >= 2) VehicleTrack.projectOntoShape(vLat, vLng, route.pts, route.cumM, hintM) else null
        val onRoute = proj != null && proj.offM <= OFF_ROUTE_M
        val dist = if (onRoute) proj!!.distM else 0.0
        if (lastDistM >= 0.0 && onRoute && Math.abs(dist - lastDistM) < MIN_MOVE_M) { lastUpdateMs = nowMs; return }
        lastUpdateMs = nowMs
        lastDistM = dist
        if (onRoute) hintM = dist
        val split = if (onRoute) splitAt(route.pts, route.cumM, route.totalM, dist)
        else Split(emptyList(), slice(route.pts, route.cumM, route.totalM, 0.0, route.totalM), emptyList())
        val color = st.color
        val feats = if (cyber) CyberFocus.lineFeatures(route, color, dist, onRoute) else listOfNotNull(
            line("behind", color, split.behind), line("ahead", color, split.ahead), line("trail", color, split.trail),
        )
        style.getSourceAs<GeoJsonSource>(VehicleIds.FOCUS_LINE_SRC)?.setGeoJson(FeatureCollection.fromFeatures(feats))
        if (cyber) CyberFocus.updateDim(style, route, dist, onRoute)
        var passed = 0
        if (onRoute) { for (a in route.stopAlongM) if (a < dist - 10.0) passed++ }
        if (passed != lastPassed) { lastPassed = passed; paintStops(style, route, if (cyber) CyberFocus.CYAN else color, passed) }
        val heading = if (onRoute) headingAt(route.pts, route.cumM, route.totalM, dist) else hd
        val live = Live(
            vLat, vLng, heading, dist, onRoute, split.behind, split.ahead, split.trail,
            nextStops(route.stops, System.currentTimeMillis() / 1000), passed,
        )
        _state.value = FocusState(st.vid, st.line, st.color, st.headsign, route, live)
    }
}
