package app.vela.ui.map

import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Color
import android.util.Log
import app.vela.core.data.PaintedRoads
import app.vela.core.roadsurface.RoadSurface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.BackgroundLayer
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.Layer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.sources.GeoJsonSource
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.round

/**
 * The streets of the browse map as pavement up close, from [MIN_ZOOM]: one outline with rounded curbs at the corners and a sidewalk beside it,
 * made on the phone from the streets the paint already holds ([RoadSurface]). It lies on the map's road lines, which get narrower under it
 * ([RoadWidths.UNDER_PAVEMENT_M]), and under the paint and the bridges. One window a little larger than the screen is made at a time.
 */
internal object PavementLayer {
    private const val SRC = "vela-pavement-src"
    private const val IMG = "vela-pavement-dots"
    private const val TAG = "VelaPavement"
    const val MIN_ZOOM = 16.5f
    /** The loop makes it from here on, so it stands when the zoom is reached. */
    const val FROM_ZOOM = MIN_ZOOM - 0.3
    private const val DOTS_ZOOM = 18.5f
    /** What the window has past the screen's corners: this much, or 40 percent of the way to them. */
    private const val MARGIN_M = 30.0
    /** 300,000 cells: a window at z17.5 takes under 150 ms on a slow phone. */
    private const val MAX_CELLS = 300_000

    /** Whether the pavement is on the map. */
    var drawn = false
        private set
    private var builtWays: List<PaintedRoads.Way>? = null
    private var builtLat = 0.0
    private var builtLng = 0.0
    private var builtZoom = 0.0
    private var keepM = 0.0

    fun clear(style: Style) {
        builtWays = null
        if (!drawn) return
        drawn = false
        MapLayerOrder.PAVEMENT.forEach { runCatching { style.removeLayer(it) } }
        style.emptyKeepingGeoJson(SRC)
        widenStreets(StyleHost(style))
        PaintedRoadsLayer.showSurface(style, true)
    }

    /** The pavement of [ways] for the camera. Made again when the streets changed or the map moved most of the margin or half a zoom. */
    suspend fun update(style: Style, ways: List<PaintedRoads.Way>, zoom: Double, lat: Double, lng: Double, dark: Boolean, rest: suspend () -> Unit) {
        // The other looks have road lines and colors of their own, which the pavement would not fit.
        if (zoom < FROM_ZOOM || ways.isEmpty() || style.getLayer(MapGround.FAR_LAYER) == null) return clear(style)
        val moved = hypot((lat - builtLat) * 110_540.0, (lng - builtLng) * 111_320.0 * cos(Math.toRadians(lat)))
        if (builtWays === ways && moved < keepM && abs(zoom - builtZoom) < 0.5) return
        val win = window(zoom, lat, lng)
        val t0 = System.nanoTime()
        val json = withContext(Dispatchers.Default) { StreetPaintFeed.aside { RoadSurface.build(ways, win)?.toGeoJson() } }
        Log.i(TAG, "${ways.size} ways, window ${(2 * win.halfX).toInt()} m: ${(System.nanoTime() - t0) / 1_000_000} ms, ${(json?.length ?: 0) / 1024} KB")
        rest()
        if (json == null) clear(style) else {
            if (!drawn || style.getLayer(MapLayerOrder.PAVEMENT[2]) == null) install(style, dark)
            style.getSourceAs<GeoJsonSource>(SRC)?.setGeoJson(json)
        }
        builtWays = ways; builtLat = lat; builtLng = lng; builtZoom = zoom
        keepM = 0.6 * maxOf(MARGIN_M, win.halfX * 0.4 / 1.4) // the screen is still inside
    }

    private fun window(zoom: Double, lat: Double, lng: Double): RoadSurface.Window {
        val dm = Resources.getSystem().displayMetrics
        val mPerDp = 78271.517 * cos(Math.toRadians(lat)) / 2.0.pow(zoom)
        val diagonal = 0.5 * hypot(dm.widthPixels / dm.density.toDouble(), dm.heightPixels / dm.density.toDouble()) * mPerDp
        val half = diagonal + maxOf(MARGIN_M, 0.4 * diagonal)
        return RoadSurface.Window(lat, lng, half, half, RoadSurface.cellFor(4 * half * half, MAX_CELLS))
    }

    private val fade: Expression get() = Expression.interpolate(Expression.linear(), Expression.zoom(), Expression.stop(MIN_ZOOM, 0f), Expression.stop(MIN_ZOOM + 0.4f, 1f))

    /** Behind the paint's [StreetVeil], or at each layer's own strength. */
    fun veil(style: Style, on: Boolean) = MapLayerOrder.PAVEMENT.forEachIndexed { i, id -> style.getLayer(id)?.let { StreetVeil.set(it, on, if (i == 1) null else fade) } }

    private fun install(style: Style, dark: Boolean) {
        val ids = MapLayerOrder.PAVEMENT
        ids.forEach { runCatching { style.removeLayer(it) } }
        style.ensureEmptyGeoJson(SRC)
        // A look with one flat road color (Classic, AMOLED) keeps it, on its own ground.
        val flat = PaintedRoadsLayer.flatRoad(style)
        val ground = if (flat == null) null else ((style.getLayer("background") as? BackgroundLayer)?.backgroundColor?.takeIf { it.isValue }?.value as? String)
            ?.let { c -> runCatching { org.maplibre.android.utils.ColorUtils.rgbaToColor(c) }.getOrNull() ?: runCatching { Color.parseColor(c) }.getOrNull() }
        val sidewalk = ground ?: if (dark) Color.parseColor(DarkGround.LAND) else Color.WHITE
        val dot = if (dark) Color.parseColor(DarkGround.PLAZA) else Color.rgb(235, 237, 239)
        style.addImage(IMG, dots(Resources.getSystem().displayMetrics.density, sidewalk, if (ground != null) sidewalk else dot))
        val street = if (flat != null) Expression.color(flat) else if (dark) Ramps.color(DarkGround.STREET) else Ramps.expression(LightGround.STREET)
        val freeway = if (flat != null) Expression.color(flat) else Ramps.color(if (dark) DarkGround.HIGHWAY else LightGround.MOTORWAY.last().second)
        // By night the curb is a hairline near black; by day the road meets the white sidewalk with none, and the line only smooths the edge.
        val curb = if (flat == null && dark) Ramps.color(DarkGround.EDGE_STREET) else street
        val freewayCurb = if (flat == null && dark) Ramps.color(DarkGround.EDGE_HIGHWAY) else freeway
        val curbWidth = if (dark) Expression.literal(0.6f) else
            Expression.interpolate(Expression.linear(), Expression.zoom(), Expression.stop(16, 0.5f), Expression.stop(19, 0.85f), Expression.stop(22, 1.4f))
        val fade = fade
        fun kind(k: String) = Expression.eq(Expression.get("k"), Expression.literal(k))
        val onFreeway = Expression.all(kind("surface"), Expression.eq(Expression.get("fwy"), Expression.literal(true)))
        fun fill(id: String, which: Expression, color: Expression) = FillLayer(id, SRC).withFilter(which)
            .withProperties(PropertyFactory.fillColor(color), PropertyFactory.fillOpacity(fade), PropertyFactory.fillAntialias(true))
        fun line(id: String, which: Expression, color: Expression) = LineLayer(id, SRC).withFilter(which)
            .withProperties(PropertyFactory.lineColor(color), PropertyFactory.lineWidth(curbWidth), PropertyFactory.lineOpacity(fade))
        val layers: List<Layer> = listOf(
            fill(ids[0], kind("sidewalk"), Expression.color(sidewalk)).apply { maxZoom = DOTS_ZOOM },
            FillLayer(ids[1], SRC).withFilter(kind("sidewalk")).withProperties(PropertyFactory.fillPattern(IMG)),
            fill(ids[2], kind("surface"), street), line(ids[3], kind("surface"), curb),
            fill(ids[4], onFreeway, freeway), line(ids[5], onFreeway, freewayCurb),
        )
        var slot = MapLayerOrder.pavement(StyleStack(style))
        for (l in layers) {
            l.minZoom = if (l.id == ids[1]) DOTS_ZOOM else MIN_ZOOM
            style.place(l, slot)
            slot = MapLayerOrder.Slot.Above(l.id)
        }
        drawn = true
        widenStreets(StyleHost(style), paved = true)
        PaintedRoadsLayer.showSurface(style, false)
    }

    /** The sidewalk's dots, 1.7 dp across and 4 dp apart, each second row half a step on. The tile is a whole number of pixels wide and two rows high. */
    private fun dots(density: Float, ground: Int, dot: Int): Bitmap {
        val steps = (1..8).firstOrNull { abs(it * 4f * density - round(it * 4f * density)) < 0.05f } ?: 1
        val w = round(steps * 4f * density).toInt().coerceAtLeast(2)
        val step = w.toFloat() / steps
        val h = round(2 * step).toInt().coerceAtLeast(2)
        val px = IntArray(w * h) { i ->
            val x = i % w + 0.5f; val y = i / w + 0.5f
            var cover = 0f
            for (row in -1..2) for (k in -1..steps) {
                val cx = step / 2 + (if (row % 2 != 0) step / 2 else 0f) + k * step
                cover = maxOf(cover, (0.85f * density - hypot(x - cx, y - (step / 2 + row * step)) + 0.5f).coerceIn(0f, 1f))
            }
            androidx.core.graphics.ColorUtils.blendARGB(ground, dot, cover)
        }
        return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888).apply { this.density = round(w / (steps * 4f) * 160f).toInt() }
    }
}
