package app.vela.core.gtiles

/**
 * What Google paints on and beside a street, from tile zoom [GStreets.TILES] in (2,800 tiles of 10 cities): the pavement itself, the sidewalk
 * and the crosswalk bars everywhere, lane lines, arrows and special lanes so far only in the United States. In the order they are painted.
 */
enum class GStreetKind {
    /** Sidewalk; pavement of service roads and paths, of streets, trunk roads, freeways. */
    WALK, LANE, ROAD, TRUNK, FWY,
    /** Special lanes on the pavement: bike, bus, a parking or turning lane, a hatched island. */
    BIKE, BUS, SIDE, ISLE,
    BAR, ARROW,
    /** Lines: the edge of a sidewalk, of a street, of a freeway; white solid, white dashed, a freeway's dashes, yellow. */
    WALK_EDGE, CURB, FWY_CURB, WHITE, DASH, FWY_DASH, YELLOW,
    /** The faint edge of a parking lot's lane; a railway or tram track; the arrow of a one-way street, and of a freeway or its ramp. */
    LANE_CURB, TRACK, WAY, FWY_WAY,
    /** Beside the pavement: the bare ground of a freeway's wedges and verges, which lies over a park's green; the raised strip of a median. */
    VERGE, STRIP,
    /** A freeway's own solid lines: they stand at full strength a zoom earlier than a street's. */
    FWY_WHITE, FWY_YELLOW,
    /** Google's footpath lines (type 957), as its style table draws them: a path, a dashed trail, its dashed blue way, a flight of steps. */
    PATH, TRAIL, LINK, STEPS,
    /** The soft edge of a trunk road. */
    TRUNK_CURB,
    /** A station's passages and halls, a thin red over everything (Shibuya). No street: it lies over the houses too. */
    STATION;

    companion object {
        /** A symbol without words that runs along a path is the arrow of a one-way street, at the path's middle and pointing along it (checked on Google's screens); its letter style tells the freeway's. */
        fun ofName(n: GName): GStreetKind? = if (n.path == null || n.type.isNotEmpty() || n.lines.isNotEmpty()) null else when (n.main.firstOrNull()?.style) {
            9538 -> if (n.marked) null else FWY_WAY // a trunk road's stays undrawn (Saguenay, Van Ness Ave)
            9530, 9533, 9540, 9555 -> WAY
            else -> null // 15201: a carpool lane's diamond
        }

        /** The kind of a shape by its type chain, or null for what is not drawn: a tunnel, the ground's own shapes, a carpool lane (its lines are enough). */
        fun ofArea(type: IntArray): GStreetKind? {
            fun has(vararg t: Int) = t.any { it in type }
            return when {
                has(3430) || GStreets.isHall(type) -> STATION
                !has(3508) || has(3548) -> null
                has(3648) -> WALK
                has(3531) -> VERGE
                has(3530) -> STRIP
                has(3545) -> if (has(3551, 3552, 3572)) FWY else if (has(3565)) TRUNK else if (has(3553, 3554)) LANE else ROAD // 3570, a way for people on foot, wears the street's color by day too (56 of 60 shapes)
                has(3580) -> BAR
                has(3620) -> ARROW
                has(3594) -> null // the strips along a freeway's edge: Google draws nothing there
                has(3593) -> ISLE
                has(3635, 3639) -> BIKE
                has(3632, 3636, 3640) -> BUS
                has(3634, 3637, 3638, 3641, 3642) -> SIDE
                else -> null
            }
        }

        fun ofLine(type: IntArray): GStreetKind? {
            fun has(vararg t: Int) = t.any { it in type }
            return when {
                has(1025) -> TRACK // 1028 is a transit line over the tracks: Vela's own
                // A footway with pavement of its own has no line (its pavement is an area), nor has a covered passage.
                has(957) -> if (has(972)) null else if (has(967) && has(958, 961, 963)) STEPS else if (has(961)) TRAIL else if (has(963)) PATH else if (has(978)) LINK else null
                !has(3508) || has(3548) -> null
                has(3648) -> WALK_EDGE
                has(3545) -> if (has(3570)) null else if (has(3553, 3554)) LANE_CURB else if (has(3565)) TRUNK_CURB else if (has(3551, 3552)) FWY_CURB else CURB // a path has no edge
                !has(3597) -> null
                has(3603, 3604, 3613, 3619) -> if (has(3598)) FWY_YELLOW else YELLOW
                has(3609, 3612) -> DASH
                has(3610) -> FWY_DASH
                else -> if (has(3598)) FWY_WHITE else WHITE
            }
        }
    }
}

/**
 * A close tile's streets as features of [GAreaJson]: `c` a [GStreetKind] name, `v` its level (0 on the ground, 1 and up on bridges), `o` the order in one level,
 * `a` an arrow's direction. SPEC 6.5.
 */
object GStreets {
    const val TILES = 17
    /** Interchanges pile up to five roads. */
    const val TOP_LEVEL = 5
    /** Over every road, so that the houses, which lie under raised streets, lie under it as well. */
    const val STATION_LEVEL = 6
    /** A tile with streets as mere lines and no pavement: the map's own roads are needed there. */
    const val LINED = "LINED"
    /** A level of streets among a pack's kinds: `v0` and up. */
    fun levelKind(level: Int) = "v$level"
    /** A hall of a station, denser than its floors (3430): the buildings 3423 of a complex (3429). */
    fun isHall(type: IntArray): Boolean = 3429 in type && 3423 in type && 3430 !in type

    /** Whether a tile without pavement still has a street, as a mere line: there the map's own must stay. Footpaths, ferries and trails (957) are none. */
    private fun lineStreets(t: GTile): Boolean = t.lines.any { 908 in it.type && 957 !in it.type }

    internal fun write(t: GTile, w: GAreaJson.Out) {
        if (t.z < TILES) return
        val paved = t.areas.any { a -> GStreetKind.ofArea(a.type)?.let { it in GStreetKind.LANE..GStreetKind.FWY } == true }
        // A park's tile may hold nothing but paths; one with streets as mere lines keeps the map's own.
        if (!paved && t.lines.none { GStreetKind.ofLine(it.type) == GStreetKind.TRACK } &&
            (lineStreets(t) || t.lines.none { l -> GStreetKind.ofLine(l.type)?.let { it >= GStreetKind.PATH } == true })) {
            if (lineStreets(t)) w.kinds += LINED
            return
        }
        fun add(k: GStreetKind, level: Int) { w.kinds += levelKind(level); w.kinds += k.name }
        for (a in t.areas) {
            val k = GStreetKind.ofArea(a.type) ?: continue
            if (k == GStreetKind.STATION) {
                // Seen through, so cut at the border: two tiles' halves must not lie over one another.
                for (p in a.polygons) p.map { GRoadClip.ring(it, t.extent) }.filter { it.size >= 6 }.let {
                    if (it.isNotEmpty()) { add(k, STATION_LEVEL); w.props("\"v\":$STATION_LEVEL,\"o\":${if (isHall(a.type)) 1 else 0}"); w.polygon(k.name, it) }
                }
                continue
            }
            if (a.level < 0) continue // a tunnel
            val l = a.level.coerceAtMost(TOP_LEVEL)
            add(k, l); w.props("\"v\":$l,\"o\":${k.ordinal}")
            for (p in a.polygons) w.polygon(k.name, p)
        }
        for (a in t.lines) {
            val k = GStreetKind.ofLine(a.type) ?: continue
            if (a.level < 0) continue
            // Neighbors overlap a little: a dash cut at the border is not drawn twice.
            val paths = a.paths.flatMap { GRoadClip.clip(it, t.extent) }
            if (paths.isEmpty()) continue
            val l = (if (k == GStreetKind.TRACK) a.level / 10 else a.level).coerceAtMost(TOP_LEVEL)
            add(k, l); w.props("\"v\":$l,\"o\":${k.ordinal}")
            w.lines(k.name, paths)
        }
        for (n in t.names) {
            val k = GStreetKind.ofName(n) ?: continue
            val (x, y, deg) = middle(n.path!!)
            if (x !in 0 until t.extent || y !in 0 until t.extent) continue // the tile it stands in has it
            add(k, 0); w.props("\"v\":0,\"o\":${k.ordinal},\"a\":$deg")
            w.spot(k.name, x, y)
        }
        w.props("")
    }

    /** The middle of a path, x and y, and its direction there in degrees clockwise from north. */
    internal fun middle(p: IntArray): IntArray {
        fun long(i: Int) = kotlin.math.hypot((p[2 * i + 2] - p[2 * i]).toDouble(), (p[2 * i + 3] - p[2 * i + 1]).toDouble())
        val n = p.size / 2 - 1
        var left = (0 until n).sumOf(::long) / 2
        var i = 0
        while (i < n - 1 && left > long(i)) left -= long(i++)
        val f = if (long(i) == 0.0) 0.0 else left / long(i)
        val dx = p[2 * i + 2] - p[2 * i]; val dy = p[2 * i + 3] - p[2 * i + 1]
        val deg = Math.round(Math.toDegrees(kotlin.math.atan2(dx.toDouble(), -dy.toDouble()))).toInt()
        return intArrayOf(Math.round(p[2 * i] + f * dx).toInt(), Math.round(p[2 * i + 1] + f * dy).toInt(), (deg + 360) % 360)
    }
}

/** The parts of a tile's line inside its square. */
internal object GRoadClip {
    /** A ring cut to the tile's square, one side after the other; empty when nothing is left. */
    fun ring(ring: IntArray, e: Int): IntArray {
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
                    for (k in 0..1) out += Math.round(r[2 * j + k] + f * (r[2 * i + k] - r[2 * j + k])).toInt()
                }
                if (b >= 0) { out += r[2 * i]; out += r[2 * i + 1] }
            }
            r = out.toIntArray()
        }
        return r
    }

    internal fun clip(p: IntArray, e: Int): List<IntArray> {
        if (p.indices.all { p[it] in 0..e }) return listOf(p)
        val out = ArrayList<IntArray>()
        var run = ArrayList<Int>()
        fun end() { if (run.size >= 4) out += run.toIntArray(); run = ArrayList() }
        for (i in 0 until p.size / 2 - 1) {
            val x = p[2 * i].toDouble(); val y = p[2 * i + 1].toDouble()
            val dx = p[2 * i + 2] - x; val dy = p[2 * i + 3] - y
            var a = 0.0; var b = 1.0
            for ((d, q) in listOf(-dx to x, dx to e - x, -dy to y, dy to e - y)) {
                if (d == 0.0) { if (q < 0) { a = 1.0; b = 0.0 } } else if (d < 0) a = maxOf(a, q / d) else b = minOf(b, q / d)
            }
            if (a >= b) { end(); continue }
            if (a > 0 || run.isEmpty()) { end(); run.add(Math.round(x + a * dx).toInt()); run.add(Math.round(y + a * dy).toInt()) }
            run.add(Math.round(x + b * dx).toInt()); run.add(Math.round(y + b * dy).toInt())
            if (b < 1) end()
        }
        end()
        return out
    }
}
