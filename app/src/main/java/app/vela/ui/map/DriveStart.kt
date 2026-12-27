package app.vela.ui.map

import androidx.compose.runtime.mutableStateOf
import app.vela.core.model.LatLng
import app.vela.core.model.distanceTo
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.Point

/**
 * The start of a drive: the plain arrow is the walk's dot on its breathing disc until the car has
 * driven a while, a gray disc stays where the route began, and small dots lead to it from where the phone stood beside the
 * road. Once the arrow is there it stays, at every later stop too.
 */
internal object DriveStart {
    /** How far the car goes before the dot turns into the arrow. */
    const val ARROW_AT_M = 60.0
    /** A GPS that measured its own course knows the heading, so the arrow comes this soon. */
    const val ARROW_WITH_COURSE_M = 10.0
    /** A phone this far from the route's first point is resuming a drive, not starting one: the arrow at once. */
    private const val RESUMED_M = 200.0
    /** The gray disc shows once the puck is this far from the route's start. */
    private const val LEFT_START_M = 15.0
    private const val LINK_MIN_M = 6.0
    private const val LINK_STEP_M = 4.0
    private const val SRC = "vela-nav-drivestart-src"
    const val LAYER = "vela-nav-drivestart"
    private const val MARK = "mark"

    /** True once the dot has become the arrow. */
    val moved = mutableStateOf(false)
    /** The newest fix measured its own course while the car was rolling ([measuredCourse]). */
    @Volatile var course = false

    /** A course the receiver measured carries its accuracy; one worked out from two positions does not. */
    fun measuredCourse(hasBearing: Boolean, hasBearingAccuracy: Boolean, speedMps: Float): Boolean =
        hasBearing && hasBearingAccuracy && speedMps > 2f

    private var at: LatLng? = null // the route's first point; a reroute does not move it
    private var from: LatLng? = null // where the phone was
    internal var phone: LatLng? = null // the same, when it stood beside the road
        private set
    private var drawnOn: Style? = null
    private var drawnMark = false

    fun begin(route: List<LatLng>, fix: LatLng?) {
        if (at != null || route.size < 2) return
        val first = route[0]
        at = first
        from = fix ?: first
        val d = fix?.distanceTo(first) ?: 0.0
        moved.value = d > RESUMED_M
        phone = fix?.takeIf { d in LINK_MIN_M..RESUMED_M && beside(it, first, route[1], d) }
    }

    /** Beside or behind the route's first point, not farther along the road: at least 60 degrees off its first stretch. */
    private fun beside(p: LatLng, first: LatLng, next: LatLng, d: Double): Boolean {
        val kx = 111_320.0 * Math.cos(Math.toRadians(first.lat))
        val sx = (next.lng - first.lng) * kx
        val sy = (next.lat - first.lat) * 111_320.0
        val along = ((p.lng - first.lng) * kx * sx + (p.lat - first.lat) * 111_320.0 * sy) / Math.hypot(sx, sy).coerceAtLeast(0.1)
        return along < d * 0.5
    }

    /** The puck stands at [p]: decides dot or arrow, and returns whether it has left the start, so the gray disc shows. */
    fun track(p: LatLng): Boolean {
        val f = from ?: return false
        if (!moved.value && p.distanceTo(f) >= (if (course) ARROW_WITH_COURSE_M else ARROW_AT_M)) moved.value = true
        return at?.let { p.distanceTo(it) > LEFT_START_M } == true
    }

    /** Every puck frame; touches the map only when the disc appears, or on a fresh style. */
    fun onPuck(style: Style, p: LatLng) {
        val start = at ?: return
        val mark = track(p)
        if (drawnOn === style && drawnMark == mark || !style.isFullyLoaded) return
        drawnOn = style
        drawnMark = mark
        if (style.getSource(SRC) == null) style.addSource(GeoJsonSource(SRC))
        if (style.getLayer(LAYER) == null) {
            fun pick(disc: Expression, link: Expression) = Expression.switchCase(Expression.has(MARK), disc, link)
            val layer = CircleLayer(LAYER, SRC).withProperties(
                PropertyFactory.circleRadius(pick(Expression.literal(6f), Expression.literal(2.1f))),
                PropertyFactory.circleStrokeWidth(pick(Expression.literal(1.5f), Expression.literal(1.5f))),
                PropertyFactory.circleColor(pick(Expression.color(0xFFC0C0C0.toInt()), Expression.color(0xFF5D6167.toInt()))),
                PropertyFactory.circleStrokeColor(pick(Expression.color(0xFF777777.toInt()), Expression.color(0xFFFFFFFF.toInt()))),
                PropertyFactory.circlePitchAlignment(Property.CIRCLE_PITCH_ALIGNMENT_MAP),
                PropertyFactory.circlePitchScale(Property.CIRCLE_PITCH_SCALE_MAP),
            )
            val routeTop = style.layers.lastOrNull { it.id.startsWith("vela-route") && it !is SymbolLayer }?.id
            if (routeTop != null) style.addLayerAbove(layer, routeTop) else style.addLayer(layer)
        }
        val out = ArrayList<Feature>()
        phone?.let { ph ->
            val n = (ph.distanceTo(start) / LINK_STEP_M).toInt().coerceAtLeast(1)
            for (k in 0 until n) out += Feature.fromGeometry(Point.fromLngLat(ph.lng + (start.lng - ph.lng) * k / n, ph.lat + (start.lat - ph.lat) * k / n))
        }
        if (mark) out += Feature.fromGeometry(Point.fromLngLat(start.lng, start.lat)).apply { addBooleanProperty(MARK, true) }
        (style.getSource(SRC) as? GeoJsonSource)?.setGeoJson(FeatureCollection.fromFeatures(out))
    }

    /** The drive is over: the marks leave the map, and the next one starts with the dot again. */
    fun end(style: Style?) {
        at = null
        from = null
        phone = null
        moved.value = false
        if (drawnOn == null) return
        drawnOn = null
        runCatching { (style?.getSource(SRC) as? GeoJsonSource)?.setGeoJson(FeatureCollection.fromFeatures(emptyList<Feature>())) }
    }
}
