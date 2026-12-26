package app.vela.ui.map

import app.vela.core.model.LatLng
import app.vela.core.model.ManeuverType
import app.vela.core.model.distanceTo
import kotlinx.coroutines.flow.MutableStateFlow
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng as MLLatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point

/**
 * The leg a started transit trip is on (SPEC 8): its line (a walk's own geometry, a fetched walk route, or the straight
 * leg; a ride's track or stop chain), a ride's color and stops, and a walk's next turn with the street it enters.
 */
internal data class GoLeg(
    val line: List<LatLng>, val ride: Boolean = false, val colorHex: String? = null, val stops: List<LatLng> = emptyList(),
    val turn: LatLng? = null, val turnType: ManeuverType? = null, val street: String? = null,
)

/**
 * Hand-off from `MapViewModel` to the map for a started transit trip, as a process-wide holder like `TransitLayer`
 * (the map composable takes no new parameter). [leg] is non-null exactly while guidance runs; [following] is true
 * while the puck is on a walk leg, so the camera follows it.
 */
internal object TransitGoMap {
    val leg = MutableStateFlow<GoLeg?>(null)
    @Volatile var following = false
    @Volatile var stepKey = 0
    private var lastFollow: LatLng? = null
    private var lastStepKey = -1

    /** True when the follow camera should move: the first fix of a step, then every 4 m of travel. */
    fun followDue(me: LatLng?): Boolean {
        if (!following || me == null) return false
        val l = lastFollow
        return l == null || lastStepKey != stepKey || me.distanceTo(l) > FOLLOW_STEP_M
    }

    fun markFollowed(me: LatLng) { lastFollow = me; lastStepKey = stepKey }

    /** The stop layers this trip hid: only those come back when it ends, a layer that was off stays off. */
    internal val hiddenStops = HashSet<String>()

    private const val FOLLOW_STEP_M = 4.0
}

private const val GO_SRC = "vela-transit-go-src"
private const val GO_DOTS = "vela-transit-go-dots"
private const val GO_RIDE_CASING = "vela-transit-go-ride-casing"
private const val GO_RIDE = "vela-transit-go-ride"
private const val GO_STOPS = "vela-transit-go-stops"
private const val GO_CALLOUT = "vela-transit-go-callout"
private const val GO_ARROW_IMG = "vela-transit-go-arrow"
private const val GO_DOT_IMG = "vela-transit-go-dot"
private const val PREV_WALK = "vela-transit-prev-walk" // the preview's gray walk line, hidden while the blue dots draw
private val STOP_BADGE_LAYERS = listOf("vela-transit-stops", "vela-transit-stops-major", "poi_transit")
private const val GO_ZOOM = 16.5
// The walking dots, white ring included, and their spacing, as shares of the screen's width.
private const val DOT_WIDTH_FRACTION = 0.028f
private const val DOT_SPACING_FRACTION = 0.048f

/** Zoom to the puck and follow it; the padding the map already carries keeps it in the visible strip. */
internal fun followTransitGo(map: MapLibreMap, me: LatLng) {
    TransitGoMap.markFollowed(me)
    val z = maxOf(map.cameraPosition.zoom, GO_ZOOM)
    map.animateCamera(CameraUpdateFactory.newLatLngZoom(MLLatLng(me.lat, me.lng), z), 700)
}

/** Draws each new [TransitGoMap.leg] until the calling effect is cancelled (its keys changed). */
internal suspend fun runTransitGoMap(style: Style) {
    TransitGoMap.leg.collect { runCatching { ensureGoLeg(style, it) } }
}

/** How far the callout's up-arrow turns for a maneuver, degrees clockwise. */
internal fun goArrowRotation(t: ManeuverType?): Float = when (t) {
    ManeuverType.TURN_LEFT, ManeuverType.KEEP_LEFT, ManeuverType.FORK_LEFT -> -90f
    ManeuverType.SHARP_LEFT -> -135f
    ManeuverType.TURN_RIGHT, ManeuverType.KEEP_RIGHT, ManeuverType.FORK_RIGHT -> 90f
    ManeuverType.SHARP_RIGHT -> 135f
    ManeuverType.SLIGHT_LEFT -> -45f
    ManeuverType.SLIGHT_RIGHT -> 45f
    ManeuverType.UTURN -> 180f
    else -> 0f
}

private fun goBitmap(draw: (android.graphics.Canvas, android.graphics.Paint, Float) -> Unit): android.graphics.Bitmap {
    val s = 96
    val bmp = android.graphics.Bitmap.createBitmap(s, s, android.graphics.Bitmap.Config.ARGB_8888)
    bmp.density = android.util.DisplayMetrics.DENSITY_DEFAULT // MapLibre reads the bitmap density as the image's pixel ratio: 96 px is 96 dp here, so sizes below are plain dp
    draw(android.graphics.Canvas(bmp), android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG), s.toFloat())
    return bmp
}

/** The callout's arrow: a white up arrow on a blue disc, rotated per feature. */
private fun goArrowBitmap() = goBitmap { c, p, s ->
    p.color = android.graphics.Color.parseColor("#1A73E8")
    c.drawCircle(s / 2f, s / 2f, s / 2f, p)
    p.color = android.graphics.Color.WHITE
    val path = android.graphics.Path().apply {
        moveTo(s / 2f, s * 0.2f); lineTo(s * 0.74f, s * 0.52f); lineTo(s * 0.57f, s * 0.52f)
        lineTo(s * 0.57f, s * 0.8f); lineTo(s * 0.43f, s * 0.8f); lineTo(s * 0.43f, s * 0.52f)
        lineTo(s * 0.26f, s * 0.52f); close()
    }
    c.drawPath(path, p)
}

/** One walking dot: a blue disc inside a white ring. */
private fun goDotBitmap() = goBitmap { c, p, s ->
    p.color = android.graphics.Color.WHITE
    c.drawCircle(s / 2f, s / 2f, s / 2f, p)
    p.color = android.graphics.Color.parseColor("#2962FF")
    c.drawCircle(s / 2f, s / 2f, s / 2f - s * 0.1f, p)
}

/** Meters under one dp at the follow zoom ([GO_ZOOM]) and latitude, so a dot every [DOT_SPACING_FRACTION] of the width holds on the screen. */
private fun metersPerDp(lat: Double) = 78271.517 * Math.cos(Math.toRadians(lat)) / Math.pow(2.0, GO_ZOOM.toDouble())

/** Points along [line] every [spacingM] meters, the first at its start. */
internal fun goDotPoints(line: List<LatLng>, spacingM: Double): List<LatLng> {
    if (line.size < 2 || spacingM <= 0.0) return line
    val out = ArrayList<LatLng>()
    out += line.first()
    var next = spacingM
    var walked = 0.0
    for (i in 1 until line.size) {
        val a = line[i - 1]; val b = line[i]
        val seg = a.distanceTo(b)
        if (seg <= 0.0) continue
        while (next <= walked + seg) {
            val f = (next - walked) / seg
            out += LatLng(a.lat + (b.lat - a.lat) * f, a.lng + (b.lng - a.lng) * f)
            next += spacingM
        }
        walked += seg
    }
    return out
}

private fun setStopBadges(style: Style, hidden: Boolean) {
    if (hidden) STOP_BADGE_LAYERS.forEach { id ->
        val l = style.getLayer(id) ?: return@forEach
        if (l.visibility.value != Property.NONE) { l.setProperties(PropertyFactory.visibility(Property.NONE)); TransitGoMap.hiddenStops += id }
    } else {
        TransitGoMap.hiddenStops.forEach { style.getLayer(it)?.setProperties(PropertyFactory.visibility(Property.VISIBLE)) }
        TransitGoMap.hiddenStops.clear()
    }
}

private fun ensureGoLeg(style: Style, w: GoLeg?) {
    if (!style.isFullyLoaded) return
    // While guidance runs the preview's gray walk line gives way to the blue dots, and stop badges off this trip are hidden.
    style.getLayer(PREV_WALK)?.setProperties(PropertyFactory.lineOpacity(if (w == null) 1f else 0f))
    setStopBadges(style, w != null)
    if (w == null) { // no trip started: nothing to draw, and nothing is created until one is
        (style.getSource(GO_SRC) as? org.maplibre.android.style.sources.GeoJsonSource)?.setGeoJson(FeatureCollection.fromFeatures(emptyList<Feature>()))
        return
    }
    if (style.getSource(GO_SRC) == null) style.addSource(org.maplibre.android.style.sources.GeoJsonSource(GO_SRC, FeatureCollection.fromFeatures(emptyList<Feature>())))
    if (style.getLayer(GO_DOTS) == null) {
        val dm = android.content.res.Resources.getSystem().displayMetrics
        val widthDp = dm.widthPixels / dm.density
        style.addImage(GO_DOT_IMG, goDotBitmap())
        style.addImage(GO_ARROW_IMG, goArrowBitmap())
        val dots = SymbolLayer(GO_DOTS, GO_SRC).apply {
            setFilter(Expression.eq(Expression.get("kind"), Expression.literal("dot")))
            setProperties(
                PropertyFactory.iconImage(GO_DOT_IMG),
                PropertyFactory.iconSize(widthDp * DOT_WIDTH_FRACTION / 96f),
                PropertyFactory.iconAllowOverlap(true), PropertyFactory.iconIgnorePlacement(true),
            )
        }
        val casing = LineLayer(GO_RIDE_CASING, GO_SRC).apply {
            setFilter(Expression.eq(Expression.get("kind"), Expression.literal("ride")))
            setProperties(
                PropertyFactory.lineColor("#FFFFFF"), PropertyFactory.lineCap(Property.LINE_CAP_ROUND), PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
                PropertyFactory.lineWidth(Expression.interpolate(Expression.linear(), Expression.zoom(), Expression.stop(10f, 7f), Expression.stop(16f, 12f))),
            )
        }
        val ride = LineLayer(GO_RIDE, GO_SRC).apply {
            setFilter(Expression.eq(Expression.get("kind"), Expression.literal("ride")))
            setProperties(
                PropertyFactory.lineColor(Expression.toColor(Expression.get("c"))), PropertyFactory.lineCap(Property.LINE_CAP_ROUND), PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
                PropertyFactory.lineWidth(Expression.interpolate(Expression.linear(), Expression.zoom(), Expression.stop(10f, 5f), Expression.stop(16f, 9f))),
            )
        }
        val stops = CircleLayer(GO_STOPS, GO_SRC).apply {
            setFilter(Expression.eq(Expression.get("kind"), Expression.literal("stop")))
            setProperties(
                PropertyFactory.circleRadius(Expression.interpolate(Expression.linear(), Expression.zoom(), Expression.stop(10f, 2.5f), Expression.stop(16f, 4.5f))),
                PropertyFactory.circleColor("#FFFFFF"), PropertyFactory.circleStrokeColor(Expression.toColor(Expression.get("c"))), PropertyFactory.circleStrokeWidth(2f),
            )
        }
        val callout = SymbolLayer(GO_CALLOUT, GO_SRC).apply {
            setFilter(Expression.eq(Expression.get("kind"), Expression.literal("turn")))
            setProperties(
                PropertyFactory.iconImage(GO_ARROW_IMG), PropertyFactory.iconRotate(Expression.get("rot")),
                PropertyFactory.iconSize(0.2f), PropertyFactory.iconAllowOverlap(true), PropertyFactory.iconIgnorePlacement(true),
                PropertyFactory.textField(Expression.get("t")),
                PropertyFactory.textFont(arrayOf("Noto Sans Bold")),
                PropertyFactory.textSize(14f),
                PropertyFactory.textColor("#FFFFFF"),
                PropertyFactory.textHaloColor("#1A73E8"),
                PropertyFactory.textHaloWidth(6f),
                PropertyFactory.textAnchor(Property.TEXT_ANCHOR_TOP),
                PropertyFactory.textOffset(arrayOf(0f, 1.3f)),
                PropertyFactory.textMaxWidth(9f),
                PropertyFactory.textAllowOverlap(true),
                PropertyFactory.textIgnorePlacement(true),
            )
        }
        val belowId = if (style.getLayer("vela-route") != null) "vela-route" else null
        for (l in listOf(casing, ride, stops, dots, callout)) if (belowId != null) style.addLayerBelow(l, belowId) else style.addLayer(l)
    }
    val feats = ArrayList<Feature>()
    val color = w.colorHex?.takeIf { it.startsWith("#") } ?: "#1A73E8"
    if (w.line.size >= 2 && w.ride) {
        feats += Feature.fromGeometry(LineString.fromLngLats(w.line.map { Point.fromLngLat(it.lng, it.lat) }))
            .apply { addStringProperty("kind", "ride"); addStringProperty("c", color) }
    } else if (w.line.size >= 2) {
        val dm = android.content.res.Resources.getSystem().displayMetrics
        val spacingM = dm.widthPixels / dm.density * DOT_SPACING_FRACTION * metersPerDp(w.line.first().lat)
        goDotPoints(w.line, spacingM).forEach { p ->
            feats += Feature.fromGeometry(Point.fromLngLat(p.lng, p.lat)).apply { addStringProperty("kind", "dot") }
        }
    }
    w.stops.forEach { s ->
        feats += Feature.fromGeometry(Point.fromLngLat(s.lng, s.lat)).apply { addStringProperty("kind", "stop"); addStringProperty("c", color) }
    }
    if (w.turn != null) {
        feats += Feature.fromGeometry(Point.fromLngLat(w.turn.lng, w.turn.lat)).apply {
            addStringProperty("kind", "turn")
            addNumberProperty("rot", goArrowRotation(w.turnType))
            addStringProperty("t", w.street?.takeIf { it.isNotBlank() } ?: "")
        }
    }
    (style.getSource(GO_SRC) as? org.maplibre.android.style.sources.GeoJsonSource)?.setGeoJson(FeatureCollection.fromFeatures(feats))
}
