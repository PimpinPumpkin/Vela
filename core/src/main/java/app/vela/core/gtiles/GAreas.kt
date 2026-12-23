package app.vela.core.gtiles

import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sinh

/** What an area of a [GTile] is on Vela's map, in the order they are painted. Road surfaces, curbs, station levels and hill shading are none of them. */
enum class GAreaKind {
    /** The ground under everything: Vela paints it itself, so it never leaves the tile. */
    LAND,
    /** Land cover far out (tiles under [FAR_TILES]), where Google gives each its own green or purple; from there in they are [WOOD] and [DRY]. */
    STEPPE, FOREST, GRASS, SHRUB, SAND, BARREN, SNOW,
    WOOD, DRY, TOWN, BUSINESS, CAMPUS, HOSPITAL, AIRPORT, /** Far out: a thicker wood inside another cover. */ THICK, PARK, CEMETERY, PITCH, PARKING, PAVED,
    /** Far out, thin veils over all of it: a reservation or range, and the sunny and shaded sides of the hills. */
    ZONE, LIT, SHADE, DARK,
    WATER, RUNWAY,
    /** Building outlines, zoom 17 up: any building, and one with businesses in it. */
    HOME, SHOP;

    /** Drawn half through, so where two tiles overlap it would show twice: cut at the tile's border. */
    val veil: Boolean get() = this in ZONE..DARK

    companion object {
        /** From this tile zoom the land covers share two colors and the hill shading is as good as gone. */
        const val FAR_TILES = 12

        /** Type number to kind, far out only; the first match counts (38 comes along with another). */
        private val FAR = listOf(38 to THICK, 20 to STEPPE, 22 to FOREST, 24 to GRASS, 26 to SHRUB, 28 to SAND, 34 to BARREN, 36 to SNOW,
            50 to LIT, 51 to LIT, 52 to SHADE, 53 to DARK, 1783 to ZONE)

        /**
         * The kind of a type chain, as seen on 200 tiles of five cities. Unknown types are null, so a new one leaves a gap in the tint, never a wrong color. [z]: the tile's zoom.
         */
        fun of(type: IntArray, z: Int = FAR_TILES): GAreaKind? {
            fun has(vararg t: Int) = t.any { it in type }
            if (z < FAR_TILES && has(19, 49, 1783)) return FAR.firstOrNull { it.first in type }?.second?.takeIf { it != ZONE || z > 5 } // at 3 to 5 the covers lie over it
            return when {
                has(3508) -> if (has(3527)) PARK else null // the road family: only its planted verges
                has(3407) -> if (has(3429)) null else if (has(3408)) SHOP else HOME // 3429: levels of a station, a quarter of their ground lies across streets. 3427 alone is most houses of a Japanese city center (1,205 of them, 0.3 percent over streets)
                has(557) -> WATER
                has(583) -> RUNWAY
                has(903) -> BUSINESS
                has(899) -> TOWN
                has(543) -> LAND
                has(19) -> if (has(20, 28, 30)) DRY else if (has(34, 36)) null else WOOD
                has(18) -> WOOD
                has(3442) -> if (has(3449)) PAVED else if (has(3446)) PITCH else null
                has(3060) -> if (has(3065)) DRY else if (has(3074, 3076)) PITCH else PARK
                has(3086) -> HOSPITAL
                has(3162) -> PARKING
                has(3181) -> CEMETERY
                has(3208) -> CAMPUS
                has(3223) -> AIRPORT
                else -> null
            }
        }
    }
}

/**
 * A tile's areas as GeoJSON features, the form MapLibre takes. Every feature has one property `c`: a [GAreaKind] name, [BASE] (the tile's square, painted
 * in the land color, so whatever lies under a delivered tile is covered and nothing shows double), [STREAM] (a line) or [EDGE] and the kind (a building's
 * outline as lines, without the cuts at the tile border, which would draw across a house that lies on it).
 */
object GAreaJson {
    const val BASE = "BASE"
    const val STREAM = "STREAM"
    const val EDGE = "EDGE_"

    /** [json]: features joined by commas, empty when there is nothing to draw. [kinds]: the `c` values in it. */
    class Pack(val json: String, val kinds: Set<String>) {
        /** It brings its own ground and covers whatever lies under it. */
        val solid: Boolean get() = BASE in kinds
    }

    /** The first tiles with building outlines. */
    private const val HOUSE_TILES = 17

    /**
     * Null when the tile has no [GAreaKind.LAND]: all 636 tiles looked at carry it, sea and city alike, so one without it means Google has renumbered
     * its types, and painting it would lay bare ground over the map.
     */
    fun pack(t: GTile): Pack? {
        val kinds = t.areas.map { GAreaKind.of(it.type, t.z) }
        if (GAreaKind.LAND !in kinds) return null
        val w = Out(t)
        val e = t.extent
        // Close in, a tile without one building brings no ground: it would cover the houses the map itself has there. The coarse level under them draws the same ground.
        val solid = t.z < HOUSE_TILES || kinds.any { it == GAreaKind.HOME || it == GAreaKind.SHOP }
        if (solid) w.polygon(BASE, listOf(intArrayOf(0, 0, e, 0, e, e, 0, e)))
        val byKind = kinds.zip(t.areas).mapNotNull { (k, a) -> if (k == null || k == GAreaKind.LAND) null else k to a }.sortedBy { it.first }
        // In a tile that is all town nothing painted before the town can show.
        val allTown = byKind.any { it.first == GAreaKind.TOWN && it.second.full }
        for ((kind, a) in byKind) {
            if (if (solid) allTown && kind < GAreaKind.TOWN else kind < GAreaKind.PARK) continue
            for (p in a.polygons) {
                val shape = if (kind.veil) p.map { clip(it, e) }.filter { it.size >= 6 } else p
                if (shape.isNotEmpty()) w.polygon(kind.name, shape)
            }
        }
        for (kind in listOf(GAreaKind.HOME, GAreaKind.SHOP))
            w.lines(EDGE + kind.name, byKind.filter { it.first == kind }.flatMap { (_, a) -> a.polygons.flatMap { p -> p.flatMap { edges(it, e) } } })
        for (l in t.lines) if (557 in l.type) w.lines(STREAM, l.paths)
        return Pack(w.sb.toString(), w.kinds)
    }

    fun collection(packs: List<Pack>): String =
        packs.filter { it.json.isNotEmpty() }.joinToString(",", "{\"type\":\"FeatureCollection\",\"features\":[", "]}") { it.json }

    /** A ring cut to the tile's square, one side after the other; empty when nothing is left. */
    internal fun clip(ring: IntArray, e: Int): IntArray {
        var r = ring
        for (side in 0..3) {
            val axis = side / 2
            fun depth(i: Int) = if (side % 2 == 0) r[2 * i + axis] else e - r[2 * i + axis] // from the side inward
            val n = r.size / 2
            val out = ArrayList<Int>(r.size + 4)
            for (i in 0 until n) {
                val j = (i + n - 1) % n
                val a = depth(j); val b = depth(i)
                if ((a < 0) != (b < 0)) {
                    val f = a.toDouble() / (a - b)
                    for (k in 0..1) out += (r[2 * j + k] + f * (r[2 * i + k] - r[2 * j + k])).roundToInt()
                }
                if (b >= 0) { out += r[2 * i]; out += r[2 * i + 1] }
            }
            r = out.toIntArray()
        }
        return r
    }

    /** A ring as open lines, its sides along or beyond the tile border left out. */
    internal fun edges(r: IntArray, e: Int): List<IntArray> {
        val n = r.size / 2
        fun cut(i: Int): Boolean {
            val j = (i + 1) % n
            val x0 = r[2 * i]; val y0 = r[2 * i + 1]; val x1 = r[2 * j]; val y1 = r[2 * j + 1]
            return (x0 <= 0 && x1 <= 0) || (y0 <= 0 && y1 <= 0) || (x0 >= e && x1 >= e) || (y0 >= e && y1 >= e)
        }
        val start = (0 until n).firstOrNull { cut(it) } ?: return listOf(r + r.copyOf(2))
        val out = ArrayList<IntArray>()
        var run = ArrayList<Int>()
        for (k in 1..n) { // from the point after a cut side, once round
            val i = (start + k) % n
            if (cut(i)) { if (run.isNotEmpty()) { run.add(r[2 * i]); run.add(r[2 * i + 1]); out += run.toIntArray(); run = ArrayList() } }
            else { run.add(r[2 * i]); run.add(r[2 * i + 1]) }
        }
        return out
    }

    private class Out(val t: GTile) {
        val sb = StringBuilder(8 * 1024)
        val kinds = HashSet<String>()
        private val n = (1L shl t.z).toDouble()
        /** Decimals of a degree: 11 cm is a third of a unit at zoom 17, closer in it takes the centimeter; far out 11 m are a seventh of one. */
        private val decimals = if (t.z <= 9) 4 else if (t.z <= 17) 6 else 7
        private val scale = if (t.z <= 9) 10_000L else if (t.z <= 17) 1_000_000L else 10_000_000L

        private fun open(kind: String, form: String) {
            if (sb.isNotEmpty()) sb.append(',')
            kinds += kind
            sb.append("{\"type\":\"Feature\",\"properties\":{\"c\":\"").append(kind).append("\"},\"geometry\":{\"type\":\"").append(form).append("\",\"coordinates\":[")
        }

        /** One polygon is one feature: MapLibre fills a feature even-odd, so two overlapping polygons in one would cut each other out. */
        fun polygon(kind: String, rings: List<IntArray>) {
            open(kind, "Polygon")
            rings.forEachIndexed { i, r -> if (i > 0) sb.append(','); path(r, close = true) }
            sb.append("]}}")
        }

        fun lines(kind: String, paths: List<IntArray>) {
            if (paths.isEmpty()) return
            open(kind, "MultiLineString")
            paths.forEachIndexed { i, r -> if (i > 0) sb.append(','); path(r, close = false) }
            sb.append("]}}")
        }

        private fun path(r: IntArray, close: Boolean) {
            sb.append('[')
            for (i in r.indices step 2) { if (i > 0) sb.append(','); point(r[i], r[i + 1]) }
            if (close) { sb.append(','); point(r[0], r[1]) }
            sb.append(']')
        }

        private fun point(px: Int, py: Int) {
            sb.append('[')
            number((t.x + px / t.extent.toDouble()) / n * 360 - 180)
            sb.append(',')
            number(Math.toDegrees(atan(sinh(PI * (1 - 2 * (t.y + py / t.extent.toDouble()) / n)))))
            sb.append(']')
        }

        /** Written by hand: a double's own text is slow and long. */
        private fun number(v: Double) {
            var k = (v * scale).roundToLong()
            if (k < 0) { sb.append('-'); k = -k }
            sb.append(k / scale).append('.')
            val f = (k % scale).toString()
            repeat(decimals - f.length) { sb.append('0') }
            sb.append(f)
        }
    }
}
