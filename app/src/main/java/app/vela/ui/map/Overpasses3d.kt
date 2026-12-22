package app.vela.ui.map

import app.vela.core.model.LatLng
import app.vela.core.nav.RouteProjection
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.FillExtrusionLayer
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.android.style.sources.VectorSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.MultiLineString
import org.maplibre.geojson.Point
import org.maplibre.geojson.Polygon

/**
 * The bridges a drive passes under, raised above the road in the 3D drive view (SPEC 4.7c). They come from the basemap's own
 * tiles. A bridge the route runs on, or one beside it, stays flat: the route line lies on the ground and would run under it. The
 * one the car is under turns see-through, or the car would seem to drive on top of it.
 */
internal object Overpasses3d {
    const val SRC = "vela-overpass-src"
    const val SHADOW = "vela-overpass-shadow"
    const val DECK = "vela-overpass"
    const val NEAR = "vela-overpass-near"

    /** Looked for this far ahead, and again after this much road. */
    const val AHEAD_M = 900.0
    const val REBUILD_M = 150.0
    const val BEHIND_M = 60.0
    /** See-through from this far before the car reaches it until this far after. */
    private const val SEE_AHEAD_M = 55.0
    private const val SEE_BEHIND_M = 25.0
    /** One level, meters, lower than a real one: seen from the drive's angle a real one hides the road behind it. */
    private const val LEVEL_M = 3.2
    private const val THICK_M = 0.6
    /** A bridge crosses the route from this angle on. */
    private const val MIN_ANGLE = 25.0

    /** A bridge crossing the route [atM] meters along it, [level] storeys up, [widthM] wide. */
    class Deck(val atM: Double, val level: Int, val ring: List<LatLng>)

    fun ensure(style: Style, dark: Boolean) {
        val color = if (dark) "#7891be" else "#c9d3e8"
        val shade = arrayOf(PropertyFactory.fillColor(if (dark) "#0f1b31" else "#8f9bb4"), PropertyFactory.fillOpacity(if (dark) 0f else 0.55f))
        if (style.getSource(SRC) != null) {
            for (id in listOf(DECK, NEAR)) style.getLayer(id)?.setProperties(PropertyFactory.fillExtrusionColor(color))
            style.getLayer(SHADOW)?.setProperties(*shade)
            return
        }
        style.addSource(GeoJsonSource(SRC))
        fun deck(id: String, alpha: Float) = FillExtrusionLayer(id, SRC).withProperties(
            PropertyFactory.fillExtrusionColor(color),
            PropertyFactory.fillExtrusionHeight(Expression.get("h")),
            PropertyFactory.fillExtrusionBase(Expression.get("b")),
            PropertyFactory.fillExtrusionOpacity(alpha),
            PropertyFactory.fillExtrusionVerticalGradient(false),
        )
        style.place(FillLayer(SHADOW, SRC).withProperties(*shade), MapLayerOrder.overpasses(StyleStack(style)))
        style.addLayerAbove(deck(DECK, 1f), SHADOW)
        style.addLayerAbove(deck(NEAR, 0.3f).withFilter(Expression.literal(false)), DECK)
    }

    fun remove(style: Style) {
        for (id in listOf(NEAR, DECK, SHADOW)) runCatching { style.removeLayer(id) }
        runCatching { style.removeSource(SRC) }
    }

    fun draw(style: Style, decks: List<Deck>) {
        (style.getSource(SRC) as? GeoJsonSource)?.setGeoJson(FeatureCollection.fromFeatures(decks.map { d ->
            Feature.fromGeometry(Polygon.fromLngLats(listOf(d.ring.map { Point.fromLngLat(it.lng, it.lat) }))).apply {
                addNumberProperty("h", LEVEL_M * d.level); addNumberProperty("b", LEVEL_M * d.level - THICK_M); addNumberProperty("at", d.atM)
            }
        }))
    }

    /** Which of [at] (meters along the route) the car at [progressM] is under. */
    fun under(at: List<Double>, progressM: Double): List<Double> = at.filter { it > progressM - SEE_BEHIND_M && it < progressM + SEE_AHEAD_M }

    /** Draws the decks at [near] see-through and the others solid. */
    fun seeThrough(style: Style, near: List<Double>) {
        val hit = if (near.isEmpty()) Expression.literal(false) else Expression.`in`(Expression.get("at"), Expression.literal(near.toTypedArray()))
        (style.getLayer(NEAR) as? FillExtrusionLayer)?.setFilter(hit)
        (style.getLayer(DECK) as? FillExtrusionLayer)?.setFilter(Expression.not(hit))
    }

    /** The overpasses over [route] between [from] and [to] meters, from the tiles loaded now; null without the basemap's source. */
    fun query(style: Style, sourceId: String, route: List<LatLng>, cum: DoubleArray, from: Double, to: Double): List<Deck>? {
        val src = style.getSource(sourceId) as? VectorSource ?: return null
        val window = slice(route, cum, from, to)
        if (window.size < 2) return emptyList()
        val seen = HashSet<String>()
        val out = ArrayList<Deck>()
        for (f in src.querySourceFeatures(arrayOf("transportation"), Expression.eq(Expression.get("brunnel"), Expression.literal("bridge")))) {
            val lines = when (val g = f.geometry()) {
                is LineString -> listOf(g.coordinates())
                is MultiLineString -> g.coordinates()
                else -> continue
            }
            fun num(name: String) = runCatching { f.getNumberProperty(name)?.toInt() }.getOrNull() ?: 0
            val cls = runCatching { f.getStringProperty("class") }.getOrNull()
            val width = widthM(cls, num("ramp") == 1, num("oneway") != 0) ?: continue
            for (l in lines) {
                // Tiles overlap at their edges: the same bridge can come back twice.
                if (l.size < 2 || !seen.add("%.6f,%.6f|%.6f,%.6f".format(java.util.Locale.ROOT, l[0].longitude(), l[0].latitude(), l.last().longitude(), l.last().latitude()))) continue
                deckOver(window, from, l.map { LatLng(it.latitude(), it.longitude()) }, width * DriveLook3d.ROAD_SCALE, num("layer").coerceIn(1, 3))?.let { out += it }
            }
        }
        return out
    }

    /** A bridge's width for the basemap's road [cls]; null for one that is not drawn. */
    fun widthM(cls: String?, ramp: Boolean, oneway: Boolean): Double? {
        val key = when (cls) {
            "motorway" -> if (ramp) "motorway_link" else "motorway"
            "trunk", "primary" -> if (ramp) "link" else "trunk_primary"
            "secondary", "tertiary" -> if (ramp) "link" else "secondary_tertiary"
            "minor", "minor_construction" -> "minor"
            "service", "track" -> "service_track"
            "rail", "transit" -> return 7.0
            "path", "pedestrian" -> return 4.0
            else -> return null
        }
        // A motorway is one carriageway whatever its tag: the tag is left out where it goes without saying.
        return (if (oneway || cls == "motorway") RoadWidths.ONEWAY_WIDTH_M[key] else null) ?: RoadWidths.WIDTH_M[key]
    }

    fun slice(poly: List<LatLng>, cum: DoubleArray, from: Double, to: Double): List<LatLng> {
        val a = from.coerceIn(0.0, cum.last()); val b = to.coerceIn(a, cum.last())
        return buildList {
            add(RouteProjection.pointAt(poly, cum, a))
            for (i in poly.indices) if (cum[i] > a && cum[i] < b) add(poly[i])
            add(RouteProjection.pointAt(poly, cum, b))
        }
    }

    /** [bridge] as a deck when it crosses [window], a piece of the route starting [startM] along it; null when it runs along it or misses it. */
    fun deckOver(window: List<LatLng>, startM: Double, bridge: List<LatLng>, widthM: Double, level: Int): Deck? {
        val o = window[0]
        val ky = 111_320.0
        val kx = ky * Math.cos(Math.toRadians(o.lat))
        fun x(p: LatLng) = (p.lng - o.lng) * kx
        fun y(p: LatLng) = (p.lat - o.lat) * ky
        val on = bridge.count { b -> (1 until window.size).any { k -> toSegment(x(b), y(b), x(window[k - 1]), y(window[k - 1]), x(window[k]), y(window[k])) < 7.0 } }
        if (on >= bridge.size * 0.6) return null // the route's own bridge
        var along = startM
        for (k in 1 until window.size) {
            val ax = x(window[k - 1]); val ay = y(window[k - 1]); val ux = x(window[k]) - ax; val uy = y(window[k]) - ay
            for (j in 1 until bridge.size) {
                val px = x(bridge[j - 1]); val py = y(bridge[j - 1]); val vx = x(bridge[j]) - px; val vy = y(bridge[j]) - py
                val cross = ux * vy - uy * vx
                val both = Math.hypot(ux, uy) * Math.hypot(vx, vy)
                if (both < 1e-6 || Math.abs(cross) < both * Math.sin(Math.toRadians(MIN_ANGLE))) continue
                val t = ((px - ax) * vy - (py - ay) * vx) / cross
                val s = ((px - ax) * uy - (py - ay) * ux) / cross
                if (t in 0.0..1.0 && s in 0.0..1.0) {
                    val ring = widened(bridge, widthM, kx, ky) ?: return null
                    return Deck(Math.round((along + t * Math.hypot(ux, uy)) * 10) / 10.0, level, ring)
                }
            }
            along += Math.hypot(ux, uy)
        }
        return null
    }

    private fun toSegment(x: Double, y: Double, ax: Double, ay: Double, bx: Double, by: Double): Double {
        val dx = bx - ax; val dy = by - ay; val l2 = dx * dx + dy * dy
        val t = if (l2 > 0) (((x - ax) * dx + (y - ay) * dy) / l2).coerceIn(0.0, 1.0) else 0.0
        return Math.hypot(x - ax - t * dx, y - ay - t * dy)
    }

    /** [line] as a closed ring [widthM] wide. */
    fun widened(line: List<LatLng>, widthM: Double, kx: Double, ky: Double): List<LatLng>? {
        val left = beside(line, -widthM / 2, kx, ky) ?: return null
        val right = beside(line, widthM / 2, kx, ky) ?: return null
        return left + right.reversed() + left[0]
    }

    /** [line] moved [offsetM] to its right, with [kx] and [ky] meters in a degree; null when two points of it lie on each other. */
    fun beside(line: List<LatLng>, offsetM: Double, kx: Double, ky: Double): List<LatLng>? {
        val out = ArrayList<LatLng>(line.size)
        for (i in line.indices) {
            var nx = 0.0; var ny = 0.0
            for (j in intArrayOf(i - 1, i)) {
                if (j < 0 || j + 1 >= line.size) continue
                val dx = (line[j + 1].lng - line[j].lng) * kx; val dy = (line[j + 1].lat - line[j].lat) * ky
                val l = Math.hypot(dx, dy)
                if (l >= 0.01) { nx += dy / l; ny -= dx / l }
            }
            val l = Math.hypot(nx, ny)
            if (l < 0.01) return null
            out += LatLng(line[i].lat + ny / l * offsetM / ky, line[i].lng + nx / l * offsetM / kx)
        }
        return out
    }
}
