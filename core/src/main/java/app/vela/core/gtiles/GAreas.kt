package app.vela.core.gtiles

import kotlin.math.roundToInt

/** What an area of a [GTile] is on Vela's map, in the order they are painted. Road surfaces, curbs, station levels and hill shading are none of them. */
enum class GAreaKind {
    /** The ground under everything: Vela paints it itself, so it never leaves the tile. */
    LAND,
    /** Land cover far out (tiles under [FAR_TILES]), where Google gives each its own green or purple; from there in they are [WOOD] and [DRY]. */
    STEPPE, FOREST, GRASS, SHRUB, SAND, BARREN, SNOW,
    WOOD, DRY, TOWN, BUSINESS, CAMPUS, HOSPITAL, AIRPORT, /** A green inside another cover: far out a thicker wood, close in the middle of a junction. */ THICK, /** Dry ground inside a nature park, over the park's green. */ BARE,
    PARK, CEMETERY, PITCH, PARKING, PAVED,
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

        /** The finest tile zoom whose hill shading is drawn: Google goes on shading at its zoom 12 and 13 with the same veils, and its tiles of 14 hold none. */
        const val SHADE_TO = 13

        /** Type number to kind, far out only; the first match counts (38 comes along with another). */
        private val FAR = listOf(39 to BARE, 38 to THICK, 20 to STEPPE, 22 to FOREST, 24 to GRASS, 26 to SHRUB, 28 to SAND, 34 to BARREN, 36 to SNOW,
            50 to LIT, 51 to LIT, 52 to SHADE, 53 to DARK, 1783 to ZONE)

        /**
         * The kind of a type chain, as seen on 200 tiles of five cities. Unknown types are null, so a new one leaves a gap in the tint, never a wrong color. [z]: the tile's zoom.
         */
        fun of(type: IntArray, z: Int = FAR_TILES): GAreaKind? {
            fun has(vararg t: Int) = t.any { it in type }
            if (z in FAR_TILES..SHADE_TO && has(50, 51, 52, 53)) return FAR.first { it.first in type }.second
            if (z < FAR_TILES && has(19, 49, 1783)) return FAR.firstOrNull { it.first in type }?.second?.takeIf { it != ZONE || z > 5 } // at 3 to 5 the covers lie over it
            return when {
                has(3508) -> if (has(3527)) PARK else null // the road family: only its planted verges
                has(3407) -> if (has(3429)) null else if (has(3408)) SHOP else HOME // 3429: levels of a station, a quarter of their ground lies across streets. 3427 alone is most houses of a Japanese city center (1,205 of them, 0.3 percent over streets)
                has(557) -> WATER
                has(583) -> RUNWAY
                has(903) -> BUSINESS
                has(899) -> TOWN
                has(543) -> LAND
                has(19) -> if (has(39)) BARE else if (has(38)) PARK else if (has(20, 28, 30)) DRY else if (has(34, 36)) null else WOOD
                has(18) -> WOOD
                z >= FAR_TILES && has(40) -> THICK // the green inside a junction, over its dry ground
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
 * A tile's areas as shapes for the made tiles ([GShapes]). Every shape has one property `c`: a [GAreaKind] name, [BASE] (the tile's square, painted
 * in the land color, so whatever lies under a delivered tile is covered and nothing shows double), [STREAM] (a line), one of [BORDERS] or a [GRoad] key (lines) or [EDGE] and
 * the kind (a building's outline as lines, without the cuts at the tile border, which would draw across a house that lies on it).
 */
object GAreaJson {
    const val BASE = "BASE"
    const val STREAM = "STREAM"
    const val EDGE = "EDGE_"
    /** Google's lines that are no roads, and its names of waters along them. */
    const val RAIL = "W_RAIL"
    /** Japan's: the thin dark line of the private and city railways, the striped one of JR, the Shinkansen's. */
    const val RAIL_THIN = "W_RAIL_THIN"
    const val RAIL_JP = "W_RAIL_JP"
    const val RAIL_FAST = "W_RAIL_FAST"
    const val FERRY = "W_FERRY"
    const val TRAIL = "W_TRAIL"
    const val PATH = "W_PATH"
    const val WALK = "W_WALK"
    const val WALK_CLOSE = "W_WALK_CLOSE"
    const val WATER_NAME = "W_NAME"
    /** The letter styles of Google's names of waters and islands' waters. These numbers can move with the format; then the basemap's names stay. */
    private val WATER_INK = setOf(19550, 19551, 19552, 19569, 19571)
    /** From this tile zoom the streets carry their own rails and paths, which this does not read. */
    private const val CLOSE_TILES = 17
    const val BORDER = "L_BORDER"
    /** A border that is not settled. */
    const val BORDER_OPEN = "L_BORDER_OPEN"
    const val PROVINCE = "L_PROVINCE"
    const val PROVINCE_LONG = "L_PROVINCE_LONG"
    const val WARD = "L_WARD"
    val BORDERS = listOf(WARD, PROVINCE, PROVINCE_LONG, BORDER_OPEN, BORDER)

    /** [shapes]: what there is to draw, possibly nothing. [kinds]: the `c` values in it. */
    class Pack(val shapes: GShapes, val kinds: Set<String>) {
        /** It brings its own ground and covers whatever lies under it. */
        val solid: Boolean get() = BASE in kinds
    }

    /** The first tiles with building outlines. */
    private const val HOUSE_TILES = 17
    private const val YARD_TILES = 18

    /**
     * Null when the tile has no [GAreaKind.LAND]: all 636 tiles looked at carry it, sea and city alike, so one without it means Google has renumbered
     * its types, and painting it would lay bare ground over the map.
     */
    fun pack(t: GTile): Pack? {
        val kinds = t.areas.map { GAreaKind.of(it.type, t.z) }
        if (GAreaKind.LAND !in kinds) return null
        val w = Out()
        val e = t.extent
        // Close in, a tile that is all town without one building brings no ground: Google may have no houses in that country, and it would cover the map's own.
        // A smaller one ([YARD_TILES] up), where a yard without a house is nothing odd, does when it is not all town: the coarse level under it calls the whole place
        // a town, and its meadow or yard ended at the next tile's border.
        val town = t.areas.indices.any { kinds[it] == GAreaKind.TOWN && t.areas[it].full }
        val solid = t.z < HOUSE_TILES || (t.z >= YARD_TILES && !town) || kinds.any { it == GAreaKind.HOME || it == GAreaKind.SHOP }
        if (solid) w.polygon(BASE, listOf(intArrayOf(0, 0, e, 0, e, e, 0, e)))
        val byKind = kinds.zip(t.areas).mapNotNull { (k, a) -> if (k == null || k == GAreaKind.LAND) null else k to a }.sortedBy { (k, a) -> rank(k, a.type) }
        // In a tile that is all town nothing painted before the town can show.
        val allTown = byKind.any { it.first == GAreaKind.TOWN && it.second.full }
        for ((kind, a) in byKind) {
            if (if (solid) allTown && kind < GAreaKind.TOWN else kind < GAreaKind.PARK) continue
            for (q in a.polygons) for (p in unthread(q, e)) {
                val shape = if (kind.veil) p.map { clip(it, e) }.filter { it.size >= 6 } else p.map { spread(it, e) }
                if (shape.isNotEmpty()) w.polygon(kind.name, shape)
            }
        }
        for (kind in listOf(GAreaKind.HOME, GAreaKind.SHOP))
            w.lines(EDGE + kind.name, byKind.filter { it.first == kind }.flatMap { (_, a) -> a.polygons.flatMap { p -> p.flatMap { edges(it, e) } } })
        for (l in t.lines) if (557 in l.type) w.lines(STREAM, l.paths) else border(l.type)?.let { w.lines(it, l.paths) }
        if (t.z in GRoad.TILES) for (l in t.lines) GRoad.of(l.type)?.let { k -> w.lines(k.key, l.paths.flatMap { GRoad.clip(it, e) }) }
        if (t.z < CLOSE_TILES) {
            for (l in t.lines) way(l.type)?.let { w.lines(it, l.paths) }
            // A water's name along its course: no type, a water's letter style, a path instead of a point.
            for (name in t.names) {
                val path = name.path?.takeIf { name.type.isEmpty() && name.main.firstOrNull()?.style in WATER_INK } ?: continue
                val text = (name.main + name.second).filter { it.text.isNotBlank() }.joinToString(" ") { it.text.trim() }.ifEmpty { continue }
                w.named(WATER_NAME, text, path)
            }
        }
        for (name in GStreetNames.of(t)) w.named(GStreetNames.KIND, name.words, GStreetNames.CLASS, name.cls, name.path)
        GStreets.write(t, w)
        return Pack(GShapes(t.z, t.x, t.y, t.extent, w.list), w.kinds)
    }

    /** A line of Google's that is no road: railway, ferry, footpath. Null: none of them, or one Google draws otherwise (a path with pavement of its own). */
    internal fun way(type: IntArray): String? {
        fun has(v: Int) = v in type
        return when {
            has(1025) -> if (has(1028)) null else RAIL // 1028: a transit line over the tracks, its own layer in Google's app
            // Japan's tiles hold no 1025: its railways are these, each with a look of its own, and Google draws them without its transit layer.
            has(1028) && has(1029) -> if (has(1032)) RAIL_FAST else if (has(1031)) RAIL_JP else RAIL_THIN
            has(978) -> FERRY
            !has(957) || has(972) -> null
            has(961) -> TRAIL
            has(963) -> PATH
            has(965) || has(968) -> WALK
            has(970) -> WALK_CLOSE
            else -> null
        }
    }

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

    /**
     * Google paints a nature park first, on it what grows or lies bare there, then the smaller parks: without this the dry ground of a mountain park went
     * under the park's one green.
     */
    internal fun rank(k: GAreaKind, type: IntArray): Int = if (k == GAreaKind.PARK && (3067 in type || 3081 in type)) 2 * GAreaKind.THICK.ordinal - 1 else 2 * k.ordinal

    /** A border as Google's tile has it: it brings a country's from far out, a province's only from the zoom at which Google draws it there, a city ward's in Japan. */
    internal fun border(type: IntArray): String? = when {
        1782 !in type -> null
        1808 in type -> BORDER_OPEN
        1807 in type -> BORDER
        1798 in type -> PROVINCE_LONG
        1792 in type -> PROVINCE
        1811 in type -> WARD
        else -> null
    }

    /** A ring whose points on the tile's border lie a little beyond it: two smoothed edges side by side would let the ground through. */
    internal fun spread(ring: IntArray, e: Int): IntArray {
        val g = maxOf(1, e / 256)
        if (ring.none { it <= 0 || it >= e }) return ring
        return IntArray(ring.size) { ring[it].let { v -> if (v <= 0) v - g else if (v >= e) v + g else v } }
    }

    /**
     * A polygon without the threads it has along the tile's border: where a hole ends at the border, the outer ring runs along it one way and the hole the other,
     * nothing wide between them, and the engine's smoothing drew a line of town across the meadow. Both are taken out and what is left is joined up again.
     */
    internal fun unthread(rings: List<IntArray>, e: Int): List<List<IntArray>> {
        fun side(r: IntArray, i: Int, j: Int): Int { // 0 none, 1 x = 0, 2 x = e, 3 y = 0, 4 y = e
            if (r[i] == r[j] && (r[i] == 0 || r[i] == e)) return if (r[i] == 0) 1 else 2
            return if (r[i + 1] == r[j + 1] && (r[i + 1] == 0 || r[i + 1] == e)) (if (r[i + 1] == 0) 3 else 4) else 0
        }
        if (rings.size < 2 || rings.drop(1).none { r -> r.indices.step(2).any { side(r, it, (it + 2) % r.size) > 0 } }) return listOf(rings)
        val up = GTileDecoder.ringArea(rings[0]) > 0
        val turned = rings.mapIndexed { k, r -> if ((GTileDecoder.ringArea(r) > 0) == (up == (k == 0))) r else IntArray(r.size) { i -> r[r.size - 2 - i / 2 * 2 + i % 2] } }
        fun at(x: Int, y: Int) = (x.toLong() shl 32) or (y.toLong() and 0xffffffffL)
        val next = HashMap<Long, ArrayDeque<Long>>()
        fun edge(a: Long, b: Long) { if (a != b) next.getOrPut(a) { ArrayDeque() }.addLast(b) }
        val onSide = Array(5) { ArrayList<IntArray>() } // from, to along the side
        for (r in turned) for (i in r.indices step 2) {
            val j = (i + 2) % r.size
            val s = side(r, i, j)
            if (s == 0) edge(at(r[i], r[i + 1]), at(r[j], r[j + 1])) else onSide[s] += if (s < 3) intArrayOf(r[i + 1], r[j + 1]) else intArrayOf(r[i], r[j])
        }
        for (s in 1..4) {
            val stops = onSide[s].flatMap { it.toList() }.distinct().sorted()
            fun spot(v: Int) = when (s) { 1 -> at(0, v); 2 -> at(e, v); 3 -> at(v, 0); else -> at(v, e) }
            for ((a, b) in stops.zipWithNext()) {
                val net = onSide[s].sumOf<IntArray> { (f, t) -> if (f <= a && t >= b) 1 else if (t <= a && f >= b) -1 else 0 }
                if (net > 0) edge(spot(a), spot(b)) else if (net < 0) edge(spot(b), spot(a))
            }
        }
        val out = ArrayList<IntArray>()
        while (true) {
            val start = next.entries.firstOrNull { it.value.isNotEmpty() }?.key ?: break
            val way = ArrayList<Long>()
            var p = start
            do { way += p; p = next[p]?.removeFirstOrNull() ?: return listOf(rings) } while (p != start) // not closed: as it was
            if (way.size > 2) out += IntArray(way.size * 2) { i -> if (i % 2 == 0) (way[i / 2] shr 32).toInt() else way[i / 2].toInt() }
        }
        return GTileDecoder.nest(out)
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

    internal class Out {
        val list = ArrayList<GShapes.Shape>()
        val kinds = HashSet<String>()

        private var more: Array<out Pair<String, Any>> = emptyArray()

        /** Further properties of the next features (`"v" to 0`); none for none. */
        fun props(vararg p: Pair<String, Any>) { more = p }

        /** One point; [x], [y] as in the tile. */
        fun spot(kind: String, x: Int, y: Int) = add(kind, 1, listOf(intArrayOf(x, y)))

        /** A line with the property `n`, the words written along it. It is never cut ([GShapes.Shape.whole]). */
        fun named(kind: String, words: String, path: IntArray) = add(kind, 2, listOf(path), listOf("n" to words), whole = true)

        /** A line with the words written along it (`n`) and one more property. */
        fun named(kind: String, words: String, key: String, value: String, path: IntArray) = add(kind, 2, listOf(path), listOf("n" to words, key to value), whole = true)

        private fun add(kind: String, form: Int, parts: List<IntArray>, tags: List<Pair<String, Any>> = more.toList(), whole: Boolean = false) {
            kinds += kind
            list += GShapes.Shape(kind, form, parts, tags, whole)
        }

        /** One polygon is one shape: MapLibre fills a feature by its rings, so two overlapping polygons in one would cut each other out. */
        fun polygon(kind: String, rings: List<IntArray>) = add(kind, 3, rings)

        fun lines(kind: String, paths: List<IntArray>) { if (paths.isNotEmpty()) add(kind, 2, paths) }
    }
}
