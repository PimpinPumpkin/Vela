package app.vela.ui.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import app.vela.core.data.naming.RoadNameTiles
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.sources.GeoJsonSource
import java.util.zip.GZIPInputStream
import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sinh
import kotlin.math.tan

/** Buildings with a business in them, in their own color on the browse map ([BusinessBuildings]). Not
 *  in a drive, on imagery, in picture-in-picture, or on the black and classic palettes. */
@Composable
internal fun BusinessBuildingsEffect(style: Style?, map: MapLibreMap?, dark: Boolean, plain: Boolean) {
    val contrast = app.vela.ui.MapColors.contrast()
    val on = !plain && !app.vela.ui.PipMode.active.value && !app.vela.ui.MapColors.classic()
    LaunchedEffect(style, map, dark, contrast, on) {
        if (on && style != null && map != null) runCatching { BusinessBuildings.run(style, map, dark, contrast) }
    }
}

/**
 * Which buildings have a business in them (SPEC 6.4, Buildings). The basemap does not say what a
 * building is for, but the same z14 tile carries the businesses as points: a building that holds one
 * is a business building.
 *
 * A tile is read once, from its own bytes and off the main thread, after the map has come to rest,
 * and what it said stays while the map moves: no frame pays for it and nothing changes color under a
 * finger. A tile not read yet, or one that does not load, has the ordinary color.
 */
internal object BusinessBuildings {
    private const val SRC = "vela-business-buildings-src"
    private const val LAYER = MapLayerOrder.BUSINESS_BUILDINGS
    private const val TILE_Z = 14
    private const val KEEP = 8
    private const val REST_MS = 350L

    /** The basemap's own footprints start here. */
    private const val MIN_ZOOM = 16f

    /** Points that do not make a building one: parking, schools, churches, public offices, street furniture. */
    private val NOT_BUSINESS = setOf(
        "parking", "bicycle_parking", "motorcycle_parking", "bus", "rail", "railway", "park", "playground", "school", "college", "pitch",
        "swimming", "toilets", "information", "post", "fire_station", "police", "town_hall", "place_of_worship", "cemetery", "waste_basket",
        "recycling", "drinking_water", "bench", "gate", "fountain", "dog_park", "garden", "monument", "campsite", "golf", "barrier",
        "lift_gate", "bollard", "cycle_barrier", "telephone", "subway", "tram_stop", "charging_station", "bicycle_rental", "picnic_site",
        "shelter", "social_facility", "community_centre",
    )

    /** Tiles already read, their GeoJSON features joined by commas; the last [KEEP] used. Main thread only. */
    private val read = object : LinkedHashMap<Long, String>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, String>?) = size > KEEP
    }

    /** Runs until canceled (a drive, imagery, another palette or style); the plain color is back then. */
    suspend fun run(style: Style, map: MapLibreMap, dark: Boolean, contrast: Boolean) {
        // Only on a look Vela paints: its twin layers are in the style then.
        if (style.getLayer(BLOCKS) == null) return
        val wake = Channel<Unit>(Channel.CONFLATED)
        val idle = MapLibreMap.OnCameraIdleListener { wake.trySend(Unit) }
        map.addOnCameraIdleListener(idle)
        wake.trySend(Unit)
        var shown: Set<Long> = emptySet()
        try {
            for (u in wake) {
                delay(REST_MS)
                val want = tilesInView(map) ?: continue
                for (key in want) {
                    if (read[key] != null) continue
                    val x = (key shr 32).toInt()
                    val y = key.toInt()
                    val bytes = RoadNameTiles.fetch?.invoke(TILE_Z, x, y) ?: continue // asked again at the next rest
                    read[key] = withContext(Dispatchers.Default) { runCatching { features(bytes, x, y) }.getOrDefault("") }
                }
                if (shown.containsAll(want.filter { !read[it].isNullOrEmpty() })) continue
                val all = read.filterValues { it.isNotEmpty() }
                val json = withContext(Dispatchers.Default) {
                    all.values.joinToString(",", "{\"type\":\"FeatureCollection\",\"features\":[", "]}")
                }
                if (!style.isFullyLoaded || !install(style, dark, contrast)) continue
                style.getSourceAs<GeoJsonSource>(SRC)?.setGeoJson(json)
                shown = all.keys.toSet()
            }
        } finally {
            map.removeOnCameraIdleListener(idle)
            if (style.isFullyLoaded) runCatching {
                style.removeLayer(LAYER)
                style.removeSource(SRC)
                style.getLayer(BLOCKS)?.setProperties(PropertyFactory.fillOpacity(1f))
            }
        }
    }

    private const val BLOCKS = "vela-commercial"

    private fun install(style: Style, dark: Boolean, contrast: Boolean): Boolean {
        if (style.getLayer("building") == null) return false
        if (style.getSource(SRC) == null) style.addSource(GeoJsonSource(SRC))
        if (style.getLayer(LAYER) != null) return true
        val (fill, edge) = colors(dark, contrast)
        val layer = FillLayer(LAYER, SRC).withProperties(PropertyFactory.fillColor(fill), PropertyFactory.fillOutlineColor(edge))
        layer.minZoom = MIN_ZOOM
        style.place(layer, MapLayerOrder.Slot.Above("building"))
        // The tint of a whole commercial block goes as its buildings take it over: on the block's own
        // color they would not stand out.
        style.getLayer(BLOCKS)?.setProperties(
            PropertyFactory.fillOpacity(
                Expression.interpolate(Expression.linear(), Expression.zoom(), Expression.stop(MIN_ZOOM - 0.4f, 1f), Expression.stop(MIN_ZOOM, 0f)),
            ),
        )
        return true
    }

    /** Fill and outline. By day the commercial blocks' cream, by night a violet step off the plain
     *  building's blue. */
    internal fun colors(dark: Boolean, contrast: Boolean): Pair<String, String> = when {
        !dark -> "#fdf9ef" to "#efe8d6"
        contrast -> "#55598a" to "#6b70a5"
        else -> "#313e6e" to "#3f4c80"
    }

    /** The z14 tiles under the screen, at most four; null farther out, where no building draws. */
    private fun tilesInView(map: MapLibreMap): List<Long>? {
        val cam = map.cameraPosition
        val at = cam.target ?: return null
        if (cam.zoom < MIN_ZOOM - 0.2) return null
        val dm = android.content.res.Resources.getSystem().displayMetrics
        val r = hypot(dm.widthPixels.toDouble(), dm.heightPixels.toDouble()) / 2 / dm.density / 512 / 2.0.pow(cam.zoom - TILE_Z)
        val n = 1 shl TILE_Z
        val lat = Math.toRadians(at.latitude.coerceIn(-85.0, 85.0))
        val x = (at.longitude + 180) / 360 * n
        val y = (1 - ln(tan(lat) + 1 / cos(lat)) / PI) / 2 * n
        val out = ArrayList<Long>(4)
        for (ty in floor(y - r).toInt()..floor(y + r).toInt()) for (tx in floor(x - r).toInt()..floor(x + r).toInt()) {
            if (ty in 0 until n) out += (Math.floorMod(tx, n).toLong() shl 32) or ty.toLong()
        }
        return out
    }

    /** The business buildings of one z14 tile as GeoJSON features joined by commas, "" for none. */
    internal fun features(tile: ByteArray, x: Int, y: Int): String {
        val raw = if (tile.size > 2 && tile[0] == 0x1f.toByte() && tile[1] == 0x8b.toByte()) GZIPInputStream(tile.inputStream()).use { it.readBytes() } else tile
        var buildings: Layer? = null
        var pois: Layer? = null
        val r = Pb(raw, 0, raw.size)
        while (r.more()) if (r.tag() == (3 shl 3 or 2)) {
            val l = layer(r.sub())
            if (l.name == "building") buildings = l else if (l.name == "poi") pois = l
        } else r.skip()
        val b = buildings ?: return ""
        val p = pois ?: return ""
        // Businesses by a cell of 64 units, so a building tests only the points around it.
        val cells = HashMap<Int, ArrayList<IntArray>>()
        for (f in p.features) {
            val cls = f.tags.indices.step(2).firstOrNull { p.keys.getOrNull(f.tags[it]) == "class" }?.let { p.values.getOrNull(f.tags[it + 1]) }
            if (cls == null || cls in NOT_BUSINESS) continue
            val at = rings(f.geometry).firstOrNull() ?: continue
            if (at.size >= 2) cells.getOrPut((at[1] shr 6) * 4096 + (at[0] shr 6)) { ArrayList() }.add(intArrayOf(at[0], at[1]))
        }
        if (cells.isEmpty()) return ""
        val out = StringBuilder()
        for (f in b.features) {
            val parts = ArrayList<ArrayList<IntArray>>()
            for (ring in rings(f.geometry)) if (ring.size >= 6) {
                if (area(ring) > 0 || parts.isEmpty()) parts.add(arrayListOf(ring)) else parts[parts.size - 1].add(ring) // an outer ring winds positive
            }
            for (part in parts) {
                val o = part[0]
                var x0 = Int.MAX_VALUE; var y0 = Int.MAX_VALUE; var x1 = Int.MIN_VALUE; var y1 = Int.MIN_VALUE
                for (i in o.indices step 2) { x0 = minOf(x0, o[i]); x1 = maxOf(x1, o[i]); y0 = minOf(y0, o[i + 1]); y1 = maxOf(y1, o[i + 1]) }
                // Cut by the tile's edge: the other half is another tile's to read, so both stay plain.
                if (x0 < 0 || y0 < 0 || x1 > b.extent || y1 > b.extent) continue
                val holds = ((y0 shr 6)..(y1 shr 6)).any { cy -> ((x0 shr 6)..(x1 shr 6)).any { cx ->
                    cells[cy * 4096 + cx]?.any { inside(o, it[0], it[1]) } == true } }
                if (!holds) continue
                if (out.isNotEmpty()) out.append(',')
                out.append("{\"type\":\"Feature\",\"properties\":{},\"geometry\":{\"type\":\"Polygon\",\"coordinates\":[")
                part.forEachIndexed { i, ring ->
                    if (i > 0) out.append(',')
                    out.append('[')
                    for (k in 0..ring.size step 2) { // the first point again at the end
                        if (k > 0) out.append(',')
                        val q = if (k == ring.size) 0 else k
                        val n = PI * (1 - 2 * (y + ring[q + 1] / b.extent.toDouble()) / (1 shl TILE_Z))
                        out.append('[').append(round6((x + ring[q] / b.extent.toDouble()) / (1 shl TILE_Z) * 360 - 180)).append(',')
                            .append(round6(Math.toDegrees(atan(sinh(n))))).append(']')
                    }
                    out.append(']')
                }
                out.append("]}}")
            }
        }
        return out.toString()
    }

    private fun round6(v: Double) = Math.round(v * 1e6) / 1e6

    private fun area(r: IntArray): Long {
        var s = 0L
        for (i in r.indices step 2) { val j = (i + 2) % r.size; s += r[i].toLong() * r[j + 1] - r[j].toLong() * r[i + 1] }
        return s
    }

    private fun inside(r: IntArray, x: Int, y: Int): Boolean {
        var c = false
        var j = r.size - 2
        for (i in r.indices step 2) {
            if ((r[i + 1] > y) != (r[j + 1] > y) && x < (r[j] - r[i]).toDouble() * (y - r[i + 1]) / (r[j + 1] - r[i + 1]) + r[i]) c = !c
            j = i
        }
        return c
    }

    /** The rings (or points) of a tile geometry, each x, y, x, y ... in tile units. */
    private fun rings(g: IntArray): List<IntArray> {
        val out = ArrayList<IntArray>()
        var cur = IntArray(0); var n = 0
        var x = 0; var y = 0; var i = 0
        fun close() { if (n > 0) out.add(cur.copyOf(n)); n = 0 }
        while (i < g.size) {
            val cmd = g[i] and 7; val count = g[i] ushr 3; i++
            if (cmd == 7) continue
            if (cmd == 1) close()
            if (n + count * 2 > cur.size) cur = cur.copyOf(n + count * 2)
            repeat(count) {
                if (i + 1 >= g.size) return out
                x += (g[i] ushr 1) xor -(g[i] and 1); y += (g[i + 1] ushr 1) xor -(g[i + 1] and 1); i += 2
                cur[n++] = x; cur[n++] = y
            }
        }
        close()
        return out
    }

    private class Feat(val tags: IntArray, val geometry: IntArray)
    private class Layer(val name: String, val extent: Int, val keys: List<String>, val values: List<String?>, val features: List<Feat>)

    private fun layer(r: Pb): Layer {
        var name = ""; var extent = 4096
        val keys = ArrayList<String>(); val values = ArrayList<String?>(); val feats = ArrayList<Feat>()
        while (r.more()) when (r.tag()) {
            1 shl 3 or 2 -> name = r.string()
            2 shl 3 or 2 -> r.sub().let { f ->
                var tags = IntArray(0); var geo = IntArray(0)
                while (f.more()) when (f.tag()) {
                    2 shl 3 or 2 -> tags = f.sub().varints()
                    4 shl 3 or 2 -> geo = f.sub().varints()
                    else -> f.skip()
                }
                feats += Feat(tags, geo)
            }
            3 shl 3 or 2 -> keys += r.string()
            4 shl 3 or 2 -> r.sub().let { v -> values.add(if (v.more() && v.tag() == (1 shl 3 or 2)) v.string() else null) }
            5 shl 3 -> extent = r.varint().toInt()
            else -> r.skip()
        }
        return Layer(name, extent, keys, values, feats)
    }

    /** Just enough protobuf to read a vector tile. */
    private class Pb(val b: ByteArray, var pos: Int, val end: Int) {
        private var wire = 0
        fun more() = pos < end
        fun varint(): Long { var v = 0L; var s = 0; while (true) { val c = b[pos++].toInt(); v = v or ((c and 0x7f).toLong() shl s); if (c >= 0) return v; s += 7 } }
        fun tag(): Int { val t = varint().toInt(); wire = t and 7; return t }
        fun sub(): Pb { val n = varint().toInt(); val p = Pb(b, pos, pos + n); pos += n; return p }
        fun string(): String { val n = varint().toInt(); val s = String(b, pos, n, Charsets.UTF_8); pos += n; return s }
        fun varints(): IntArray { val out = IntArray(end - pos); var n = 0; while (more()) out[n++] = varint().toInt(); return out.copyOf(n) }
        fun skip() { when (wire) { 0 -> varint(); 1 -> pos += 8; 2 -> { val n = varint().toInt(); pos += n }; else -> pos += 4 } }
    }
}
