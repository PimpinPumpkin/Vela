package app.vela.ui

import app.vela.core.model.LatLng
import app.vela.core.transit.VehiclePlacement
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.sources.VectorSource
import org.maplibre.geojson.LineString
import org.maplibre.geojson.MultiLineString

/**
 * The basemap's roads and rails near the vehicles that have no route shape. A vehicle with no usable shape is
 * drawn at its raw GPS fix, which is 5 to 20 m off and puts a bus in a building; each fix of such a vehicle is moved onto
 * the nearest line of its kind here instead ([VehiclePlacement.snap]). One `querySourceFeatures` per [REFRESH_MS] over the
 * loaded tiles, kept only where a vehicle is, never per frame and never per vehicle; the answer is plain lists so the
 * per-fix snap is geometry only.
 */
internal object VehicleRoads {
    const val REFRESH_MS = 6_000L
    /** The wait before the next read: the base period, or 40 times what the last read took on the main thread, so reading stays under 2.5 percent of it. */
    fun intervalMs(): Long = Math.min(60_000L, Math.max(REFRESH_MS, lastQueryMs * 40))
    private val ROAD = arrayOf("motorway", "trunk", "primary", "secondary", "tertiary", "minor", "service")
    private val RAIL = arrayOf("rail", "transit")
    @Volatile private var road: List<List<LatLng>> = emptyList()
    @Volatile private var rail: List<List<LatLng>> = emptyList()
    /** The mapped rail lines kept by the last read (for [app.vela.core.transit.TrackMatch]). */
    val railLines: List<List<LatLng>> get() = rail
    val roadLines: List<List<LatLng>> get() = road
    /** The kept rail lines that are not tunnels, and whether a rail read has run on a style that has the basemap's `transportation` layer. */
    @Volatile private var surface: List<List<LatLng>> = emptyList()
    @Volatile private var railKnown = false
    /** A metro, train or tram at (lat, lng) stands on mapped surface track within [VehiclePlacement.PIN_RAIL_M]; false until the first rail read. */
    fun onSurfaceRail(lat: Double, lng: Double): Boolean = railKnown && VehiclePlacement.onSurfaceRail(lat, lng, surface)
    /** The route shapes the map draws as colored lines (Transitous `map/routes`, metro, tram and train); a rail vehicle rides them. */
    @Volatile var routeSource: List<app.vela.core.data.transit.Transitous.MapLine> = emptyList()
    @Volatile var routeLines: List<List<LatLng>> = emptyList()
    /** The same drawn lines by lower-case `#rrggbb`: a rail vehicle rides the drawn line of its own color. */
    @Volatile var routeByColor: Map<String, List<List<LatLng>>> = emptyMap()
    private var drawnFor: List<app.vela.core.data.transit.Transitous.MapLine>? = null
    /** True when [routeSource] has not been turned into the drawn form yet (see [ensureDrawn]). */
    fun drawnStale(): Boolean = routeSource !== drawnFor
    /** The lines the "Highlight transit lines" layer draws, by color, once per new list; worker thread. */
    fun ensureDrawn() {
        val src = routeSource
        if (src === drawnFor) return
        val d = src
        val by = HashMap<String, ArrayList<List<LatLng>>>()
        for (l in d) for (c in l.colors) by.getOrPut(c.lowercase()) { ArrayList() } += l.points
        routeLines = d.map { it.points }; routeByColor = by; drawnFor = src
    }
    var lastMs = 0L
    var lastQueryMs = 0L
    var lastLines = 0
    private var styleKey: Any? = null
    private var lineSrc: VectorSource? = null

    /** 0 road vehicle, 1 tram or light rail, 2 metro or rail, -1 none (a ferry has no lane). */
    fun sideKindOf(kind3d: Int): Int = when (kind3d) {
        VehicleKind.FERRY -> -1
        VehicleKind.LRV, VehicleKind.LRV4,
        VehicleKind.TRAM -> 1
        VehicleKind.METRO, VehicleKind.RAIL -> 2
        else -> 0
    }

    /**
     * Kind and side in one int: road 0 / 1 and tram 2 / 3 (right or left-hand traffic, [left]), [RAIL_BY_EVIDENCE] for a metro or
     * train (its side comes from mapped tracks, see [net]; 4 and 5 are the resolved right and left), -1 for none.
     */
    fun sideKeyOf(kind3d: Int, left: Boolean): Int {
        val k = sideKindOf(kind3d)
        if (k < 0) return -1
        if (k == 2) return RAIL_BY_EVIDENCE
        return k * 2 + if (left) 1 else 0
    }
    const val RAIL_BY_EVIDENCE = 4

    private val nets = HashMap<String, VehiclePlacement.RailEvidence>()
    /** The track evidence of one network: the feed's id, or a half-degree cell for Transitous. */
    fun net(key: String): VehiclePlacement.RailEvidence = nets.getOrPut(key) { VehiclePlacement.RailEvidence() }

    /** The resolved key (4 right, 5 left) for a rail vehicle of [ev] that is not itself on a mapped track, else -1 (no shift: not enough evidence, or it already rides a track). */
    fun railKey(ev: VehiclePlacement.RailEvidence?, onTrack: Boolean): Int {
        val s = ev?.runSide ?: 0
        return if (s == 0 || onTrack) -1 else if (s > 0) 4 else 5
    }

    /** A metro or train at (lat, lng) heading [hd]: whether it stands on a mapped track and which side a parallel track lies on (see [VehiclePlacement.parallelSide]). */
    fun railVote(lat: Double, lng: Double, hd: Double, out: IntArray) {
        out[0] = if (VehiclePlacement.snap(lat, lng, rail, 1.2) != null) 1 else 0
        out[1] = VehiclePlacement.parallelSide(lat, lng, hd, rail)
    }

    fun offsetKey(pts: List<LatLng>, key: Int): List<LatLng> = VehiclePlacement.offsetRight(pts, VehiclePlacement.sideM(key / 2, key % 2 == 1))

    /** The nearest line of the vehicle's kind within the snap radius, or null (the vehicle stays where its fix is). A tram without a rail line near it falls back to the street it runs in. */
    fun snap(lat: Double, lng: Double, sideKind: Int, hd: Double = Double.NaN, wide: Boolean = false): VehiclePlacement.Snap? {
        // A tram or train snaps to the nearest mapped rail within [VehiclePlacement.PIN_RAIL_M], a line along its travel first, and takes the line's heading.
        if (sideKind >= 1 && wide) VehiclePlacement.snapAligned(lat, lng, rail, VehiclePlacement.PIN_RAIL_M, hd, 10.0, 25.0)?.let { return VehiclePlacement.Snap(it.lat, it.lng, VehiclePlacement.alongTravel(it.bearing, hd), it.distM) }
        if (sideKind >= 1) VehiclePlacement.snap(lat, lng, rail, VehiclePlacement.SNAP_RAIL_M)?.let { return it }
        if (sideKind == 2) return null // metro and trains never take a street
        return VehiclePlacement.snap(lat, lng, road, VehiclePlacement.SNAP_ROAD_M)
    }

    private var matcherFor: Pair<List<List<LatLng>>, app.vela.core.transit.TrackMatch.Matcher>? = null
    /** One track graph over the kept rail lines, rebuilt when a read replaces them (callers: the poll thread); null with no rail loaded. */
    @Synchronized fun railMatcher(): app.vela.core.transit.TrackMatch.Matcher? {
        val r = rail
        if (r.isEmpty() || r[0].isEmpty()) return null
        matcherFor?.let { if (it.first === r) return it.second }
        return app.vela.core.transit.TrackMatch.Matcher(r, r[0][0].lat).also { matcherFor = r to it }
    }

    /** The kept lines set directly, for JVM tests. */
    internal fun setLinesForTest(roads: List<List<LatLng>>, rails: List<List<LatLng>>) { road = roads; rail = rails; surface = rails; railKnown = true }

    /**
     * Reads the loaded tiles' lines that come close to any of the [n] points
     * in [pts] (lat, lng pairs). Main thread. A style without the basemap's `transportation` layer keeps nothing.
     */
    fun refresh(style: org.maplibre.android.maps.Style, pts: DoubleArray, n: Int, mpts: DoubleArray, mn: Int, nowMs: Long, needRoad: Boolean = true, needRail: Boolean = true) {
        lastMs = nowMs
        if (n == 0 && mn == 0) return
        if (styleKey !== style) {
            styleKey = style; lineSrc = null
            for (l in style.layers) {
                if (lineSrc == null && l is LineLayer && l.sourceLayer == "transportation") lineSrc = style.getSource(l.sourceId) as? VectorSource
            }
        }
        val t0 = android.os.SystemClock.elapsedRealtime()
        val padDeg = 60.0 / 111_320.0
        val matchPadDeg = 200.0 / 111_320.0
        fun near(lines: List<LatLng>, forMatch: Boolean = false): Boolean {
            var s = 90.0; var nn = -90.0; var w = 180.0; var e = -180.0
            for (p in lines) { if (p.lat < s) s = p.lat; if (p.lat > nn) nn = p.lat; if (p.lng < w) w = p.lng; if (p.lng > e) e = p.lng }
            val arr = if (forMatch) mpts else pts
            val cnt = if (forMatch) mn else n
            val pad = if (forMatch) matchPadDeg else padDeg
            var i = 0
            while (i < cnt * 2) {
                val la = arr[i]; val ln = arr[i + 1]; i += 2
                val padLng = pad / Math.max(Math.cos(Math.toRadians(la)), 0.05)
                if (la >= s - pad && la <= nn + pad && ln >= w - padLng && ln <= e + padLng) return true
            }
            return false
        }
        val newRoad = ArrayList<List<LatLng>>(); val newRail = ArrayList<List<LatLng>>(); val newSurface = ArrayList<List<LatLng>>()
        val haveSrc = lineSrc != null
        lineSrc?.let { src ->
            // A street read leaves out `service` (parking aisles and yards: the biggest class by count, and no bus line runs there).
            val classes = ((if (needRoad) ROAD.filter { it != "service" } else emptyList()) + (if (needRail) RAIL.toList() else emptyList())).map { Expression.eq(Expression.get("class"), Expression.literal(it)) }.toTypedArray()
            if (classes.isEmpty()) return@let
            val feats = runCatching { src.querySourceFeatures(arrayOf("transportation"), Expression.any(*classes)) }.getOrNull().orEmpty()
            for (f in feats) {
                val cls = f.getStringProperty("class") ?: continue
                val brunnel = f.getStringProperty("brunnel")
                if (brunnel == "tunnel" && cls !in RAIL) continue // a street tunnel is not where the street-level vehicle is; a metro does run in one
                val g = f.geometry()
                val lines: List<List<org.maplibre.geojson.Point>> = when (g) {
                    is LineString -> listOf(g.coordinates()); is MultiLineString -> g.coordinates(); else -> continue
                }
                for (ln in lines) {
                    val ll = ln.map { LatLng(it.latitude(), it.longitude()) }
                    if (cls in RAIL) { if (near(ll) || near(ll, true)) { newRail += ll; if (VehiclePlacement.isSurfaceRail(brunnel)) newSurface += ll } } else if (near(ll) || near(ll, true)) newRoad += ll
                }
            }
        }
        if (needRoad) road = newRoad
        if (needRail) { rail = newRail; surface = newSurface; if (haveSrc) railKnown = true }
        lastLines = newRoad.size + newRail.size
        lastQueryMs = android.os.SystemClock.elapsedRealtime() - t0
    }
}
