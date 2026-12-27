package app.vela.ui.map

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import app.vela.core.traffic.TrafficIncidents
import app.vela.core.traffic.TrafficLines
import app.vela.core.traffic.TrafficPicture
import app.vela.offline.TrafficTiles
import java.lang.ref.WeakReference
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.expressions.Expression.*
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.layers.TransitionOptions
import org.maplibre.android.style.sources.TileSet
import org.maplibre.android.style.sources.VectorSource

internal object TrafficLayers {
    const val EDGE = "vela-traffic-edge"
    const val INCIDENTS = "vela-traffic-incidents"
    private const val SRC = "vela-traffic-lines-src"

    // New roads fade in on separate odd and even layers while the preceding level is visible.
    internal val LINES = listOf(MapLayerOrder.TRAFFIC, "vela-traffic-even", "vela-traffic-odd")
    internal val EDGES = listOf(EDGE, "vela-traffic-even-edge", "vela-traffic-odd-edge")

    // A small increase per zoom keeps replacement tiles close to the overzoomed widths.
    private val WIDTH_Z12 = floatArrayOf(2.9f, 2.6f, 2.1f, 1.8f, 1.5f, 1.2f)
    internal const val STEP_DP = 0.3f
    private const val EDGE_DP = 0.7f

    private const val ASIDE = 0.68f
    private const val ASIDE_ONE_WAY = 0.58f

    private const val ONE_WAY_ON_LINE = 16

    private class Look(val fill: IntArray, val edge: IntArray)
    private val LIGHT = Look(
        intArrayOf(0xff16e098.toInt(), 0xffffcf43.toInt(), 0xfff34d41.toInt(), 0xffa82626.toInt()),
        intArrayOf(0xff049c65.toInt(), 0xffe3a81a.toInt(), 0xffb3342b.toInt(), 0xff712222.toInt()),
    )
    private val DARK = Look(
        intArrayOf(0xff388e3c.toInt(), 0xfff9a825.toInt(), 0xffe53935.toInt(), 0xffa01212.toInt()),
        IntArray(4) { 0xff242f3e.toInt() },
    )

    fun on(): Boolean = app.vela.ui.AppTune.on("trafficLines", true)

    internal fun width(rank: Int, z: Int): Float = (WIDTH_Z12[rank] + STEP_DP * (z - 12)).coerceAtLeast(0f)

    internal fun aside(rank: Int, z: Int, oneWay: Boolean): Float =
        if (oneWay) minOf(width(rank, z) * ASIDE_ONE_WAY, STEP_DP * (ONE_WAY_ON_LINE - z).coerceAtLeast(0)) else width(rank, z) * ASIDE

    private fun byRank(value: (rank: Int, z: Int) -> Expression): Expression = interpolate(
        linear(), zoom(),
        *(5..20).map { z ->
            stop(z, match(get(TrafficLines.RANK), value(0, z), *(1 until WIDTH_Z12.size).map { r -> stop(r, value(r, z)) }.toTypedArray()))
        }.toTypedArray(),
    )

    private fun color(c: IntArray) = match(
        get(TrafficLines.LEVEL), Expression.color(c[0]),
        stop(TrafficPicture.SLOW, Expression.color(c[1])), stop(TrafficPicture.HEAVY, Expression.color(c[2])), stop(TrafficPicture.JAM, Expression.color(c[3])),
    )

    // Six layers share the same offsets and two widths. Build these expressions once.
    private val offsets by lazy {
        byRank { r, z ->
            product(get(TrafficLines.SIDE),
                match(get(TrafficLines.ONE_WAY), literal(aside(r, z, false)), stop(1, literal(aside(r, z, true)))))
        }
    }
    private val widths by lazy { byRank { r, z -> literal(width(r, z)) } }
    private val edgeWidths by lazy { byRank { r, z -> literal(width(r, z) + 2 * EDGE_DP) } }

    private fun line(id: String, new: Int, edge: Boolean, colors: IntArray) = LineLayer(id, SRC).apply {
        sourceLayer = TrafficLines.LAYER
        setFilter(Expression.eq(get(TrafficLines.NEW), literal(new)))
        setProperties(
            PropertyFactory.lineColor(color(colors)),
            PropertyFactory.lineWidth(if (edge) edgeWidths else widths),
            PropertyFactory.lineOffset(offsets),
            // The big roads on top, and of two colors on one road the worse.
            PropertyFactory.lineSortKey(Expression.sum(product(get(TrafficLines.RANK), literal(-10)), get(TrafficLines.LEVEL))),
            PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
            PropertyFactory.lineCap(Property.LINE_CAP_BUTT),
        )
    }

    private var lastDark: Boolean? = null

    fun ensure(style: Style, on: Boolean, dark: Boolean, density: Float) {
        val present = style.getLayer(MapLayerOrder.TRAFFIC) is LineLayer
        if (!on) {
            if (present) remove(style)
            return
        }
        val look = if (dark) DARK else LIGHT
        if (present) {
            if (lastDark == dark) return
            for (id in LINES) (style.getLayer(id) as? LineLayer)?.setProperties(PropertyFactory.lineColor(color(look.fill)))
            for (id in EDGES) (style.getLayer(id) as? LineLayer)?.setProperties(PropertyFactory.lineColor(color(look.edge)))
            lastDark = dark
            return
        }
        lastDark = dark
        if (style.getSource(SRC) == null) {
            val tiles = TileSet("2.2.0", TrafficTiles.TILES).apply {
                minZoom = TrafficTiles.MIN_ZOOM.toFloat(); maxZoom = TrafficTiles.MAX_ZOOM.toFloat()
            }
            // Old in two minutes, so not worth a place in the map's store.
            style.addSource(VectorSource(SRC, tiles).apply { isVolatile = true; prefetchZoomDelta = 2 })
        }
        // Bottom up: every edge, then every line, the roads that were there before above the new ones.
        style.place(line(EDGE, 0, true, look.edge), MapLayerOrder.traffic(StyleStack(style)))
        style.addLayerAbove(line(LINES[0], 0, false, look.fill), EDGE)
        for (new in 1..2) {
            style.addLayerBelow(line(EDGES[new], new, true, look.edge), EDGE)
            style.addLayerBelow(line(LINES[new], new, false, look.fill), LINES[0])
        }
        onMap = WeakReference(style)
        TrafficTiles.onNewLevel = { z -> main.postAtFrontOfQueue { bringIn(z) } }
        for ((kind, img) in SIGNS) if (style.getImage(img) == null) style.addImage(img, sign(kind, density))
        style.place(
            SymbolLayer(INCIDENTS, SRC).apply {
                sourceLayer = TrafficIncidents.LAYER
                minZoom = 9f
                setProperties(
                    PropertyFactory.iconImage(
                        match(get(TrafficIncidents.KIND), literal(SIGNS.getValue(TrafficIncidents.OTHER)), *SIGNS.map { (k, img) -> stop(k, literal(img)) }.toTypedArray()),
                    ),
                    PropertyFactory.iconSize(interpolate(linear(), zoom(), stop(9, 0.62f), stop(13, 0.8f), stop(16, 1f))),
                    PropertyFactory.iconPadding(1f),
                )
            },
            MapLayerOrder.incidents(StyleStack(style)),
        )
    }

    private val main by lazy { Handler(Looper.getMainLooper()) }
    private var onMap: WeakReference<Style>? = null

    private fun bringIn(z: Int) {
        val ms = app.vela.ui.AppTune.value("trafficFadeMs", FADE_MS).coerceIn(0.0, 1000.0).toLong()
        if (ms == 0L) return
        val which = 1 + (z and 1)
        ease(which, 0f, 0)
        main.postDelayed({ ease(which, 1f, ms) }, HIDDEN_MS)
    }

    private fun ease(which: Int, opacity: Float, ms: Long) {
        val style = onMap?.get()?.takeIf { it.isFullyLoaded } ?: return
        for (id in listOf(LINES[which], EDGES[which])) (style.getLayer(id) as? LineLayer)?.apply {
            lineOpacityTransition = TransitionOptions(ms, 0)
            setProperties(PropertyFactory.lineOpacity(opacity))
        }
    }

    // Hide the new level for at least one draw before starting its opacity transition.
    private const val FADE_MS = 250.0
    private const val HIDDEN_MS = 80L

    fun remove(style: Style) {
        for (id in listOf(INCIDENTS) + LINES + EDGES) style.removeLayer(id)
        style.getSource(SRC)?.let { runCatching { style.removeSource(it) } }
        lastDark = null
    }

    private val SIGNS = mapOf(
        TrafficIncidents.CLOSED to "vela-incident-closed", TrafficIncidents.CRASH to "vela-incident-crash",
        TrafficIncidents.WORKS to "vela-incident-works", TrafficIncidents.OTHER to "vela-incident-other",
    )

    private fun sign(kind: Int, density: Float): Bitmap {
        val s = Math.round(22 * density)
        val bmp = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888).apply { this.density = Math.round(density * 160) }
        val c = Canvas(bmp)
        c.scale(s / 22f, s / 22f)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.color = Color.WHITE; c.drawCircle(11f, 11f, 10.5f, p)
        val works = kind == TrafficIncidents.WORKS || kind == TrafficIncidents.OTHER
        p.color = if (works) 0xffffbc2a.toInt() else 0xffec1a1a.toInt(); c.drawCircle(11f, 11f, 9f, p)
        val ink = if (works) 0xff202124.toInt() else Color.WHITE
        p.color = ink
        when (kind) {
            TrafficIncidents.CLOSED -> c.drawRoundRect(RectF(5.5f, 9.6f, 16.5f, 12.4f), 0.8f, 0.8f, p)
            TrafficIncidents.WORKS -> { // a barrier: two boards on two posts
                c.drawRoundRect(RectF(5f, 7f, 17f, 10.2f), 0.6f, 0.6f, p)
                c.drawRoundRect(RectF(5f, 11.6f, 17f, 13.4f), 0.6f, 0.6f, p)
                c.drawRect(6.8f, 10f, 8.2f, 16f, p); c.drawRect(13.8f, 10f, 15.2f, 16f, p)
                p.color = 0xffffbc2a.toInt()
                for (x in listOf(6.6f, 10.2f, 13.8f)) c.drawPath(Path().apply { moveTo(x + 1.3f, 7f); lineTo(x + 2.7f, 7f); lineTo(x + 1.4f, 10.2f); lineTo(x, 10.2f); close() }, p)
            }
            TrafficIncidents.CRASH -> { // a car from the front
                c.drawPath(Path().apply { moveTo(7.6f, 6.4f); lineTo(14.4f, 6.4f); lineTo(16.2f, 10.4f); lineTo(5.8f, 10.4f); close() }, p)
                c.drawRoundRect(RectF(5.2f, 9.8f, 16.8f, 14.2f), 1f, 1f, p)
                c.drawRect(6.2f, 13.6f, 8.4f, 16f, p); c.drawRect(13.6f, 13.6f, 15.8f, 16f, p)
                p.color = 0xffec1a1a.toInt()
                c.drawCircle(7.7f, 12f, 1f, p); c.drawCircle(14.3f, 12f, 1f, p)
            }
            else -> { c.drawRoundRect(RectF(9.9f, 5f, 12.1f, 12.6f), 1f, 1f, p); c.drawCircle(11f, 15.4f, 1.3f, p) }
        }
        return bmp
    }
}
