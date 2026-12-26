package app.vela.ui.map

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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

    /** A route this close to the one the filter has is the same road: the drawn line moves into its lane near a turn. */
    private const val SAME_M = 40.0

    /** True when [b] runs where [a] does, from the same start to the same end. A new filter lays every tile out anew, so the old one stays then. */
    fun sameRoad(a: List<LatLng>, b: List<LatLng>): Boolean {
        if (a.size < 2 || b.size < 2 || a.first().distanceTo(b.first()) > SAME_M || a.last().distanceTo(b.last()) > SAME_M) return false
        val step = (b.size / 24).coerceAtLeast(1)
        // On from where the last point was found: both lines run the same way, and a long route is walked once.
        var from = 1
        fun near(p: LatLng, k: Int) = nearPiece(p, a[k - 1], a[k]).also { if (it) from = k }
        return (b.indices step step).all { i -> (from until a.size).any { near(b[i], it) } || (1 until from).any { near(b[i], it) } }
    }

    /** Whether [p] lies within [SAME_M] of the piece from [a] to [b]. */
    private fun nearPiece(p: LatLng, a: LatLng, b: LatLng): Boolean {
        val kx = 111_320.0 * cos(Math.toRadians(a.lat))
        val bx = (b.lng - a.lng) * kx; val by = (b.lat - a.lat) * 110_540.0
        val px = (p.lng - a.lng) * kx; val py = (p.lat - a.lat) * 110_540.0
        val len2 = bx * bx + by * by
        val t = if (len2 < 0.25) 0.0 else ((px * bx + py * by) / len2).coerceIn(0.0, 1.0)
        return hypot(px - bx * t, py - by * t) <= SAME_M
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
    // The route the filter is made of: a line moved into its lane is no new one.
    val held = remember { arrayOf(route, route) } // [0] the filter's, [1] the last one looked at
    if (route !== held[1]) { held[1] = route; if (!DriveStreetNames.sameRoad(held[0], route)) held[0] = route }
    val line = held[0]
    LaunchedEffect(style, shown, driving, line) {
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
                    DriveStreetNames.show(st, DriveStreetNames.corridor(line, block), names)
                    done = now
                }
            }
            delay(1_000)
        }
    }
}
