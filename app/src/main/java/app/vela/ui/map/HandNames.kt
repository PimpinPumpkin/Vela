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
import kotlinx.coroutines.channels.Channel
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
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.sin

internal const val HAND_NAMES_LAYER = "vela-hand-names"
private const val SRC = "vela-hand-names-src"
internal const val HAND_PARKS_LAYER = "vela-hand-parks"

/** Which streets a drive's map moved by hand names at a zoom, and how many, as counted on Google
 *  Maps 26.44: only the largest close in, a few of every kind around zoom 14 (the streets by the
 *  route first, [nearFirst]), the main roads again farther out. */
internal data class NameBand(val classes: List<String>, val max: Int, val nearFirst: Boolean = false)

private val MAIN = listOf("trunk", "primary", "secondary")
private val ALL = MAIN + "tertiary" + "minor"

// One stop a class: a list as a label is read as nothing, and the map's own code then fails.
private val FILTER_MAIN: Expression by lazy {
    Expression.match(Expression.get("class"), Expression.literal(false), *MAIN.map { Expression.stop(it, true) }.toTypedArray())
}
private val FILTER_ALL: Expression by lazy {
    Expression.match(Expression.get("class"), Expression.literal(false), *ALL.map { Expression.stop(it, true) }.toTypedArray())
}

internal fun nameBand(zoom: Double): NameBand = when {
    zoom >= 14.5 -> NameBand(MAIN, 9)
    zoom >= 13.5 -> NameBand(ALL, 18, nearFirst = true)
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
    // Neighborhoods and quarters show while there is room for them; a quarter is only in the closest
    // tiles, which a view farther out than 14 does not load.
    listOf("label_other", "label_village").forEach { show(it, on && zoom < 15.0) }
    listOf("highway-shield-non-us", "highway-shield-us-interstate", "road_shield_us", "highway_ref").forEach { show(it, far) }
    show(HAND_NAMES_LAYER, on)
    show(HAND_PARKS_LAYER, on)
}

/** Park names from the basemap, which a drive draws nowhere else: its parks are points of class
 *  park, in the zoom 14 tiles only. */
private fun ensureParks(st: Style, source: String?, dark: Boolean) {
    if (source == null || st.getLayer(HAND_PARKS_LAYER) != null) return
    st.place(
        SymbolLayer(HAND_PARKS_LAYER, source).apply { sourceLayer = "poi"; minZoom = 14f }
            .withFilter(Expression.eq(Expression.get("class"), Expression.literal("park")))
            .withProperties(
                PropertyFactory.textField(Expression.coalesce(Expression.get("name:latin"), Expression.get("name"))),
                PropertyFactory.textFont(arrayOf("Noto Sans Regular")),
                PropertyFactory.textSize(11.5f),
                PropertyFactory.textMaxWidth(7f),
                PropertyFactory.textColor(if (dark) "#82b891" else "#188038"),
                PropertyFactory.textHaloColor(if (dark) "#1a1d23" else "#ffffff"),
                PropertyFactory.textHaloWidth(1f),
                PropertyFactory.textPadding(24f),
                PropertyFactory.symbolSortKey(Expression.get("rank")),
            ),
        if (st.getLayer("highway-name-major") != null) MapLayerOrder.Slot.Above("highway-name-major") else MapLayerOrder.Slot.Top,
    )
}

/** Projective screen transform fit from 4 ground points so feature projection runs off the main thread. */
internal class ScreenProjector private constructor(
    private val u0: Double,
    private val v0: Double,
    private val scale: Double,
    private val h: DoubleArray,
    private val inv: DoubleArray,
) {
    fun toScreen(lat: Double, lng: Double): Pair<Float, Float>? {
        val a = wrapDx(mercX(lng) - u0) / scale
        val b = (mercY(lat) - v0) / scale
        val den = h[6] * a + h[7] * b + 1.0
        if (den <= 1e-6) return null
        return ((h[0] * a + h[1] * b + h[2]) / den).toFloat() to ((h[3] * a + h[4] * b + h[5]) / den).toFloat()
    }

    fun toLatLng(x: Float, y: Float): Pair<Double, Double>? {
        val dx = x.toDouble()
        val dy = y.toDouble()
        val den = inv[6] * dx + inv[7] * dy + inv[8]
        if (abs(den) <= 1e-12) return null
        val a = (inv[0] * dx + inv[1] * dy + inv[2]) / den
        val b = (inv[3] * dx + inv[4] * dy + inv[5]) / den
        val u = ((u0 + a * scale) % 1.0 + 1.0) % 1.0
        val v = (v0 + b * scale).coerceIn(1e-6, 1.0 - 1e-6)
        val lng = u * 360.0 - 180.0
        val lat = Math.toDegrees(2.0 * atan(exp((0.5 - v) * 2.0 * PI)) - PI / 2.0)
        return lat to lng
    }

    companion object {
        private fun mercX(lng: Double) = (lng + 180.0) / 360.0
        private fun mercY(lat: Double): Double {
            val s = sin(Math.toRadians(lat.coerceIn(-85.0511, 85.0511)))
            return 0.5 - ln((1.0 + s) / (1.0 - s)) / (4.0 * PI)
        }
        private fun wrapDx(du: Double) = when {
            du > 0.5 -> du - 1.0
            du < -0.5 -> du + 1.0
            else -> du
        }

        internal fun fit(
            ground: Array<Pair<Double, Double>>,
            screen: Array<Pair<Float, Float>>,
        ): ScreenProjector? {
            if (ground.size != 4 || screen.size != 4) return null
            val u0 = mercX(ground[0].second)
            val v0 = mercY(ground[0].first)
            val du = DoubleArray(4) { wrapDx(mercX(ground[it].second) - u0) }
            val dv = DoubleArray(4) { mercY(ground[it].first) - v0 }
            val scale = maxOf(
                abs(du[1]), abs(du[2]), abs(du[3]),
                abs(dv[1]), abs(dv[2]), abs(dv[3]),
            )
            if (scale <= 1e-12) return null
            val mat = Array(8) { DoubleArray(9) }
            for (i in 0 until 4) {
                val a = du[i] / scale
                val b = dv[i] / scale
                val x = screen[i].first.toDouble()
                val y = screen[i].second.toDouble()
                val r0 = mat[2 * i]
                r0[0] = a; r0[1] = b; r0[2] = 1.0; r0[6] = -x * a; r0[7] = -x * b; r0[8] = x
                val r1 = mat[2 * i + 1]
                r1[3] = a; r1[4] = b; r1[5] = 1.0; r1[6] = -y * a; r1[7] = -y * b; r1[8] = y
            }
            for (col in 0 until 8) {
                var piv = col
                for (r in col + 1 until 8) if (abs(mat[r][col]) > abs(mat[piv][col])) piv = r
                if (abs(mat[piv][col]) < 1e-12) return null
                if (piv != col) { val t = mat[col]; mat[col] = mat[piv]; mat[piv] = t }
                val div = mat[col][col]
                for (c in col until 9) mat[col][c] /= div
                for (r in 0 until 8) if (r != col) {
                    val f = mat[r][col]
                    if (f != 0.0) for (c in col until 9) mat[r][c] -= f * mat[col][c]
                }
            }
            val h = DoubleArray(8) { mat[it][8] }
            // Inverse of 3x3 matrix [h0 h1 h2; h3 h4 h5; h6 h7 1].
            val c00 = h[4] - h[5] * h[7]
            val c01 = h[2] * h[7] - h[1]
            val c02 = h[1] * h[5] - h[2] * h[4]
            val c10 = h[5] * h[6] - h[3]
            val c11 = h[0] - h[2] * h[6]
            val c12 = h[2] * h[3] - h[0] * h[5]
            val c20 = h[3] * h[7] - h[4] * h[6]
            val c21 = h[1] * h[6] - h[0] * h[7]
            val c22 = h[0] * h[4] - h[1] * h[3]
            val det = h[0] * c00 + h[1] * c10 + h[2] * c20
            if (abs(det) < 1e-12) return null
            val inv = doubleArrayOf(c00 / det, c01 / det, c02 / det, c10 / det, c11 / det, c12 / det, c20 / det, c21 / det, c22 / det)
            return ScreenProjector(u0, v0, scale, h, inv)
        }

        fun fromMap(m: MapLibreMap, w: Float, h: Float): ScreenProjector? {
            val pts = arrayOf(
                0.2f * w to 0.2f * h,
                0.8f * w to 0.2f * h,
                0.2f * w to 0.8f * h,
                0.8f * w to 0.8f * h,
            )
            val ground = Array(4) {
                val ll = m.projection.fromScreenLocation(android.graphics.PointF(pts[it].first, pts[it].second))
                ll.latitude to ll.longitude
            }
            return fit(ground, pts)
        }
    }
}

/** The names, placed again only once the camera rests after moving on; never while panning or pinching. */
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
        val font = withContext(Dispatchers.IO) {
            runCatching { ResourcesCompat.getFont(context, R.font.google_sans_flex) }.getOrNull()
        }
        val idle = Channel<Unit>(Channel.CONFLATED)
        var moving = false
        val onStart = MapLibreMap.OnCameraMoveStartedListener { moving = true }
        val onIdle = MapLibreMap.OnCameraIdleListener {
            moving = false
            idle.trySend(Unit)
        }
        m.addOnCameraMoveStartedListener(onStart)
        m.addOnCameraIdleListener(onIdle)
        try {
            val addedImages = HashSet<String>()
            var appliedBand = -1 // bit 0 = far (< 14), bit 1 = neigh (< 15)
            var doneZoom = Double.NaN
            var doneAt: LatLng? = null
            var doneMs = 0L
            var doneBearing = 0.0
            idle.trySend(Unit)
            for (ignored in idle) {
                AppVisibility.foreground.first { it }
                val before = m.cameraPosition
                delay(400)
                if (moving) continue
                val after = m.cameraPosition
                if (abs(after.zoom - before.zoom) > 0.02 || after.target != before.target ||
                    abs((after.bearing - before.bearing + 540.0) % 360.0 - 180.0) > 0.5
                ) continue
                val wait = 1_000L - (android.os.SystemClock.uptimeMillis() - doneMs)
                if (doneAt != null && wait > 0L) {
                    delay(wait)
                    if (moving) continue
                }
                val cam = m.cameraPosition
                val at = cam.target
                val moved = doneAt == null || at == null || abs(cam.zoom - doneZoom) > 0.2 ||
                    abs((cam.bearing - doneBearing + 540.0) % 360.0 - 180.0) > 10.0 ||
                    m.projection.toScreenLocation(doneAt).let { hypot(it.x - m.width / 2f, it.y - m.height / 2f) } > 120f * d
                if (!moved || m.width <= 0f || !st.isFullyLoaded) continue
                runCatching {
                    ensureParks(st, source, dark)
                    val bandKey = (if (cam.zoom < 14.0) 1 else 0) or (if (cam.zoom < 15.0) 2 else 0)
                    if (bandKey != appliedBand) {
                        handLayers(st, true, cam.zoom, bubbles)
                        appliedBand = bandKey
                    }
                    if (draw(m, st, source, route, dark, nameBand(cam.zoom), d, font, addedImages) { moving }) {
                        doneZoom = cam.zoom
                        doneAt = at
                        doneBearing = cam.bearing
                        doneMs = android.os.SystemClock.uptimeMillis()
                    }
                }
            }
        } finally {
            m.removeOnCameraMoveStartedListener(onStart)
            m.removeOnCameraIdleListener(onIdle)
            idle.close()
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

private suspend fun draw(
    m: MapLibreMap, st: Style, source: String?, route: List<app.vela.core.model.LatLng>,
    dark: Boolean, band: NameBand, d: Float, font: Typeface?,
    addedImages: MutableSet<String>, isMoving: () -> Boolean,
): Boolean {
    val t0 = android.os.SystemClock.uptimeMillis()
    val src = source?.let { st.getSourceAs<VectorSource>(it) } ?: return false
    val w = m.width.toFloat()
    val h = m.height.toFloat()
    val seen = m.projection.visibleRegion.latLngBounds
    val proj = ScreenProjector.fromMap(m, w, h) ?: return false
    val feats = src.querySourceFeatures(
        arrayOf("transportation_name"),
        if (band.nearFirst) FILTER_ALL else FILTER_MAIN,
    )
    val queried = android.os.SystemClock.uptimeMillis() - t0
    val known = addedImages.toSet()
    val built = withContext(Dispatchers.Default) {
        fun inView(lat: Double, lng: Double) =
            lat <= seen.latitudeNorth && lat >= seen.latitudeSouth && lng <= seen.longitudeEast && lng >= seen.longitudeWest
        val lines = HashMap<String, ArrayList<List<Pair<Float, Float>>>>()
        val ranks = HashMap<String, Int>()
        for (f in feats) {
            val name = (if (f.hasProperty("name:latin")) f.getStringProperty("name:latin") else f.getStringProperty("name")) ?: continue
            val parts = when (val g = f.geometry()) {
                is LineString -> listOf(g.coordinates())
                is MultiLineString -> g.coordinates()
                else -> continue
            }
            val cls = f.getStringProperty("class")
            val rank = band.classes.indexOf(cls).let { if (it < 0) band.classes.size else it }
            for (part in parts) {
                if (part.none { inView(it.latitude(), it.longitude()) }) continue
                val pts = part.mapNotNull { proj.toScreen(it.latitude(), it.longitude()) }
                if (pts.size < 2) continue
                val short = RoadNameShort.shorten(name)
                lines.getOrPut(short) { ArrayList() }.add(pts)
                ranks[short] = minOf(ranks[short] ?: rank, rank)
            }
        }
        val onScreen = ArrayList<Pair<Float, Float>>()
        for ((i, p) in route.withIndex()) {
            val near = inView(p.lat, p.lng) || i > 0 && inView(route[i - 1].lat, route[i - 1].lng) ||
                i + 1 < route.size && inView(route[i + 1].lat, route[i + 1].lng)
            if (near) proj.toScreen(p.lat, p.lng)?.let { onScreen += it }
        }
        val streets = lines.map { NamedStreet(it.key, ranks[it.key] ?: 0, it.value) }
        // The button column lower right and Re-center lower left, over the bar.
        val buttons = listOf(
            floatArrayOf(w - 40f * d, h - 300f * d, 40f * d, 140f * d),
            floatArrayOf(90f * d, h - 190f * d, 90f * d, 45f * d),
        )
        val spots = placeNames(streets, onScreen, 8f * d, 170f * d, w - 8f * d, h - 170f * d, band.max, d, band.nearFirst, buttons)
        val newBitmaps = HashMap<String, Bitmap>()
        for (name in spots.map { it.name }.toSet()) {
            val id = imageId(name, dark)
            if (id !in known) newBitmaps[id] = nameImage(name, dark, d, font)
        }
        val features = spots.mapNotNull { s ->
            val (lat, lng) = proj.toLatLng(s.x, s.y) ?: return@mapNotNull null
            Feature.fromGeometry(Point.fromLngLat(lng, lat)).apply {
                addStringProperty("img", imageId(s.name, dark))
                addNumberProperty("angle", s.angle)
            }
        }
        Triple(spots.size, newBitmaps, FeatureCollection.fromFeatures(features))
    }
    // The style can be replaced or a new gesture can start while the names are being placed.
    if (!st.isFullyLoaded || isMoving()) {
        built.second.values.forEach { it.recycle() }
        return false
    }
    val (count, newBitmaps, fc) = built
    Log.d("VelaHandNames", "z=%.1f names=%d features=%d query=%dms".format(m.cameraPosition.zoom, count, feats.size, queried))
    if (newBitmaps.isNotEmpty()) {
        st.addImages(newBitmaps)
        addedImages.addAll(newBitmaps.keys)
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
    st.getSourceAs<GeoJsonSource>(SRC)?.setGeoJson(fc)
    return true
}
