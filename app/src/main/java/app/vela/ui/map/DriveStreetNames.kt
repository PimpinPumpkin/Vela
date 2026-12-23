package app.vela.ui.map

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import app.vela.core.model.LatLng
import app.vela.core.model.distanceTo
import kotlinx.coroutines.delay
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot

/**
 * "Street names along the streets in a drive" (Settings > Navigation, off by default; SPEC 6.5, Street names): the streets the
 * route crosses carry their names along the street, on both sides of the route, in place of the bubbles. The map's own name
 * layers stay up with a filter: only streets that meet the route, not the ones it drives on, and no freeway.
 */
internal object DriveStreetNames {
    val on = mutableStateOf(false)

    /** A cross street's own line meets the route; a parallel one is half a block or more away. */
    private const val CROSS_M = 30f

    /** The filter looks at this much of the route from the car's block on, so it changes (a new layout of every tile) once in 8 km. */
    const val BLOCK_M = 8_000.0
    private const val BEFORE_M = 500.0
    private const val AFTER_M = 4_000.0

    /** A vertex this close to the straight line is left out of the filter's copy of the route. */
    private const val STRAIGHT_M = 8.0
    private const val LONGEST_RUN = 60

    /** The street layers of the looks: Liberty's, and Fiord's and Black's. */
    private val NAMES = listOf("highway-name-minor", "highway-name-major", "highway_name_other")
    private val BUBBLES = listOf(MapLayerOrder.NAV_LABELS, MapLayerOrder.NAV_LABELS_MINOR, NAV_ROADLABEL_FADE_LAYER)
    private var kept: Pair<Style, Map<String, Expression>>? = null

    fun init(context: Context) { on.value = prefs(context).getBoolean(KEY, false) }

    fun set(context: Context, value: Boolean) {
        on.value = value
        prefs(context).edit().putBoolean(KEY, value).apply()
    }

    fun block(alongM: Double): Int = if (alongM.isNaN() || alongM <= 0.0) 0 else (alongM / BLOCK_M).toInt()

    /** The route of [block], thinned to its bends. Empty without a route. */
    fun corridor(line: List<LatLng>, block: Int): List<LatLng> {
        if (line.size < 2) return emptyList()
        val from = block * BLOCK_M - BEFORE_M
        val to = (block + 1) * BLOCK_M + AFTER_M
        val part = ArrayList<LatLng>()
        var run = 0.0
        for (i in line.indices) {
            if (i > 0) run += line[i - 1].distanceTo(line[i])
            // One vertex past the end is kept: a straight road has none for a kilometer or more.
            if (run >= from) { if (part.isEmpty() && i > 0) part += line[i - 1]; part += line[i] }
            if (run > to) break
        }
        if (part.size < 3) return part
        val out = arrayListOf(part[0])
        var anchor = 0
        for (i in 2 until part.size) {
            if (i - anchor > LONGEST_RUN || (anchor + 1 until i).any { offLineM(part[it], part[anchor], part[i]) > STRAIGHT_M }) { anchor = i - 1; out += part[anchor] }
        }
        return out.apply { add(part.last()) }
    }

    /** Meters from [p] to the line through [a] and [b] (to [a] when they are one point). */
    private fun offLineM(p: LatLng, a: LatLng, b: LatLng): Double {
        val kx = 111_320.0 * cos(Math.toRadians(a.lat))
        val bx = (b.lng - a.lng) * kx; val by = (b.lat - a.lat) * 110_540.0
        val px = (p.lng - a.lng) * kx; val py = (p.lat - a.lat) * 110_540.0
        val len = hypot(bx, by)
        return if (len < 0.5) hypot(px, py) else abs(px * by - py * bx) / len
    }

    /** The streets that meet [corridor], without those named in [driven] and without freeways. */
    private fun filter(corridor: List<LatLng>, driven: Collection<String>): Expression {
        fun named(field: String): Expression {
            val name = Expression.downcase(Expression.coalesce(Expression.get(field), Expression.literal("")))
            return Expression.any(*driven.map { Expression.eq(name, Expression.literal(it)) }.toTypedArray())
        }
        return Expression.all(
            Expression.lt(Expression.distance(LineString.fromLngLats(corridor.map { Point.fromLngLat(it.lng, it.lat) })), Expression.literal(CROSS_M)),
            Expression.neq(Expression.get("class"), Expression.literal("motorway")),
            if (driven.isEmpty()) Expression.literal(true) else Expression.not(Expression.any(named("name"), named("name:latin"))),
        )
    }

    fun show(style: Style, corridor: List<LatLng>, driven: Collection<String>) {
        val own = kept?.takeIf { it.first === style }?.second
            ?: NAMES.mapNotNull { id -> (style.getLayer(id) as? SymbolLayer)?.let { id to (it.filter ?: Expression.literal(true)) } }.toMap().also { kept = style to it }
        for ((id, filter) in own) (style.getLayer(id) as? SymbolLayer)?.run {
            setFilter(Expression.all(filter, filter(corridor, driven)))
            setProperties(PropertyFactory.visibility(Property.VISIBLE))
        }
        if (own.isNotEmpty()) setVisible(style, BUBBLES, false)
    }

    /** Another pass over the drive's layers has put the bubbles back. */
    fun covered(style: Style): Boolean = NAMES.any { style.getLayer(it)?.visibility?.value == Property.NONE }

    /** The layers' own filters again; with [driving] the bubbles take over once more. */
    fun restore(style: Style, driving: Boolean) {
        val own = kept?.takeIf { it.first === style }?.second ?: return
        kept = null
        for ((id, filter) in own) (style.getLayer(id) as? SymbolLayer)?.setFilter(filter)
        if (driving) { setVisible(style, NAMES, false); setVisible(style, BUBBLES, true) }
    }

    private fun setVisible(style: Style, ids: List<String>, shown: Boolean) =
        ids.forEach { style.getLayer(it)?.setProperties(PropertyFactory.visibility(if (shown) Property.VISIBLE else Property.NONE)) }

    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
    private const val KEY = "drive_street_names"
}

/** Keeps the street names of a drive right while it runs: [route] ahead of [alongM], [driven] the roads driven on and the next ones. */
@Composable
internal fun DriveStreetNamesEffect(style: Style?, driving: Boolean, route: List<LatLng>, driven: List<String>, alongM: () -> Double) {
    val roads by rememberUpdatedState(driven)
    val shown = driving && DriveStreetNames.on.value && route.size >= 2
    LaunchedEffect(style, shown, driving, route) {
        val st = style ?: return@LaunchedEffect
        if (!shown) { runCatching { DriveStreetNames.restore(st, driving) }; return@LaunchedEffect }
        val names = LinkedHashSet<String>() // only grows, so a road just left does not bring its name back
        var done: Any? = null
        while (true) {
            if (st.isFullyLoaded) runCatching {
                roads.mapTo(names) { it.lowercase() }
                val block = DriveStreetNames.block(alongM())
                val now = block to names.size
                if (now != done || DriveStreetNames.covered(st)) {
                    DriveStreetNames.show(st, DriveStreetNames.corridor(route, block), names)
                    done = now
                }
            }
            delay(1_000)
        }
    }
}
