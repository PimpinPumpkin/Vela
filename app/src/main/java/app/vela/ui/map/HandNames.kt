package app.vela.ui.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.util.Log
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.res.ResourcesCompat
import app.vela.R
import app.vela.core.util.RoadNameShort
import app.vela.ui.AppVisibility
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.android.style.sources.VectorSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.MultiLineString
import org.maplibre.geojson.Point
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

internal const val HAND_NAMES_LAYER = "vela-hand-names"
private const val SRC = "vela-hand-names-src"

/** Which streets a drive's map moved by hand names at a zoom, and how many, as counted on Google
 *  Maps 26.44: only the largest close in, a few of every kind around zoom 14 (the streets by the
 *  route first, [nearFirst]), the main roads again farther out. */
internal data class NameBand(val classes: List<String>, val max: Int, val nearFirst: Boolean = false)

private val MAIN = listOf("trunk", "primary", "secondary")

internal fun nameBand(zoom: Double): NameBand = when {
    zoom >= 14.5 -> NameBand(MAIN, 9)
    zoom >= 13.5 -> NameBand(MAIN + "tertiary" + "minor", 18, nearFirst = true)
    else -> NameBand(MAIN, 13)
}

internal class NamedStreet(val name: String, val rank: Int, val lines: List<List<Pair<Float, Float>>>)

internal class NameSpot(val name: String, val x: Float, val y: Float, val angle: Float)

/**
 * Where the names stand, in screen px: each street once or twice, the second across the [route] from
 * the first, never on the route, inside [left], [top], [right], [bottom], none over another, at most
 * [max]; the larger streets and those nearest the route first. [dp] is the px of one dp.
 */
internal fun placeNames(
    streets: List<NamedStreet>, route: List<Pair<Float, Float>>,
    left: Float, top: Float, right: Float, bottom: Float, max: Int, dp: Float, nearFirst: Boolean = false,
    /** Boxes (center x, center y, half width, half height) no name may touch: the drive's buttons. */
    covered: List<FloatArray> = emptyList(),
): List<NameSpot> {
    val off = 30f * dp
    val beside = 80f * dp
    class Cand(val x: Float, val y: Float, val angle: Float, val away: Float, val side: Int)
    fun from(x: Float, y: Float): Pair<Float, Int> {
        var best = Float.MAX_VALUE
        var side = 1
        for (i in 0 until route.size - 1) {
            val (ax, ay) = route[i]
            val (bx, by) = route[i + 1]
            val dx = bx - ax
            val dy = by - ay
            val len = dx * dx + dy * dy
            val t = if (len == 0f) 0f else (((x - ax) * dx + (y - ay) * dy) / len).coerceIn(0f, 1f)
            val d = hypot(x - ax - t * dx, y - ay - t * dy)
            if (d < best) { best = d; side = if (dx * (y - ay) - dy * (x - ax) >= 0f) 1 else -1 }
        }
        return best to side
    }
    val found = streets.mapNotNull { s ->
        val cands = ArrayList<Cand>()
        for (line in s.lines) for (i in 0 until line.size - 1) {
            val (ax, ay) = line[i]
            val (bx, by) = line[i + 1]
            val length = hypot(bx - ax, by - ay)
            var angle = Math.toDegrees(atan2((by - ay).toDouble(), (bx - ax).toDouble())).toFloat()
            if (angle > 90f) angle -= 180f else if (angle <= -90f) angle += 180f
            val steps = (length / (20f * dp)).toInt().coerceAtLeast(1)
            for (k in 0 until steps) {
                val f = (k + 0.5f) / steps
                val x = ax + (bx - ax) * f
                val y = ay + (by - ay) * f
                if (x < left || x > right || y < top || y > bottom) continue
                val (away, side) = from(x, y)
                if (away >= off) cands += Cand(x, y, angle, away, side)
            }
        }
        if (cands.isEmpty()) null else s to cands.sortedBy { abs(it.away - beside) }
    }.sortedWith(
        if (nearFirst) compareBy({ it.second.minOf { c -> c.away } }, { it.first.rank })
        else compareBy({ it.first.rank }, { it.second.minOf { c -> c.away } }),
    )
    val out = ArrayList<NameSpot>()
    val boxes = ArrayList(covered)
    fun tryPlace(name: String, c: Cand): Boolean {
        // The label's box, turned with its street.
        val w = name.length * 6f * dp
        val h = 14f * dp
        val rad = Math.toRadians(c.angle.toDouble())
        val bw = (abs(cos(rad)) * w + abs(sin(rad)) * h).toFloat() / 2f + 3f * dp
        val bh = (abs(sin(rad)) * w + abs(cos(rad)) * h).toFloat() / 2f + 1f * dp
        if (boxes.any { abs(it[0] - c.x) < it[2] + bw && abs(it[1] - c.y) < it[3] + bh }) return false
        boxes += floatArrayOf(c.x, c.y, bw, bh)
        out += NameSpot(name, c.x, c.y, c.angle)
        return true
    }
    val firstSide = HashMap<String, Cand>()
    // Every street once before any street twice.
    for ((s, cands) in found) {
        if (out.size >= max) break
        cands.firstOrNull { tryPlace(s.name, it) }?.let { firstSide[s.name] = it }
    }
    for ((s, cands) in found) {
        if (out.size >= max) break
        val had = firstSide[s.name] ?: continue
        cands.firstOrNull { it.side != had.side && hypot(it.x - had.x, it.y - had.y) > beside * 1.5f && tryPlace(s.name, it) }
    }
    return out
}

/** What a drive's map shows beside its own when moved by hand ([on]) at [zoom]; off, the drive's
 *  own: from zoom 14 in, the name bubbles stay, as Google keeps its own; farther out they go and
 *  neighborhoods and road shields come. */
internal fun handLayers(style: Style, on: Boolean, zoom: Double, bubbles: List<String>) {
    val far = on && zoom < 14.0
    fun show(id: String, shown: Boolean) {
        style.getLayer(id)?.setProperties(PropertyFactory.visibility(if (shown) Property.VISIBLE else Property.NONE))
    }
    bubbles.forEach { show(it, !far) }
    listOf("label_other", "label_village", "highway-shield-non-us", "highway-shield-us-interstate", "road_shield_us", "highway_ref")
        .forEach { show(it, far) }
    style.getLayer(HAND_NAMES_LAYER)?.setProperties(PropertyFactory.visibility(if (on) Property.VISIBLE else Property.NONE))
}

/** The names, placed again when the camera has moved on and its zoom holds still; never per frame. */
@Composable
@androidx.annotation.DoNotInline
internal fun HandNamesEffect(
    map: MapLibreMap?, style: Style?, on: Boolean, driving: Boolean, route: List<app.vela.core.model.LatLng>,
    dark: Boolean, source: String?, bubbles: List<String>,
) {
    val context = LocalContext.current
    LaunchedEffect(map, style, on, driving, dark) {
        val m = map ?: return@LaunchedEffect
        val st = style ?: return@LaunchedEffect
        if (!on || !driving) {
            // A drive's end is the drive's own restore to make; a Re-center is this one.
            if (driving) runCatching { handLayers(st, false, 0.0, bubbles) }
            runCatching { st.getSourceAs<GeoJsonSource>(SRC)?.setGeoJson(FeatureCollection.fromFeatures(emptyList())) }
            return@LaunchedEffect
        }
        val d = context.resources.displayMetrics.density
        val font = runCatching { ResourcesCompat.getFont(context, R.font.google_sans_flex) }.getOrNull()
        var lastZoom = Double.NaN
        var doneZoom = Double.NaN
        var doneAt: LatLng? = null
        var doneMs = 0L
        var doneBearing = 0.0
        while (true) {
            AppVisibility.foreground.first { it }
            val cam = m.cameraPosition
            val at = cam.target
            val still = abs(cam.zoom - lastZoom) < 0.05 && android.os.SystemClock.uptimeMillis() - doneMs > 1_000
            lastZoom = cam.zoom
            val moved = doneAt == null || at == null || abs(cam.zoom - doneZoom) > 0.2 || abs((cam.bearing - doneBearing + 540.0) % 360.0 - 180.0) > 10.0 ||
                m.projection.toScreenLocation(doneAt!!).let { hypot(it.x - m.width / 2f, it.y - m.height / 2f) } > 120f * d
            if (still && moved && m.width > 0f) runCatching {
                handLayers(st, true, cam.zoom, bubbles)
                draw(m, st, source, route, dark, nameBand(cam.zoom), d, font)
                doneZoom = cam.zoom
                doneAt = at
                doneBearing = cam.bearing
                doneMs = android.os.SystemClock.uptimeMillis()
            }
            delay(400)
        }
    }
}

private fun imageId(name: String, dark: Boolean) = "vela-hand-name-" + (if (dark) "d-" else "l-") + name

/** A street's name as Google writes it: 11 dp in the app's face, a thin edge of the ground around it. */
private fun nameImage(name: String, dark: Boolean, d: Float, font: Typeface?): Bitmap {
    val ink = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        typeface = font ?: Typeface.DEFAULT
        textSize = 11f * d
        fontVariationSettings = "'wght' 500"
    }
    val edge = Paint(ink).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.2f * d
        strokeJoin = Paint.Join.ROUND
        color = if (dark) 0xFF1A1D23.toInt() else 0xFFFFFFFF.toInt()
    }
    ink.color = if (dark) 0xFFC4CCD7.toInt() else 0xFF3C4043.toInt()
    // Half the edge and a pixel: a wider blank border would hide neighbors placeNames had room for.
    val pad = edge.strokeWidth / 2 + 1f
    val w = ceil(ink.measureText(name) + 2 * pad).toInt()
    val h = ceil(ink.descent() - ink.ascent() + 2 * pad).toInt()
    return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also {
        val c = Canvas(it)
        c.drawText(name, pad, pad - ink.ascent(), edge)
        c.drawText(name, pad, pad - ink.ascent(), ink)
    }
}

private suspend fun draw(m: MapLibreMap, st: Style, source: String?, route: List<app.vela.core.model.LatLng>, dark: Boolean, band: NameBand, d: Float, font: Typeface?) {
    val src = source?.let { st.getSourceAs<VectorSource>(it) } ?: return
    val seen = m.projection.visibleRegion.latLngBounds
    val feats = src.querySourceFeatures(
        arrayOf("transportation_name"),
        // One stop a class: a list as a label is read as nothing, and the map's own code then fails.
        Expression.match(Expression.get("class"), Expression.literal(false), *band.classes.map { Expression.stop(it, true) }.toTypedArray()),
    )
    fun inView(lat: Double, lng: Double) =
        lat <= seen.latitudeNorth && lat >= seen.latitudeSouth && lng <= seen.longitudeEast && lng >= seen.longitudeWest
    fun px(lat: Double, lng: Double) = m.projection.toScreenLocation(LatLng(lat, lng)).let { it.x to it.y }
    val lines = HashMap<String, ArrayList<List<Pair<Float, Float>>>>()
    val ranks = HashMap<String, Int>()
    for (f in feats) {
        val name = (if (f.hasProperty("name:latin")) f.getStringProperty("name:latin") else f.getStringProperty("name")) ?: continue
        val parts = when (val g = f.geometry()) {
            is LineString -> listOf(g.coordinates())
            is MultiLineString -> g.coordinates()
            else -> continue
        }
        for (part in parts) {
            if (part.none { inView(it.latitude(), it.longitude()) }) continue
            val short = RoadNameShort.shorten(name)
            lines.getOrPut(short) { ArrayList() }.add(part.map { px(it.latitude(), it.longitude()) })
            val rank = band.classes.indexOf(f.getStringProperty("class"))
            ranks[short] = minOf(ranks[short] ?: rank, rank)
        }
    }
    // The route near the view, a point every few pixels at most.
    val onScreen = ArrayList<Pair<Float, Float>>()
    for ((i, p) in route.withIndex()) {
        val near = inView(p.lat, p.lng) || i > 0 && inView(route[i - 1].lat, route[i - 1].lng) || i + 1 < route.size && inView(route[i + 1].lat, route[i + 1].lng)
        if (near) onScreen += px(p.lat, p.lng)
    }
    val w = m.width.toFloat()
    val h = m.height.toFloat()
    val streets = lines.map { NamedStreet(it.key, ranks[it.key] ?: 0, it.value) }
    val spots = withContext(Dispatchers.Default) {
        // The button column lower right and Re-center lower left, over the bar.
        val buttons = listOf(
            floatArrayOf(w - 40f * d, h - 300f * d, 40f * d, 140f * d),
            floatArrayOf(90f * d, h - 190f * d, 90f * d, 45f * d),
        )
        placeNames(streets, onScreen, 8f * d, 170f * d, w - 8f * d, h - 170f * d, band.max, d, band.nearFirst, buttons)
    }
    // The style can be replaced while the names are being placed.
    if (!st.isFullyLoaded) return
    Log.d("VelaHandNames", "z=%.1f names=%d".format(m.cameraPosition.zoom, spots.size))
    for (name in spots.map { it.name }.toSet()) {
        val id = imageId(name, dark)
        if (st.getImage(id) == null) st.addImage(id, nameImage(name, dark, d, font))
    }
    if (st.getSource(SRC) == null) st.addSource(GeoJsonSource(SRC))
    if (st.getLayer(HAND_NAMES_LAYER) == null) {
        st.place(
            SymbolLayer(HAND_NAMES_LAYER, SRC).withProperties(
                PropertyFactory.iconImage(Expression.get("img")),
                PropertyFactory.iconRotate(Expression.get("angle")),
                PropertyFactory.iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_VIEWPORT),
                PropertyFactory.iconPitchAlignment(Property.ICON_PITCH_ALIGNMENT_VIEWPORT),
                // Under a place's or a neighborhood's name a street's gives way.
                PropertyFactory.iconAllowOverlap(false),
                PropertyFactory.iconPadding(0f),
            ),
            if (st.getLayer("highway-name-major") != null) MapLayerOrder.Slot.Above("highway-name-major") else MapLayerOrder.Slot.Top,
        )
    }
    st.getSourceAs<GeoJsonSource>(SRC)?.setGeoJson(
        FeatureCollection.fromFeatures(
            spots.map { s ->
                val at = m.projection.fromScreenLocation(android.graphics.PointF(s.x, s.y))
                Feature.fromGeometry(Point.fromLngLat(at.longitude, at.latitude)).apply {
                    addStringProperty("img", imageId(s.name, dark))
                    addNumberProperty("angle", s.angle)
                }
            },
        ),
    )
}
