package app.vela.core.data

import app.vela.core.model.LatLng
import app.vela.core.model.bearingTo
import app.vela.core.model.destinationPoint
import app.vela.core.model.distanceTo
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * Turns OpenStreetMap's road tags into the paint of a street: zebra crosswalks, dashed white lane lines, a solid center line,
 * the edge lines of a freeway, a turn arrow per lane before an intersection, stop lines, bike lanes, and the median between the two
 * halves of a divided road.
 *
 * Line marks carry an offset from the way's centerline in meters (positive = right of the way's
 * direction) so the map draws them at real scale; arrows and stop lines are placed geometry. Only
 * ways that say how many lanes they have (a lane count, per-direction counts or turn lanes) get lane
 * lines; a two-way street of tertiary class or above, or with painted bike lanes, gets a center line
 * untagged. Markings stop [JUNCTION_TRIM_M] short of an intersection and [CROSSWALK_LINE_GAP_M] before a
 * crosswalk band. Crosswalks run curb to curb ([clipToKerbs]), square to the road ([zebraBars]).
 *
 * The sizes were measured on the street paint Google Maps draws at close zoom.
 * Read from Overpass by squares that stay on the phone ([PaintSquares]), or from a California bake
 * (`scripts/bake-painted-roads.sh`) with a developer dial.
 */
object PaintedRoads {
    /** EDGE: a solid white line along the road's edge (rule L5, [PaintedRoadRules]). */
    enum class Kind { SURFACE, MEDIAN, CENTER, LANE, BIKE, CROSSWALK, STOP, ARROW, EDGE, CASING, INTERSECTION }
    enum class Color { WHITE, YELLOW, CREAM }
    /** How a painted crossing is drawn: transverse zebra bars, two lines across the road, or two rows of dashed blocks ([PaintConvention.crossingStyle]). */
    enum class CrossStyle { ZEBRA, LINES, DASHES }

    /** [widthM]: SURFACE and MEDIAN width. [icon], [rotDeg]: ARROW only (one point). [color]: CENTER only (L2). */
    data class Mark(
        val kind: Kind,
        val points: List<LatLng>,
        val offsetM: Double = 0.0,
        val widthM: Double = 0.0,
        val icon: String = "",
        val rotDeg: Double = 0.0,
        val color: Color = Color.WHITE,
        /** CROSSWALK only: the evidence the generator drew it from, "way" (a mapped crossing way), "node" (a crossing node) or "tile" (Google's street tiles). */
        val source: String = "",
        /** The way is a motorway or trunk (links included): the layer paints it in the freeway deck color and dashes. */
        val freeway: Boolean = false,
        /** The way's OSM layer: a bridge counts as at least 1, a ground road 0. The layer draws bridge paint above the basemap's bridges. */
        val layer: Int = 0,
        /** CROSSWALK only: how the crossing is drawn. */
        val style: CrossStyle = CrossStyle.ZEBRA,
    )

    data class Way(val tags: Map<String, String>, val points: List<LatLng>)
    data class Node(val tags: Map<String, String>, val point: LatLng)

    /** Freeway paint: edge lines sit 0.84 m inside the deck edge, 0.15 m wide; a casing 0.3 m wider than the deck. */
    const val FREEWAY_EDGE_IN_M = 0.84
    const val FREEWAY_EDGE_W_M = 0.15
    const val FREEWAY_CASING_EXTRA_M = 0.3
    /** Countries whose freeways have a cream (yellow) left edge line; everywhere else it is white. */
    private val CREAM_EDGE = setOf("US", "CA", "GB")

    /** A total content order of ways and nodes (tags, then every coordinate), so any order of the same input sorts to one order. */
    private val WAY_ORDER: Comparator<Way> = Comparator { x, y ->
        var c = x.tags.toSortedMap().toString().compareTo(y.tags.toSortedMap().toString())
        if (c == 0) c = x.points.size.compareTo(y.points.size)
        var i = 0
        while (c == 0 && i < x.points.size) {
            c = x.points[i].lat.compareTo(y.points[i].lat)
            if (c == 0) c = x.points[i].lng.compareTo(y.points[i].lng)
            i++
        }
        c
    }
    private val NODE_ORDER: Comparator<Node> = compareBy<Node> { it.tags.toSortedMap().toString() }.thenBy { it.point.lat }.thenBy { it.point.lng }

    /**
     * Sorts ways and nodes into a content order before building, so any order of the same input gives the same marks. Off by default:
     * a way carries no OSM id, so the order is by tags and exact coordinates, and a source that snaps coordinates to a tile
     * grid (the hosted road tiles) sorts differently from the exact one, which lowered the tile-against-Overpass parity (sf_08 4 to 10 marks left
     * over, par_01 0 to 10). Whatever the setting, the same input in the same order always builds the same marks (every iterated map keeps insertion order).
     */
    @Volatile var canonicalOrder = false
    /** A median's partner lies this share of the distance along the heading at most (0.5 = 60 degrees off the heading's normal): beside, not ahead. */
    private const val MEDIAN_MAX_ALONG = 0.5

    /** A motorway or trunk, links included. */
    fun isFreeway(t: Map<String, String>): Boolean = t["highway"]?.removeSuffix("_link").let { it == "motorway" || it == "trunk" }
    /** No paint on a tunnel or any way below ground level (layer under 0). */
    fun isUnderground(t: Map<String, String>): Boolean {
        val tn = t["tunnel"]
        if (tn != null && tn != "no") return true
        return (t["layer"]?.trim()?.toIntOrNull() ?: 0) < 0
    }
    /** The OSM layer a way's paint belongs to: a bridge is at least 1, anything else its own `layer` value (0 when absent). */
    fun paintLayer(t: Map<String, String>): Int {
        val ly = t["layer"]?.trim()?.toIntOrNull() ?: 0
        val br = t["bridge"]
        return if (br != null && br != "no") maxOf(ly, 1) else ly
    }

    /** Typical US travel-lane width, and how far a bike lane's middle sits outside the last lane. */
    const val LANE_M = 3.3
    const val BIKE_OUT_M = 0.9
    /** How far markings stop short of an intersection: half a crossing street plus a crosswalk. */
    const val JUNCTION_TRIM_M = 8.0
    /** Stop lines sit just behind the crosswalk; arrows a little further back. */
    const val STOP_BACK_M = 8.5
    const val ARROW_BACK_M = 18.0

    // Crosswalk style, from 336 crossings in six US cities. Bars lie along the road; the band runs curb to curb.
    /** Bar width, median 0.86 m (p10 0.82, p90 0.88), the same in every city and road class. */
    const val ZEBRA_BAR_M = 0.86
    /** Bar pitch center to center, median 1.50 m (p10 1.48, p90 1.51). */
    const val ZEBRA_STEP_M = 1.50
    /** Band width (the bars' length along the road), median 5.1 m (p25 4.3, p75 6.4). Road class, lane count,
     *  city and crossing length do not predict it (correlation with length 0.3), so every band takes the median. */
    const val ZEBRA_BAND_M = 5.1

    /**
     * Band depth along the road for a walk of [walkM] meters. From 993 crossings in six countries: bars 0.86 m wide
     * every 1.50 m everywhere, depth median 4.33 m (p10 2.9, p90 6.4) and growing with the walk: 3.7 m under 8 m, 4.3 m at 8 to 16 m, 4.8 m at 16 to 22 m,
     * 5.0 m beyond. The fit 3.4 + 0.075 x walk, kept between 3.6 and 5.2 m, follows those medians. [zebraBars] with `fit` draws it.
     */
    fun bandDepth(walkM: Double): Double = (3.4 + 0.075 * walkM).coerceIn(3.6, 5.2)
    /** Two-line crossing (GB, AU, NZ signals): each line's width; dashed-block crossing (NL): block width and the block's length along the walk. */
    const val CROSSLINE_W_M = 0.3
    const val CROSSDASH_W_M = 0.5
    const val CROSSDASH_M = 0.6
    /** An end bar cut by the curb narrower than this is left out (end bars are cut at the curb, not dropped). */
    const val ZEBRA_MIN_PART_M = 0.2
    /** Lane and center lines stop this far before a crosswalk band: solid lines end a median 0.25 m from the band. */
    const val CROSSWALK_LINE_GAP_M = 0.25
    /** A mapped crossing way end that is not a barrier=kerb vertex runs on toward the sidewalk; it is pulled in by
     *  the median overshoot of such ends past the real end bar, 1.7 m. */
    const val NO_KERB_TRIM_M = 1.7

    /**
     * The zebra bars of one crossing [line] (curb to curb), as 4-corner rings in order. Bars are [ZEBRA_BAR_M]
     * wide along the walk every [ZEBRA_STEP_M], centered on the walk's middle, and [ZEBRA_BAND_M] long across it;
     * the two end bars are cut at the line's ends (a partial bar at each curb) and a cut
     * piece under [ZEBRA_MIN_PART_M] is dropped. [scale] stretches the walk about its middle and the bar length
     * (the immersive view draws roads [scale] wide); bar width and pitch stay in real meters.
     */
    fun zebraBars(line: List<LatLng>, scale: Double = 1.0, fit: Boolean = false, style: CrossStyle = CrossStyle.ZEBRA): List<List<LatLng>> {
        if (line.size < 2) return emptyList()
        val lat0 = line[0].lat; val lng0 = line[0].lng
        val kx = 111_320.0 * Math.cos(Math.toRadians(lat0)); val ky = 110_540.0
        var cx = 0.0; var cy = 0.0
        for (p in line) { cx += (p.lng - lng0) * kx; cy += (p.lat - lat0) * ky }
        cx /= line.size; cy /= line.size
        val xs = DoubleArray(line.size) { cx + ((line[it].lng - lng0) * kx - cx) * scale }
        val ys = DoubleArray(line.size) { cy + ((line[it].lat - lat0) * ky - cy) * scale }
        val seg = DoubleArray(line.size - 1) { Math.hypot(xs[it + 1] - xs[it], ys[it + 1] - ys[it]) }
        val total = seg.sum()
        if (total < ZEBRA_MIN_PART_M) return emptyList()
        val half = (if (fit) bandDepth(total / scale) else ZEBRA_BAND_M) * scale / 2
        val hw = ZEBRA_BAR_M / 2
        val k = Math.ceil((total / 2 + hw) / ZEBRA_STEP_M).toInt()
        val out = ArrayList<List<LatLng>>(2 * k + 1)
        fun at(d0: Double): DoubleArray {
            var d = d0; var i = 0
            while (i < seg.size - 1 && d > seg[i]) { d -= seg[i]; i++ }
            val l = seg[i].coerceAtLeast(1e-6)
            val ux = (xs[i + 1] - xs[i]) / l; val uy = (ys[i + 1] - ys[i]) / l
            return doubleArrayOf(xs[i] + ux * d, ys[i] + uy * d, ux, uy)
        }
        fun ll(x: Double, y: Double) = LatLng(lat0 + y / ky, lng0 + x / kx)
        fun bar(a: Double, b: Double) {
            val p = at((a + b) / 2)
            val ux = p[2]; val uy = p[3]; val nx = -uy; val ny = ux
            val h = (b - a) / 2
            out += listOf(
                ll(p[0] - ux * h - nx * half, p[1] - uy * h - ny * half),
                ll(p[0] + ux * h - nx * half, p[1] + uy * h - ny * half),
                ll(p[0] + ux * h + nx * half, p[1] + uy * h + ny * half),
                ll(p[0] - ux * h + nx * half, p[1] - uy * h + ny * half),
            )
        }
        if (style != CrossStyle.ZEBRA) {
            // Two lines across the road ([CROSSLINE_W_M] wide, the band apart) or the same two rows cut into dashes ([CROSSDASH_M] on, [CROSSDASH_M] off).
            val lw = if (style == CrossStyle.LINES) CROSSLINE_W_M else CROSSDASH_W_M
            for (side in intArrayOf(-1, 1)) {
                val off = side * (half - lw / 2)
                fun strip(a: Double, b: Double) {
                    val p = at((a + b) / 2); val ux = p[2]; val uy = p[3]; val nx = -uy; val ny = ux
                    val h = (b - a) / 2
                    val cxx = p[0] + nx * off; val cyy = p[1] + ny * off
                    out += listOf(
                        ll(cxx - ux * h - nx * lw / 2, cyy - uy * h - ny * lw / 2), ll(cxx + ux * h - nx * lw / 2, cyy + uy * h - ny * lw / 2),
                        ll(cxx + ux * h + nx * lw / 2, cyy + uy * h + ny * lw / 2), ll(cxx - ux * h + nx * lw / 2, cyy - uy * h + ny * lw / 2),
                    )
                }
                if (style == CrossStyle.LINES) strip(0.0, total) else {
                    val n = Math.rint((total - CROSSDASH_M) / (2 * CROSSDASH_M)).toInt().coerceAtLeast(0) + 1
                    val step = if (n > 1) (total - CROSSDASH_M) / (n - 1) else 0.0
                    for (i in 0 until n) strip(i * step, i * step + CROSSDASH_M)
                }
            }
            return out
        }
        if (fit && total >= ZEBRA_BAR_M + ZEBRA_STEP_M) {
            // Whole bars only: the nearest whole number of 1.5 m pitches, spread evenly so both end bars are complete and flush with the curbs.
            val n = Math.rint((total - ZEBRA_BAR_M) / ZEBRA_STEP_M).toInt() + 1
            val step = (total - ZEBRA_BAR_M) / (n - 1)
            for (i in 0 until n) bar(i * step, i * step + ZEBRA_BAR_M)
            return out
        }
        for (i in -k..k) {
            val mid = total / 2 + i * ZEBRA_STEP_M
            val a = (mid - hw).coerceAtLeast(0.0); val b = (mid + hw).coerceAtMost(total)
            if (b - a < ZEBRA_MIN_PART_M) continue
            bar(a, b)
        }
        return out
    }

    private val CENTERED_CLASSES = setOf("tertiary", "secondary", "primary", "trunk")
    /** The classes whose lane dividers and arrows the 2D drive paints (includes multi-lane tertiary arterials). */
    private val DRIVE_PAINT_CLASSES = setOf("motorway", "trunk", "primary", "secondary", "tertiary")
    private val NO_LANE_LINES = setOf("service", "living_street", "track", "path", "footway", "cycleway", "pedestrian", "steps")
    private val JUNCTION_CLASSES = Regex("^(motorway|trunk|primary|secondary|tertiary|unclassified|residential|living_street)(_link)?$")

    private fun key(p: LatLng) = Math.round(p.lat * 1e7) * 3_600_000_000L + Math.round(p.lng * 1e7)

    /** A way's carriageway in its own frame: offsets right of the way's direction, meters. */
    private class Layout(
        val oneway: Boolean, val reversed: Boolean, val fwd: Int, val bwd: Int, val both: Int,
        val width: Double, val center: Double, val painted: Boolean,
        val turnFwd: List<String>?, val turnBwd: List<String>?,
        val bikeRight: Boolean, val bikeLeft: Boolean,
    ) {
        val left get() = -width / 2
    }

    private fun turnList(v: String?): List<String>? = v?.split('|')?.map { it.trim() }

    private fun layout(t: Map<String, String>): Layout? {
        val hw = t["highway"] ?: return null
        if (!JUNCTION_CLASSES.matches(hw)) return null
        val reversed = t["oneway"] == "-1"
        val oneway = t["oneway"] in setOf("yes", "true", "1", "-1") || t["junction"] == "roundabout" ||
            hw == "motorway" || hw.endsWith("_link") && t["oneway"] != "no"
        val turnFwd = turnList(if (oneway) t["turn:lanes"] ?: t["turn:lanes:forward"] else t["turn:lanes:forward"])
        val turnBwd = if (oneway) null else turnList(t["turn:lanes:backward"])
        val lanes = t["lanes"]?.trim()?.toIntOrNull()?.takeIf { it in 1..10 }
        val both = t["lanes:both_ways"]?.toIntOrNull()?.coerceIn(0, 1) ?: 0
        val fwd: Int; val bwd: Int
        if (oneway) { fwd = lanes ?: turnFwd?.size ?: 1; bwd = 0 } else {
            val f = t["lanes:forward"]?.toIntOrNull() ?: turnFwd?.size
            val b = t["lanes:backward"]?.toIntOrNull() ?: turnBwd?.size
            val total = lanes ?: ((f ?: 1) + (b ?: 1) + both)
            val rest = (total - both).coerceAtLeast(2)
            fwd = f ?: (b?.let { (rest - it).coerceAtLeast(1) } ?: (rest + 1) / 2)
            bwd = b ?: (rest - fwd).coerceAtLeast(1)
        }
        fun lane(v: String?) = v == "lane"
        val bikeRight = lane(t["cycleway:right"]) || lane(t["cycleway:both"]) || lane(t["cycleway"])
        val bikeLeft = lane(t["cycleway:left"]) || lane(t["cycleway:both"]) || (lane(t["cycleway"]) && !oneway)
        val counted = lanes != null || t.containsKey("lanes:forward") || t.containsKey("lanes:backward") || turnFwd != null || turnBwd != null
        val painted = hw !in NO_LANE_LINES && (counted || (!oneway && (hw in CENTERED_CLASSES || bikeRight || bikeLeft)))
        val width = (fwd + bwd + both) * LANE_M
        return Layout(oneway, reversed, fwd, bwd, both, width, -width / 2 + bwd * LANE_M, painted, turnFwd, turnBwd, bikeRight, bikeLeft)
    }

    /** Points where streets cross: shared by three or more streets, or by two with different names.
     *  Service roads and driveways do not count, or every driveway would cut the center line. */
    private fun junctions(ways: List<Way>): Set<Long> {
        val names = HashMap<Long, MutableList<String>>()
        for ((i, w) in ways.withIndex()) {
            val hw = w.tags["highway"] ?: continue
            if (!JUNCTION_CLASSES.matches(hw)) continue
            val nm = w.tags["name"] ?: w.tags["ref"] ?: "#$i"
            for (p in w.points.toSet()) names.getOrPut(key(p)) { ArrayList(2) } += nm
        }
        return names.filterValues { it.size >= 3 || (it.size == 2 && it[0] != it[1]) }.keys
    }

    /** [pts] cut at junction vertices, whole: (piece, starts at a junction, ends at a junction). */
    private fun rawPieces(pts: List<LatLng>, jn: Set<Long>): List<Triple<List<LatLng>, Boolean, Boolean>> {
        val cuts = pts.indices.filter { it == 0 || it == pts.size - 1 || key(pts[it]) in jn }
        return (0 until cuts.size - 1).map { c ->
            val piece = pts.subList(cuts[c], cuts[c + 1] + 1)
            Triple(piece, key(piece.first()) in jn, key(piece.last()) in jn)
        }
    }

    /** [piece] with [start] m cut off its start and [end] m off its end (0 leaves the end), null when nothing is left. */
    private fun trimEnds(piece: List<LatLng>, start: Double, end: Double): List<LatLng>? {
        var p: List<LatLng> = piece
        if (start > 0) p = trimStart(p, start) ?: return null
        if (end > 0) p = trimStart(p.reversed(), end)?.reversed() ?: return null
        return p.takeIf { it.size >= 2 }
    }

    /** [pts] cut at junction vertices, each piece trimmed [JUNCTION_TRIM_M] at a junction end. */
    private fun pieces(pts: List<LatLng>, jn: Set<Long>): List<Triple<List<LatLng>, Boolean, Boolean>> =
        rawPieces(pts, jn).mapNotNull { (piece, startJ, endJ) ->
            trimEnds(piece, if (startJ) JUNCTION_TRIM_M else 0.0, if (endJ) JUNCTION_TRIM_M else 0.0)?.let { Triple(it, startJ, endJ) }
        }

    /**
     * Distance from a junction end of [piece] ([atStart] or the other end) to the nearest crosswalk band that crosses this
     * road within [BAND_SEARCH_M], plus half the band and [PaintedRoadRules.STOP_PAST_BAND_M] (rule S3): where the lines stop.
     * [band]'s distance alone is returned with [justBand]. Null when no band belongs to this road there.
     */
    private fun bandStop(piece: List<LatLng>, atStart: Boolean, bands: List<Band>, justBand: Boolean = false): Double? {
        if (bands.isEmpty() || piece.size < 2) return null
        val pts = if (atStart) piece else piece.reversed()
        val lat0 = pts[0].lat; val lng0 = pts[0].lng
        val kx = 111_320.0 * Math.cos(Math.toRadians(lat0)); val ky = 110_540.0
        val xs = DoubleArray(pts.size) { (pts[it].lng - lng0) * kx }
        val ys = DoubleArray(pts.size) { (pts[it].lat - lat0) * ky }
        var best: Double? = null; var bestHalf = 0.0
        for (b in bands) {
            val bx = (b.c.lng - lng0) * kx; val by = (b.c.lat - lat0) * ky
            var cum = 0.0
            for (i in 0 until pts.size - 1) {
                val dx = xs[i + 1] - xs[i]; val dy = ys[i + 1] - ys[i]
                val l = Math.hypot(dx, dy)
                if (l < 1e-6) continue
                val ux = dx / l; val uy = dy / l
                val raw = (bx - xs[i]) * ux + (by - ys[i]) * uy
                if (raw < -1.0 || raw > l + 1.0) { cum += l; continue } // the band is not abreast of this stretch
                val t = raw.coerceIn(0.0, l)
                val lateral = Math.abs((bx - xs[i]) * uy - (by - ys[i]) * ux)
                val along = cum + t
                // The band lies along this road (its axis is the road's direction) and its walk reaches the road.
                if (lateral <= b.halfWalk + 2.0 && Math.abs(ux * b.ux + uy * b.uy) >= BAND_PARALLEL && along <= BAND_SEARCH_M &&
                    (best == null || along < best)) { best = along; bestHalf = b.halfWalk }
                cum += l
            }
        }
        return best?.let { if (justBand) it else it + bandDepth(2 * bestHalf) / 2 + PaintedRoadRules.STOP_PAST_BAND_M }
    }

    private fun trimStart(pts: List<LatLng>, m: Double): List<LatLng>? {
        var left = m
        for (i in 0 until pts.size - 1) {
            val seg = pts[i].distanceTo(pts[i + 1])
            if (seg > left) {
                val t = left / seg
                val cut = LatLng(pts[i].lat + (pts[i + 1].lat - pts[i].lat) * t, pts[i].lng + (pts[i + 1].lng - pts[i].lng) * t)
                return listOf(cut) + pts.subList(i + 1, pts.size)
            }
            left -= seg
        }
        return null // shorter than the trim: nothing left to paint
    }

    /** The point [m] meters along [pts] and the heading there, or null past the end. */
    private fun along(pts: List<LatLng>, m: Double): Pair<LatLng, Double>? {
        var left = m
        for (i in 0 until pts.size - 1) {
            val seg = pts[i].distanceTo(pts[i + 1])
            if (seg >= left && seg > 0) {
                val t = left / seg
                val p = LatLng(pts[i].lat + (pts[i + 1].lat - pts[i].lat) * t, pts[i].lng + (pts[i + 1].lng - pts[i].lng) * t)
                return p to pts[i].bearingTo(pts[i + 1])
            }
            left -= seg
        }
        return null
    }

    /** S3: a band counts for a junction end when it lies within this far along the road, at most 35 degrees off parallel. */
    private const val BAND_SEARCH_M = 35.0
    private val BAND_PARALLEL = Math.cos(Math.toRadians(35.0))
    /** A junction end with no crosswalk band keeps the old trim. */
    private const val NO_BAND_TRIM_M = JUNCTION_TRIM_M

    /** A crossing within this far of a road is read against that road's direction. */
    private const val SQUARE_ROAD_M = 15.0
    /** A mapped line more than this many degrees off square runs along its road, not across it (a sidewalk stub), and is dropped; every other crossing is squared. */
    private const val SQUARE_MAX_DEG = 70.0
    /** A line this far off square whose middle is within [SCRAMBLE_M] of a junction point is the diagonal of an all-way crossing: squared, it would sit in the junction box. */
    private const val SCRAMBLE_DEG = 42.0
    private const val SCRAMBLE_M = 4.0
    /** A side road under a crossing, meters: an alley or a parking entrance, wider than the hairline the map draws for it. */
    private const val SERVICE_M = 5.0
    /** Roads the paint reads only where a marked crossing touches them ([crossedSideRoads]). */
    private val SIDE_ROADS = setOf("service", "busway")
    /** Share along a segment, with slack: a crossing usually meets its road exactly at a shared vertex, which rounding can put just off both segments. */
    private fun onSeg(t: Double) = t >= -1e-6 && t <= 1.0 + 1e-6
    /** Minimum |sin(angle)| between a crosswalk and a road segment (~33°) so parallel cross streets are never absorbed into a crossing's span. */
    private const val CROSS_MIN_SIN = 0.55
    /** A median/island gap wider than this between two carriageways splits a long OSM crossing way into separate per-carriageway bands (never painting zebra bars across grass/medians). */
    private const val SPLIT_GAP_M = 2.5
    /** Test dial: the crossings of before this work (squared only 0.5 to 55 degrees off, no cut to the road, no mouth shift, no clash pull). */
    internal var legacyCrossings = false
    /** Two bands at one junction keep at least this much clear between them. */
    private const val BAND_CLEAR_M = 0.5
    /** A crossing node whose band lands within this of a mapped crossing way's band is that crossing. */
    private const val NODE_DUPLICATE_M = 2.5
    /** What is left of a line between two crosswalks or two corners, shorter than this, is not drawn: one dash says nothing. */
    private const val SCRAP_M = 5.0
    private const val ARROW_MOST_BACK_M = 25.0
    /** Half an arrow and a little air. */
    private const val ARROW_HALF_M = 3.0
    private const val SHORTEN_M = 0.1
    private const val MIN_WALK_M = 2.4
    /** A walk off a tile runs this much further each way, so its bars end at our road's edge and not at Google's. */
    private const val WALK_REACH_M = 2.0
    /** On a slant of more than this it crosses some other road than the one it was put on. */
    private const val WALK_MAX_DEG = 20.0
    /** A walk this close along the road to a crossing OpenStreetMap has is that crossing: of 1,188 on tiles of eight cities 1,056 lay within 7 m of one, 8 from
     *  7 to 12 m away and the rest farther. */
    private const val SAME_ALONG_M = 10.0
    private const val SAME_MIDDLE_M = 5.0
    /** The road is drawn as a surface line 0.6 m wider than its modeled width, so a crossing runs to 0.3 m past the modeled edge: edge to edge of what the app draws. */
    private const val DRAWN_EDGE_M = 0.3
    /** Two pieces of one crossing on one axis within this gap (a narrow painted divider) are one band; wider real medians stay split. */
    private const val MERGE_GAP_M = 2.2
    private const val MERGE_AXIS_M = 1.6
    /** A band slides along its road at most this far to clear a neighbor; past that the one with fewer bars is shortened. */
    private const val SLIDE_MAX_M = 2.0

    /** The width a road is drawn at on the map, in the app's meters at 40 degrees latitude ([mapWidthM] turns them into meters on the ground). The
     *  same table as the app's `RoadWidths`, which `StreetPaintTest` holds together. */
    fun basemapWidth40M(t: Map<String, String>, oneway: Boolean): Double {
        val hw = t["highway"].orEmpty()
        return when {
            hw == "motorway" -> if (oneway) 12.0 else 22.0
            hw.endsWith("_link") -> if (oneway) 6.0 else 8.0
            hw == "trunk" || hw == "primary" -> if (oneway) 10.0 else 20.0
            hw == "secondary" || hw == "tertiary" -> if (oneway) 9.0 else 16.0
            hw in SIDE_ROADS -> 3.5
            else -> 11.5
        }
    }

    /** [basemapWidth40M] of [w] on the ground: the map sizes a road for 40 degrees and draws it so at every latitude. */
    private fun mapWidthM(w: Way, l: Layout?): Double =
        basemapWidth40M(w.tags, l?.oneway ?: false) * Math.cos(Math.toRadians(w.points[0].lat)) / Math.cos(Math.toRadians(40.0))

    /** A motorway, or a ramp on a bridge: the crossing belongs to the street under it. A ramp on the ground (a ramp end, a slip lane) is crossed like any street. */
    private fun neverCrossed(t: Map<String, String>): Boolean {
        val hw = t["highway"]
        return hw == "motorway" || hw == "motorway_link" && paintLayer(t) != 0
    }

    /** A bend this sharp in a mapped crossing way is a street corner. */
    private const val CORNER_DEG = 50.0

    /**
     * One crossing way drawn round a junction (three sides, or all four as a closed ring) is one crossing per side: cut at its street corners.
     * Read end to end such a way is a line across the junction, or no line at all, and every one of its crossings was lost.
     */
    internal fun legs(pts: List<LatLng>): List<List<LatLng>> {
        fun corner(a: LatLng, b: LatLng, c: LatLng) = abs((b.bearingTo(c) - a.bearingTo(b) + 540.0) % 360.0 - 180.0) > CORNER_DEG
        val cuts = (1 until pts.size - 1).filter { corner(pts[it - 1], pts[it], pts[it + 1]) }
        if (cuts.isEmpty()) return listOf(pts)
        val out = ArrayList<List<LatLng>>(cuts.size + 1)
        var from = 0
        for (i in cuts + (pts.size - 1)) { out += pts.subList(from, i + 1); from = i }
        // A ring that starts in the middle of a side: its last and first piece are that side.
        if (key(pts.first()) == key(pts.last()) && !corner(pts[pts.size - 2], pts[0], pts[1])) out[0] = out.removeAt(out.size - 1) + out[0].drop(1)
        return out
    }

    /**
     * A mapped crossing way cut to the road surface. With two or more barrier=kerb vertices it runs from the first
     * to the last of them (the curbs). An end that is not a kerb runs on toward the sidewalk and is pulled in
     * [NO_KERB_TRIM_M] (at most a quarter of the way's length). [kerbs] empty means the input carries no kerb
     * vertices at all (the bake), and the way is kept as mapped.
     */
    private fun clipToKerbs(pts: List<LatLng>, kerbs: Set<Long>): List<LatLng> {
        if (kerbs.isEmpty() || pts.size < 2) return pts
        val idx = pts.indices.filter { key(pts[it]) in kerbs }
        if (idx.size >= 2) return if (idx.last() > idx.first()) pts.subList(idx.first(), idx.last() + 1) else pts
        var p = pts; var trimStart = true; var trimEnd = true
        if (idx.size == 1) {
            val i = idx[0]
            val toStart = (1..i).sumOf { pts[it - 1].distanceTo(pts[it]) }
            val toEnd = (i + 1 until pts.size).sumOf { pts[it - 1].distanceTo(pts[it]) }
            if (toStart <= toEnd) { p = pts.subList(i, pts.size); trimStart = false } else { p = pts.subList(0, i + 1); trimEnd = false }
            if (p.size < 2) return pts
        }
        val len = (1 until p.size).sumOf { p[it - 1].distanceTo(p[it]) }
        val t = minOf(NO_KERB_TRIM_M, len / 4)
        if (trimStart) p = trimStart(p, t) ?: return pts
        if (trimEnd) p = trimStart(p.reversed(), t)?.reversed() ?: return pts
        return p
    }

    /** A crosswalk band on the road: [c] the walk's middle, (ux, uy) the unit direction along the road (meters east,
     *  north), [halfWalk] half the walk's length. */
    private class Band(val c: LatLng, val ux: Double, val uy: Double, val halfWalk: Double)

    /** The bands within [m] of the box of [pts]. */
    private fun bandsAt(pts: List<LatLng>, bands: List<Band>, m: Double): List<Band> {
        val up = m / 110_000; val side = up / Math.cos(Math.toRadians(pts[0].lat)).coerceAtLeast(0.05)
        val s = pts.minOf { it.lat } - up; val n = pts.maxOf { it.lat } + up; val w = pts.minOf { it.lng } - side; val e = pts.maxOf { it.lng } + side
        return bands.filter { it.c.lat in s..n && it.c.lng in w..e }
    }

    private fun bandOf(walk: List<LatLng>): Band? {
        val a = walk.first(); val b = walk.last()
        val kx = 111_320.0 * Math.cos(Math.toRadians(a.lat)); val ky = 110_540.0
        val wx = (b.lng - a.lng) * kx; val wy = (b.lat - a.lat) * ky
        val l = Math.hypot(wx, wy)
        if (l < 1.0) return null
        return Band(LatLng((a.lat + b.lat) / 2, (a.lng + b.lng) / 2), -wy / l, wx / l, l / 2)
    }

    /**
     * [piece] (a way's centerline) with the stretches inside a crosswalk band removed: the band's
     * [ZEBRA_BAND_M] along the road plus [CROSSWALK_LINE_GAP_M] on each side, across the road out to 2 m past the
     * walk's ends. Lane and center lines drawn at an offset from the piece stop at the same place, before the band
     * and not inside it. Pieces under 1 m are dropped.
     */
    private fun cutAtBands(piece: List<LatLng>, bands: List<Band>, gap: Double = CROSSWALK_LINE_GAP_M): List<List<LatLng>> {
        if (bands.isEmpty() || piece.size < 2) return listOf(piece)
        val lat0 = piece[0].lat; val lng0 = piece[0].lng
        val kx = 111_320.0 * Math.cos(Math.toRadians(lat0)); val ky = 110_540.0
        val xs = DoubleArray(piece.size) { (piece[it].lng - lng0) * kx }
        val ys = DoubleArray(piece.size) { (piece[it].lat - lat0) * ky }
        val minX = xs.min(); val maxX = xs.max(); val minY = ys.min(); val maxY = ys.max()
        val cuts = ArrayList<DoubleArray>()
        val cum = DoubleArray(piece.size)
        for (i in 1 until piece.size) cum[i] = cum[i - 1] + Math.hypot(xs[i] - xs[i - 1], ys[i] - ys[i - 1])
        for (b in bands) {
            val bx = (b.c.lng - lng0) * kx; val by = (b.c.lat - lat0) * ky
            val reach = bandDepth(2 * b.halfWalk) / 2 + gap
            val m = b.halfWalk + reach + 2.0
            if (bx < minX - m || bx > maxX + m || by < minY - m || by > maxY + m) continue
            for (i in 0 until piece.size - 1) {
                val a0 = (xs[i] - bx) * b.ux + (ys[i] - by) * b.uy
                val a1 = (xs[i + 1] - bx) * b.ux + (ys[i + 1] - by) * b.uy
                var t0: Double; var t1: Double
                if (Math.abs(a1 - a0) < 1e-9) {
                    if (Math.abs(a0) > reach) continue
                    t0 = 0.0; t1 = 1.0
                } else {
                    val ta = (-reach - a0) / (a1 - a0); val tb = (reach - a0) / (a1 - a0)
                    t0 = maxOf(0.0, minOf(ta, tb)); t1 = minOf(1.0, maxOf(ta, tb))
                    if (t1 <= t0) continue
                }
                val tm = (t0 + t1) / 2
                val px = xs[i] + (xs[i + 1] - xs[i]) * tm - bx; val py = ys[i] + (ys[i + 1] - ys[i]) * tm - by
                if (Math.abs(px * b.uy - py * b.ux) > b.halfWalk + 2.0) continue
                val len = cum[i + 1] - cum[i]
                cuts += doubleArrayOf(cum[i] + t0 * len, cum[i] + t1 * len)
            }
        }
        if (cuts.isEmpty()) return listOf(piece)
        cuts.sortBy { it[0] }
        val keep = ArrayList<List<LatLng>>()
        var from = 0.0
        val total = cum.last()
        fun emit(s0: Double, s1: Double) {
            if (s1 - s0 < 1.0) return
            val pts = ArrayList<LatLng>()
            fun at(s: Double): LatLng {
                var i = 0
                while (i < piece.size - 2 && cum[i + 1] < s) i++
                val l = (cum[i + 1] - cum[i]).coerceAtLeast(1e-9)
                val t = ((s - cum[i]) / l).coerceIn(0.0, 1.0)
                return LatLng(piece[i].lat + (piece[i + 1].lat - piece[i].lat) * t, piece[i].lng + (piece[i + 1].lng - piece[i].lng) * t)
            }
            pts += at(s0)
            for (i in piece.indices) if (cum[i] > s0 && cum[i] < s1) pts += piece[i]
            pts += at(s1)
            keep += pts
        }
        for (c in cuts) {
            if (c[0] > from) emit(from, c[0])
            from = maxOf(from, c[1])
        }
        if (total > from) emit(from, total)
        return keep
    }

    /** The road's direction at a crossing is read over this much road each side of where the crossing meets it,
     *  so a vertex kink next to the crossing does not turn the bars. */
    private const val SQUARE_CHORD_M = 3.0

    /**
     * Zebra bars lie along the road, so a crossing mapped on a slant (its two ends set off from each
     * other along the road) would draw slanted bars. The crossing's road is the one its line crosses nearest its
     * middle, else the nearest road within [SQUARE_ROAD_M] of the middle (at a corner the nearest road is often
     * the cross street, which turned the bars a right angle off). It becomes a straight line through its middle at right
     * angles to that road, as long as the mapped one's width across the road (length times the cosine of the slant).
     */
    /** The roads by the cells their segments touch, so a crossing is read against the few around it and not all of a box: the same marks, without the square of the box's size. */
    internal class RoadIndex(private val roads: List<Way>) {
        private val cells = HashMap<Long, MutableList<Int>>()
        init {
            for ((n, w) in roads.withIndex()) for (i in 0 until w.points.size - 1) {
                val a = w.points[i]; val b = w.points[i + 1]
                each(minOf(a.lat, b.lat), minOf(a.lng, b.lng), maxOf(a.lat, b.lat), maxOf(a.lng, b.lng)) { c -> cells.getOrPut(c) { ArrayList(4) }.let { if (it.lastOrNull() != n) it += n } }
            }
        }
        private inline fun each(s: Double, w: Double, n: Double, e: Double, use: (Long) -> Unit) {
            for (y in Math.floor(s / CELL).toLong()..Math.floor(n / CELL).toLong()) for (x in Math.floor(w / CELL).toLong()..Math.floor(e / CELL).toLong()) use(y * 1_000_000L + x)
        }
        /** Every road that comes within [m] meters of [line]'s box, and some more, in their order. */
        fun near(line: List<LatLng>, m: Double): List<Way> {
            if (!indexed) return roads
            val up = m / 110_000; val side = up / Math.cos(Math.toRadians(line[0].lat)).coerceAtLeast(0.05)
            val out = java.util.TreeSet<Int>()
            each(line.minOf { it.lat } - up, line.minOf { it.lng } - side, line.maxOf { it.lat } + up, line.maxOf { it.lng } + side) { c -> cells[c]?.let(out::addAll) }
            return out.map { roads[it] }
        }
        private companion object { const val CELL = 0.001 }
    }
    /** Off in the test that compares both ways. */
    @Volatile internal var indexed = true
    /** How far from the middle of [line] [squareToRoad] looks. */
    private fun reachOf(line: List<LatLng>) = maxOf(SQUARE_ROAD_M, line.first().distanceTo(line.last())) + 5.0

    private class Squared(val line: List<LatLng>, val way: Way?, val roadDeg: Double, val slant: Double = 0.0)

    private fun squareToRoad(line: List<LatLng>, roads: Collection<Way>): Squared {
        val a = line.first(); val b = line.last()
        val len = a.distanceTo(b)
        if (len < 2.0) return Squared(line, null, 0.0)
        val mid = LatLng((a.lat + b.lat) / 2, (a.lng + b.lng) / 2)
        val kx = 111_320.0 * Math.cos(Math.toRadians(mid.lat)); val ky = 110_540.0
        val ex = (b.lng - a.lng) * kx / 2; val ey = (b.lat - a.lat) * ky / 2 // the chord runs -e .. +e about the middle
        var best = Double.MAX_VALUE; var bestWay: Way? = null; var bestSeg = 0; var bestT = 0.0
        val reach = maxOf(SQUARE_ROAD_M, len / 2)
        for (w in roads) {
            if (neverCrossed(w.tags)) continue
            val pts = w.points
            for (i in 0 until pts.size - 1) {
                val ax = (pts[i].lng - mid.lng) * kx; val ay = (pts[i].lat - mid.lat) * ky
                val bx = (pts[i + 1].lng - mid.lng) * kx; val by = (pts[i + 1].lat - mid.lat) * ky
                if (minOf(ax, bx) > reach || maxOf(ax, bx) < -reach || minOf(ay, by) > reach || maxOf(ay, by) < -reach) continue
                val dx = bx - ax; val dy = by - ay
                val l2 = dx * dx + dy * dy
                if (l2 < 1e-6) continue
                // Where the crossing's chord meets this segment: ax + dx t = -ex + 2 ex s (and y), t and s in 0..1.
                val den = dx * (2 * ey) - dy * (2 * ex)
                var d: Double; var t: Double
                if (Math.abs(den) > 1e-9) {
                    val qx = -ex - ax; val qy = -ey - ay
                    val tt = (qx * (2 * ey) - qy * (2 * ex)) / den
                    val ss = (qx * dy - qy * dx) / den
                    if (onSeg(tt) && onSeg(ss)) {
                        t = tt; d = Math.hypot(ax + dx * t, ay + dy * t)
                    } else {
                        val u = ((-ax) * dx + (-ay) * dy) / l2
                        t = u.coerceIn(0.0, 1.0); d = Math.hypot(ax + dx * t, ay + dy * t)
                        if (d > SQUARE_ROAD_M) continue
                        d += 1_000.0 // a road the crossing does not cross only counts when it crosses none
                    }
                } else {
                    val u = ((-ax) * dx + (-ay) * dy) / l2
                    t = u.coerceIn(0.0, 1.0); d = Math.hypot(ax + dx * t, ay + dy * t)
                    if (d > SQUARE_ROAD_M) continue
                    d += 1_000.0
                }
                if (d < best) { best = d; bestWay = w; bestSeg = i; bestT = t }
            }
        }
        val way = bestWay ?: return Squared(line, null, 0.0)
        val roadDeg = chordBearing(way.points, bestSeg, bestT, SQUARE_CHORD_M)
        val across = ((a.bearingTo(b) - roadDeg) % 180.0 + 180.0) % 180.0
        val slant = abs(across - 90.0)
        val half = len * Math.cos(Math.toRadians(slant)) / 2
        return Squared(listOf(side(mid, roadDeg, -half), side(mid, roadDeg, half)), way, roadDeg, slant)
    }

    /**
     * A squared crossing [line] cut to the actual road pavement(s) it crosses: each transversely crossed road covers its
     * modeled width ([widthOf] + 2*[edgeExtra]) about where its centerline cuts the walk. Adjacent carriageways separated by
     * <= [SPLIT_GAP_M] merge into one band; wider medians/islands split a long OSM crossing way into separate bands so zebra
     * bars NEVER stretch over grass medians, traffic islands, or empty background.
     */
    private fun splitAndCapToRoads(
        line: List<LatLng>,
        roads: Collection<Way>,
        widthOf: (Way) -> Double,
        edgeExtra: Double,
        strictContain: Boolean,
    ): List<List<LatLng>> {
        val a = line.first(); val b = line.last()
        val kx = 111_320.0 * Math.cos(Math.toRadians(a.lat)); val ky = 110_540.0
        val wx = (b.lng - a.lng) * kx; val wy = (b.lat - a.lat) * ky
        val len = Math.hypot(wx, wy)
        if (len < 2.0) return emptyList()
        val ux = wx / len; val uy = wy / len
        val mx = wx / 2; val my = wy / 2
        val hl = len / 2
        val spans = ArrayList<DoubleArray>()
        for (w in roads) {
            if (neverCrossed(w.tags)) continue
            val pts = w.points
            for (i in 0 until pts.size - 1) {
                val px = (pts[i].lng - a.lng) * kx; val py = (pts[i].lat - a.lat) * ky
                val dx = (pts[i + 1].lng - a.lng) * kx - px; val dy = (pts[i + 1].lat - a.lat) * ky - py
                val segLen = Math.hypot(dx, dy)
                if (segLen < 1e-6) continue
                val den = ux * dy - uy * dx
                // Only roads this walk crosses roughly transversely (~33°..147°): never absorb a parallel cross street or grazing ramp.
                if (Math.abs(den) / segLen < CROSS_MIN_SIN) continue
                // mid + s u = P + t d: s along the walk from its middle, t along the road segment.
                val s = ((px - mx) * dy - (py - my) * dx) / den
                val t = ((mx - px) * uy - (my - py) * ux) / (dx * uy - dy * ux)
                if (!onSeg(t) || s < -hl - 2.0 || s > hl + 2.0) continue
                val hw = widthOf(w) / 2 + edgeExtra
                spans += doubleArrayOf(s - hw, s + hw)
            }
        }
        if (spans.isEmpty()) return emptyList()
        spans.sortBy { it[0] }
        val merged = ArrayList<DoubleArray>()
        for (sp in spans) {
            if (merged.isEmpty() || sp[0] > merged.last()[1] + SPLIT_GAP_M) {
                merged += doubleArrayOf(sp[0], sp[1])
            } else {
                merged.last()[1] = maxOf(merged.last()[1], sp[1])
            }
        }
        fun at(sv: Double) = LatLng(a.lat + (my + uy * sv) / ky, a.lng + (mx + ux * sv) / kx)
        val out = ArrayList<List<LatLng>>(merged.size)
        val single = merged.size == 1
        for (iv in merged) {
            val lo = iv[0]; val hi = iv[1]
            val from: Double
            val to: Double
            if (strictContain) {
                // Drive mode / unified road surface: strictly stay inside drawn road pavement (never overhang into dark background).
                from = if (single && lo < -hl - ZEBRA_STEP_M / 2) maxOf(lo, -hl - 1.5) else maxOf(-hl, lo)
                to = if (single && hi > hl + ZEBRA_STEP_M / 2) minOf(hi, hl + 1.5) else minOf(hl, hi)
            } else if (single) {
                // Single carriageway browse mode: cut where the road ends inside the walk, and extend to drawn edge if mapped kerb stopped short inside the carriageway.
                from = if (lo < -hl - ZEBRA_STEP_M / 2) lo else maxOf(-hl, lo)
                to = if (hi > hl + ZEBRA_STEP_M / 2) hi else minOf(hl, hi)
            } else {
                // Multi-carriageway split: keep each carriageway band strictly inside both the mapped walk and its own road pavement.
                from = maxOf(-hl, lo)
                to = minOf(hl, hi)
            }
            if (to - from >= MIN_WALK_M) out += listOf(at(from), at(to))
        }
        return out
    }

    /** The roads of [roads] that a walk of [marks] crosses (by identity): the road under a crossing is drawn at its modeled width. */
    private fun crossedRoads(marks: List<Mark>, roads: List<Way>): Set<Way> {
        val out: MutableSet<Way> = java.util.Collections.newSetFromMap(java.util.IdentityHashMap())
        val walks = marks.filter { it.kind == Kind.CROSSWALK && it.points.size >= 2 }
        val index = RoadIndex(roads)
        for (m in walks) {
            val a = m.points.first(); val b = m.points.last()
            val kx = 111_320.0 * Math.cos(Math.toRadians(a.lat)); val ky = 110_540.0
            val wx = (b.lng - a.lng) * kx; val wy = (b.lat - a.lat) * ky
            for (w in index.near(listOf(a, b), 5.0)) {
                if (w in out) continue
                val pts = w.points
                for (i in 0 until pts.size - 1) {
                    val px = (pts[i].lng - a.lng) * kx; val py = (pts[i].lat - a.lat) * ky
                    val dx = (pts[i + 1].lng - a.lng) * kx - px; val dy = (pts[i + 1].lat - a.lat) * ky - py
                    val den = wx * dy - wy * dx
                    if (Math.abs(den) < 1e-9) continue
                    val s = (px * dy - py * dx) / den
                    val t = (px * wy - py * wx) / den
                    if (onSeg(s) && onSeg(t)) { out += w; break }
                }
            }
        }
        return out
    }

    /** Whether two crosswalk bands (walks [a1]..[a2] and [b1]..[b2], each [ZEBRA_BAND_M] long across) come within [margin] of each other. */
    /** Whether two walks go the same way: at a corner the crossing of the other street lies as near. */
    private fun sameWay(a: List<LatLng>, b: List<LatLng>): Boolean {
        val d = ((a[0].bearingTo(a[1]) - b[0].bearingTo(b[1])) % 180.0 + 180.0) % 180.0
        return minOf(d, 180.0 - d) < 40.0
    }

    private fun bandsClash(a1: LatLng, a2: LatLng, b1: LatLng, b2: LatLng, margin: Double): Boolean {
        if (Math.abs(a1.lat - b1.lat) > 0.0018 || Math.abs(a1.lng - b1.lng) > 0.02) return false // over 200 m: no two walks are that long
        val kx = 111_320.0 * Math.cos(Math.toRadians(a1.lat)); val ky = 110_540.0
        // Most pairs of a box are far apart: the test below on their middles, once without making anything.
        if (Math.hypot((a1.lng + a2.lng - b1.lng - b2.lng) / 2 * kx, (a1.lat + a2.lat - b1.lat - b2.lat) / 2 * ky) >
            (Math.hypot((a2.lng - a1.lng) * kx, (a2.lat - a1.lat) * ky) + Math.hypot((b2.lng - b1.lng) * kx, (b2.lat - b1.lat) * ky)) / 2 + 12.0 + margin) return false
        fun x(p: LatLng) = (p.lng - a1.lng) * kx
        fun y(p: LatLng) = (p.lat - a1.lat) * ky
        val ca = doubleArrayOf((x(a1) + x(a2)) / 2, (y(a1) + y(a2)) / 2); val cb = doubleArrayOf((x(b1) + x(b2)) / 2, (y(b1) + y(b2)) / 2)
        val la = Math.hypot(x(a2) - x(a1), y(a2) - y(a1)); val lb = Math.hypot(x(b2) - x(b1), y(b2) - y(b1))
        if (la < 1e-6 || lb < 1e-6 || Math.hypot(ca[0] - cb[0], ca[1] - cb[1]) > (la + lb) / 2 + (bandDepth(la) + bandDepth(lb)) + margin) return false
        val ua = doubleArrayOf((x(a2) - x(a1)) / la, (y(a2) - y(a1)) / la); val ub = doubleArrayOf((x(b2) - x(b1)) / lb, (y(b2) - y(b1)) / lb)
        val va = doubleArrayOf(-ua[1], ua[0]); val vb = doubleArrayOf(-ub[1], ub[0])
        val ha = doubleArrayOf(la / 2 + margin / 2, bandDepth(la) / 2 + margin / 2); val hb = doubleArrayOf(lb / 2 + margin / 2, bandDepth(lb) / 2 + margin / 2)
        for (axis in listOf(ua, va, ub, vb)) {
            val ra = ha[0] * Math.abs(ua[0] * axis[0] + ua[1] * axis[1]) + ha[1] * Math.abs(va[0] * axis[0] + va[1] * axis[1])
            val rb = hb[0] * Math.abs(ub[0] * axis[0] + ub[1] * axis[1]) + hb[1] * Math.abs(vb[0] * axis[0] + vb[1] * axis[1])
            if (Math.abs((cb[0] - ca[0]) * axis[0] + (cb[1] - ca[1]) * axis[1]) > ra + rb) return false
        }
        return true
    }

    /** Whether the walk [a] is the crossing [b] in another place: their middles as good as on each other, or side by side over the same road a few steps along it. */
    private fun sameCrossing(a: List<LatLng>, b: List<LatLng>): Boolean {
        val kx = 111_320.0 * Math.cos(Math.toRadians(a[0].lat)); val ky = 110_540.0
        val ax = (a[1].lng - a[0].lng) * kx; val ay = (a[1].lat - a[0].lat) * ky; val la = Math.hypot(ax, ay)
        val bx = (b[1].lng - b[0].lng) * kx; val by = (b[1].lat - b[0].lat) * ky; val lb = Math.hypot(bx, by)
        val dx = (b[0].lng + b[1].lng - a[0].lng - a[1].lng) / 2 * kx; val dy = (b[0].lat + b[1].lat - a[0].lat - a[1].lat) / 2 * ky
        if (Math.hypot(dx, dy) < SAME_MIDDLE_M) return true
        if (la < 1e-6 || lb < 1e-6 || Math.abs(ax * bx + ay * by) < 0.85 * la * lb) return false
        return Math.abs(dx * ay - dy * ax) / la < SAME_ALONG_M && Math.abs(dx * ax + dy * ay) / la < (la + lb) / 2
    }

    /**
     * Every crosswalk of [marks] read against its road: squared to it, split per carriageway and cut to actual drawn road
     * pavement ([splitAndCapToRoads]); two pieces end to end across a tiny painted divider become one band, a crossing node
     * on a mapped crossing is dropped, and two bands that clash are pulled apart along their own road.
     */
    private fun settleCrossings(
        marks: MutableList<Mark>,
        roads: List<Way>,
        jn: Set<Long>,
        edgeExtra: Double,
        strictContain: Boolean,
        widthOf: (Way) -> Double,
    ) {
        if (legacyCrossings) {
            for ((i, m) in marks.withIndex()) {
                if (m.kind != Kind.CROSSWALK || m.points.size < 2 || m.source != "way") continue
                val sq = squareToRoad(m.points, roads)
                if (sq.way != null && sq.slant in 0.5..55.0) marks[i] = m.copy(points = sq.line)
            }
            return
        }
        val index = RoadIndex(roads)
        val nodePts = LinkedHashMap<Long, LatLng>()
        for (w in roads) for (p in w.points) if (key(p) in jn) nodePts[key(p)] = p
        var idx = ArrayList<Int>(); var roadW = ArrayList<Double>(); val removals = ArrayList<Int>(); val degs = HashMap<Int, Double>()
        val extraMarks = ArrayList<Pair<Mark, Pair<Double, Double>>>()
        // Mapped crossing ways first, then crossing nodes: a node whose band lands on a way's band is the same crossing, drawn once. A walk off a tile comes last.
        val dropUnmatched = roads.isNotEmpty()
        for ((i, m) in marks.withIndex().sortedBy { when (it.value.source) { "tile" -> 2; "node" -> 1; else -> 0 } }) {
            if (m.kind != Kind.CROSSWALK || m.points.size < 2) continue
            val sq = squareToRoad(m.points, index.near(m.points, reachOf(m.points)))
            val tile = m.source == "tile"
            if (sq.way == null && (dropUnmatched || tile)) { removals += i; continue } // no road of any kind within SQUARE_ROAD_M
            if (tile && sq.slant > WALK_MAX_DEG) { removals += i; continue }
            if (sq.way != null && sq.slant > SQUARE_MAX_DEG) { removals += i; continue } // near-parallel sidewalk stub, not a real crossing
            if (sq.slant > SCRAMBLE_DEG) {
                val a = m.points.first(); val b = m.points.last()
                val mid = LatLng((a.lat + b.lat) / 2, (a.lng + b.lng) / 2)
                if (nodePts.values.any { it.distanceTo(mid) < SCRAMBLE_M }) { removals += i; continue }
            }
            var line = sq.line
            if (sq.way != null && line.size == 2) {
                val pieces = splitAndCapToRoads(line, index.near(line, 5.0), widthOf, edgeExtra, strictContain)
                if (pieces.isEmpty()) { removals += i; continue } // reaches no road pavement, or under MIN_WALK_M
                // Less than half of the painted walk lies on this road: it belongs to one we do not have.
                if (tile && pieces.sumOf { it[0].distanceTo(it[1]) } < (m.points[0].distanceTo(m.points[1]) - 2 * WALK_REACH_M) / 2) { removals += i; continue }
                val rw = widthOf(sq.way)
                // Re-square each split carriageway span to the specific carriageway it sits on (handles angled slip ramps beside a main road!).
                var placedFirst = false
                for (seg in pieces) {
                    val subSq = if (pieces.size > 1) squareToRoad(seg, index.near(seg, reachOf(seg))) else sq
                    val finalLine = if (pieces.size > 1 && subSq.way != null && subSq.slant <= SQUARE_MAX_DEG) {
                        splitAndCapToRoads(subSq.line, listOf(subSq.way), widthOf, edgeExtra, strictContain).firstOrNull() ?: seg
                    } else seg
                    if (finalLine[0].distanceTo(finalLine[1]) < MIN_WALK_M) continue
                    val deg = subSq.way?.let { subSq.roadDeg } ?: sq.roadDeg
                    val wHere = subSq.way?.let(widthOf) ?: rw
                    if (m.source == "node" && idx.any { o -> bandsClash(finalLine[0], finalLine[1], marks[o].points[0], marks[o].points[1], NODE_DUPLICATE_M) && sameWay(finalLine, marks[o].points) }) continue
                    if (tile && (idx.any { o -> sameCrossing(finalLine, marks[o].points) } || extraMarks.any { sameCrossing(finalLine, it.first.points) })) continue
                    if (!placedFirst) {
                        marks[i] = m.copy(points = finalLine, layer = paintLayer((subSq.way ?: sq.way).tags))
                        idx += i; roadW += wHere; degs[i] = deg
                        placedFirst = true
                    } else {
                        extraMarks += m.copy(points = finalLine, layer = paintLayer((subSq.way ?: sq.way).tags)) to (wHere to deg)
                    }
                }
                if (!placedFirst) { removals += i; continue }
            } else {
                if (line.first().distanceTo(line.last()) < MIN_WALK_M) { removals += i; continue }
                marks[i] = m.copy(points = line)
            }
        }
        for ((em, meta) in extraMarks) {
            val newIdx = marks.size
            marks += em
            idx += newIdx; roadW += meta.first; degs[newIdx] = meta.second
        }
        // A crossing mapped in two pieces end to end (a bent or divided road, each piece squared to its own carriageway) is one straight band.
        val dead = HashSet<Int>()
        val span = if (indexed) (4 * (idx.maxOfOrNull { marks[it].points[0].distanceTo(marks[it].points[1]) } ?: 0.0) + 40) / 110_000 else Double.MAX_VALUE // no two farther apart can be one
        for (a in idx.indices) for (b in a + 1 until idx.size) {
            if (a in dead || b in dead) continue
            val ma = marks[idx[a]]; val mb = marks[idx[b]]
            if (ma.source != "way" || mb.source != "way" || Math.abs(ma.points[0].lat - mb.points[0].lat) > span || Math.abs(ma.points[0].lng - mb.points[0].lng) * Math.cos(Math.toRadians(ma.points[0].lat)) > span) continue
            val dd = ((ma.points[0].bearingTo(ma.points[1]) - mb.points[0].bearingTo(mb.points[1])) % 180.0 + 180.0) % 180.0
            if (minOf(dd, 180.0 - dd) > 25.0) continue
            val pts = ma.points + mb.points
            if (ma.points.minOf { p -> mb.points.minOf { q -> p.distanceTo(q) } } > MERGE_GAP_M) continue
            val ka = 111_320.0 * Math.cos(Math.toRadians(ma.points[0].lat)); val kb = 110_540.0
            val ux = (ma.points[1].lng - ma.points[0].lng) * ka; val uy = (ma.points[1].lat - ma.points[0].lat) * kb
            val ul = Math.hypot(ux, uy).coerceAtLeast(1e-6)
            val cx = (mb.points[0].lng + mb.points[1].lng) / 2; val cy = (mb.points[0].lat + mb.points[1].lat) / 2
            val off = Math.abs(((cx - ma.points[0].lng) * ka) * uy / ul - ((cy - ma.points[0].lat) * kb) * ux / ul)
            if (off > MERGE_AXIS_M) continue
            var far = 0.0; var p0 = pts[0]; var p1 = pts[1]
            for (p in pts) for (q in pts) if (p.distanceTo(q) > far) { far = p.distanceTo(q); p0 = p; p1 = q }
            val ra = Math.toRadians(degs.getValue(idx[a]) * 2); val rb = Math.toRadians(degs.getValue(idx[b]) * 2)
            val road = Math.toDegrees(Math.atan2(Math.sin(ra) + Math.sin(rb), Math.cos(ra) + Math.cos(rb))) / 2
            val mid = LatLng((p0.lat + p1.lat) / 2, (p0.lng + p1.lng) / 2)
            marks[idx[a]] = ma.copy(points = listOf(side(mid, road, -far / 2), side(mid, road, far / 2)))
            dead += b; removals += idx[b]
        }
        if (dead.isNotEmpty()) {
            val keep = idx.indices.filter { it !in dead }
            idx = ArrayList(keep.map { idx[it] }); roadW = ArrayList(keep.map { roadW[it] })
        }
        fun clashes(k: Int): Boolean = idx.indices.any { o ->
            o != k && bandsClash(marks[idx[k]].points[0], marks[idx[k]].points[1], marks[idx[o]].points[0], marks[idx[o]].points[1], BAND_CLEAR_M)
        }
        for (i in idx.indices) for (j in i + 1 until idx.size) {
            val mi = marks[idx[i]]; val mj = marks[idx[j]]
            if (!bandsClash(mi.points[0], mi.points[1], mj.points[0], mj.points[1], BAND_CLEAR_M)) continue
            // Where a walk off a tile and a mapped crossing meet, only the walk gives way.
            val gives = if ((mi.source == "tile") == (mj.source == "tile")) null else if (mi.source == "tile") i else j
            val k = gives ?: if (roadW[i] <= roadW[j]) i else j
            val m = marks[idx[k]]
            val mid = LatLng((m.points[0].lat + m.points[1].lat) / 2, (m.points[0].lng + m.points[1].lng) / 2)
            val node = nodePts.values.minByOrNull { it.distanceTo(mid) } ?: continue
            val road = (m.points[0].bearingTo(m.points[1]) + 90.0) % 360.0
            val kx = 111_320.0 * Math.cos(Math.toRadians(mid.lat)); val ky = 110_540.0
            val out = ((mid.lng - node.lng) * kx * Math.sin(Math.toRadians(road)) + (mid.lat - node.lat) * ky * Math.cos(Math.toRadians(road))) >= 0
            val bearing = if (out) road else road + 180.0
            var step = 0.0
            val a0 = m.points[0]; val b0 = m.points[1]
            while (step < SLIDE_MAX_M) {
                step += 0.25
                marks[idx[k]] = m.copy(points = listOf(a0.destinationPoint(step, bearing), b0.destinationPoint(step, bearing)))
                if (!clashes(k)) break
            }
            if (!clashes(k)) {
                // Back to where it is just clear: in quarter meters a few centimeters in the input moved a crosswalk by a quarter.
                val far = step
                fun slide(by: Double) { marks[idx[k]] = m.copy(points = listOf(a0.destinationPoint(by, bearing), b0.destinationPoint(by, bearing))) }
                while (step - 0.05 > far - 0.25) { slide(step - 0.05); if (clashes(k)) { slide(step); break }; step -= 0.05 }
                continue
            }
            marks[idx[k]] = m
            val lenI = marks[idx[i]].points[0].distanceTo(marks[idx[i]].points[1]); val lenJ = marks[idx[j]].points[0].distanceTo(marks[idx[j]].points[1])
            val si = gives ?: if (lenI <= lenJ) i else j
            val other = marks[idx[if (si == i) j else i]]
            val oc = LatLng((other.points[0].lat + other.points[1].lat) / 2, (other.points[0].lng + other.points[1].lng) / 2)
            var sm = marks[idx[si]]
            while (bandsClash(sm.points[0], sm.points[1], other.points[0], other.points[1], BAND_CLEAR_M)) {
                val a = sm.points[0]; val b = sm.points[1]
                if (a.distanceTo(b) - SHORTEN_M < MIN_WALK_M) { removals += idx[si]; break }
                sm = if (a.distanceTo(oc) < b.distanceTo(oc)) sm.copy(points = listOf(a.destinationPoint(SHORTEN_M, a.bearingTo(b)), b))
                     else sm.copy(points = listOf(a, b.destinationPoint(SHORTEN_M, b.bearingTo(a))))
                marks[idx[si]] = sm
            }
        }
        for (r in removals.distinct().sortedDescending()) marks.removeAt(r)
    }

    /** Per-junction-vertex incident road arms so every approach trims past the FULL width of the widest crossing road (not just 8 m). */
    private class JnArm(val layer: Int, val bearing: Double, val halfW: Double)

    private fun buildJunctionArms(roads: List<Way>, jn: Set<Long>, widthOf: (Way) -> Double): Map<Long, List<JnArm>> {
        val map = HashMap<Long, MutableList<JnArm>>()
        for (w in roads) {
            val pts = w.points
            if (pts.size < 2) continue
            val ly = paintLayer(w.tags)
            val hw = widthOf(w) / 2.0
            for (i in pts.indices) {
                val k = key(pts[i])
                if (k !in jn) continue
                val list = map.getOrPut(k) { ArrayList(4) }
                if (i + 1 < pts.size && pts[i].distanceTo(pts[i + 1]) > 0.2) list += JnArm(ly, pts[i].bearingTo(pts[i + 1]), hw)
                if (i > 0 && pts[i].distanceTo(pts[i - 1]) > 0.2) list += JnArm(ly, pts[i].bearingTo(pts[i - 1]), hw)
            }
        }
        return map
    }

    /** Trim distance at a junction end of [raw]: at least [JUNCTION_TRIM_M], expanding to clear wide crossing arterials (+2 m margin, capped 22 m). */
    private fun junctionTrimAt(raw: List<LatLng>, atStart: Boolean, layer: Int, arms: Map<Long, List<JnArm>>): Double {
        if (raw.size < 2) return JUNCTION_TRIM_M
        val v = if (atStart) raw.first() else raw.last()
        val nxt = if (atStart) raw[1] else raw[raw.size - 2]
        val list = arms[key(v)] ?: return JUNCTION_TRIM_M
        val myDeg = v.bearingTo(nxt)
        var maxHalf = 0.0
        for (a in list) {
            if (a.layer != layer) continue
            val diff = ((a.bearing - myDeg) % 180.0 + 180.0) % 180.0
            val offAxis = minOf(diff, 180.0 - diff)
            if (offAxis >= 25.0 && a.halfW > maxHalf) maxHalf = a.halfW
        }
        return if (maxHalf <= 0.0) JUNCTION_TRIM_M else maxOf(JUNCTION_TRIM_M, maxHalf + 2.0).coerceAtMost(22.0)
    }

    /** True when [v] has at least one crossing road at >= 25° on the same [layer]. */
    private fun hasCrossingRoad(raw: List<LatLng>, atStart: Boolean, layer: Int, arms: Map<Long, List<JnArm>>): Boolean {
        if (raw.size < 2) return false
        val v = if (atStart) raw.first() else raw.last()
        val nxt = if (atStart) raw[1] else raw[raw.size - 2]
        val list = arms[key(v)] ?: return false
        val myDeg = v.bearingTo(nxt)
        return list.any { a ->
            if (a.layer != layer) return@any false
            val diff = ((a.bearing - myDeg) % 180.0 + 180.0) % 180.0
            minOf(diff, 180.0 - diff) >= 25.0
        }
    }

    /** Bearing of the chord of [pts] from [m] meters before to [m] meters after the point [t] along segment [seg]
     *  (cut short at the way's ends). */
    private fun chordBearing(pts: List<LatLng>, seg: Int, t: Double, m: Double): Double {
        fun lerp(i: Int, f: Double) = LatLng(pts[i].lat + (pts[i + 1].lat - pts[i].lat) * f, pts[i].lng + (pts[i + 1].lng - pts[i].lng) * f)
        var back = m; var i = seg; var f = t
        var p0 = lerp(i, f)
        while (true) {
            val d = pts[i].distanceTo(lerp(i, f))
            if (d >= back) { p0 = lerp(i, f - (f * back / d.coerceAtLeast(1e-9))); break }
            back -= d; p0 = pts[i]
            if (i == 0) break
            i--; f = 1.0
        }
        var fwd = m; i = seg; f = t
        var p1 = lerp(i, f)
        while (true) {
            val d = lerp(i, f).distanceTo(pts[i + 1])
            if (d >= fwd) { p1 = lerp(i, f + (1 - f) * fwd / d.coerceAtLeast(1e-9)); break }
            fwd -= d; p1 = pts[i + 1]
            if (i + 1 >= pts.size - 1) break
            i++; f = 0.0
        }
        return if (p0.distanceTo(p1) < 0.5) pts[seg].bearingTo(pts[seg + 1]) else p0.bearingTo(p1)
    }

    private fun side(p: LatLng, heading: Double, offsetM: Double): LatLng =
        if (offsetM == 0.0) p else p.destinationPoint(abs(offsetM), heading + if (offsetM > 0) 90.0 else -90.0)

    /** Canonical arrow name for one lane's turn:lanes value, or null for none/merge. */
    fun arrowIcon(v: String): String? {
        val parts = v.split(';').map { it.trim() }.mapNotNull {
            when (it) {
                "left", "sharp_left", "slight_left" -> "left"
                "right", "sharp_right", "slight_right" -> "right"
                "through" -> "through"
                "reverse" -> "uturn"
                else -> null
            }
        }.distinct()
        if (parts.isEmpty()) return null
        val order = listOf("uturn", "left", "through", "right")
        return "arrow-" + order.filter { it in parts }.joinToString("-")
    }

    /**
     * The marks for [ways] and [nodes]. [country] (ISO 3166 alpha-2 of the area) picks the center line's color and the
     * traffic side ([PaintedRoadRules.centerColor]); unknown paints white, right-hand traffic. The browse map's marks
     * ([mainlineArrows] false) follow the measured lane-line rules of [PaintedRoadRules]; the drive keeps its own. [mapRoads]: the marks lie on the
     * map's own road lines ([basemapWidth40M]), so a crosswalk runs from edge to edge of those and a road gets a surface only where it is wider.
     * [walks]: crossings Google's street tiles show (`GCrossings`); one is drawn where OpenStreetMap maps none.
     */
    fun build(ways0: List<Way>, nodes0: List<Node> = emptyList(), mainlineArrows: Boolean = false, country: String? = null, mapRoads: Boolean = false, walks: List<List<LatLng>> = emptyList()): List<Mark> {
        // Deterministic: every map that is iterated keeps insertion order and ties between equal candidates fall to the first in input order;
        // with [canonicalOrder] the input order itself is made a content order first.
        val ways = if (canonicalOrder) ways0.sortedWith(WAY_ORDER) else ways0
        val nodes = if (canonicalOrder) nodes0.sortedWith(NODE_ORDER) else nodes0
        val out = ArrayList<Mark>()
        val jn = junctions(ways)
        // By identity: a Way is a data class, and hashing one hashes every point it has.
        val layouts: MutableMap<Way, Layout> = java.util.IdentityHashMap()
        val roads = ArrayList<Way>()
        val sideRoads = ArrayList<Way>()
        val crossingWays = ArrayList<Pair<List<LatLng>, CrossStyle>>()
        for (w0 in ways) {
            if (w0.points.size < 2) continue
            val t = w0.tags
            if (t["footway"] == "crossing" || t["cycleway"] == "crossing" || t["highway"] == "crossing") {
                if (PaintConvention.crossingPainted(t)) crossingWays += w0.points to PaintConvention.crossingStyle(t, country)
                continue
            }
            if (isUnderground(t)) continue
            if (t["highway"] in SIDE_ROADS) { sideRoads += w0; continue }
            val l = layout(t) ?: continue
            layouts[w0] = l
            roads += w0
        }
        // Crosswalks first: lane and center lines stop before their bands. A mapped crossing way is cut to its
        // curbs, then squared to the road so the bars stay parallel to it.
        val kerbs = HashSet<Long>()
        for (n in nodes) if (n.tags["barrier"] == "kerb") kerbs += key(n.point)
        val crossMarks = ArrayList<Mark>()
        for ((c, st) in crossingWays) for (leg in legs(c)) crossMarks += Mark(Kind.CROSSWALK, clipToKerbs(leg, kerbs), source = "way", style = st)
        // A crossing node is usually where a mapped crossing WAY meets the road: that way already
        // draws the crosswalk, so the node only draws one where no crossing way passes through it.
        val crossingWayVertices = HashSet<Long>()
        for (w in ways) if (w.tags["footway"] == "crossing" || w.tags["cycleway"] == "crossing") for (p in w.points) crossingWayVertices += key(p)
        stopsAndNodeCrossings(crossMarks, ways, layouts, nodes, jn, crossingWayVertices, country, !mainlineArrows, sideRoads)
        // The longest first: one seen on tiles of two zooms, or cut in one of them, is drawn from its longest piece.
        for (w in walks.sortedByDescending { it[0].distanceTo(it[1]) }) {
            val back = w[1].bearingTo(w[0])
            crossMarks += Mark(Kind.CROSSWALK, listOf(w[0].destinationPoint(WALK_REACH_M, back), w[1].destinationPoint(WALK_REACH_M, back + 180.0)), source = "tile")
        }
        val crossingWidthOf: (Way) -> Double = { w ->
            if (mainlineArrows) {
                // The width the map draws the road at, less a little, so bars never hang over its edge.
                (mapWidthM(w, layouts[w]) - 0.4).coerceAtLeast(3.0)
            } else {
                val l = layouts[w]
                if (l == null) SERVICE_M else { // a side road
                    val ruled = if (w.tags["highway"] == "motorway_link") l.width else PaintedRoadRules.width(w.tags, l.oneway)
                    if (mapRoads) maxOf(ruled, mapWidthM(w, l) - 2 * DRAWN_EDGE_M) else ruled
                }
            }
        }
        val crossEdgeExtra = if (mainlineArrows) 0.0 else DRAWN_EDGE_M
        settleCrossings(crossMarks, roads + sideRoads, jn, crossEdgeExtra, strictContain = mainlineArrows, widthOf = crossingWidthOf)
        val crossed = crossedRoads(crossMarks, roads + sideRoads)
        // The basemap draws a side road as a hairline up close, so a crossed one gets its pavement under the bars.
        if (!mainlineArrows) for (w in sideRoads) if (w in crossed) {
            out += Mark(Kind.SURFACE, w.points, widthM = SERVICE_M + 0.6, layer = paintLayer(w.tags))
        }
        val jnArms = buildJunctionArms(roads, jn, crossingWidthOf)
        val signalKeys = HashSet<Long>()
        for (n in nodes) if (n.tags["highway"] == "traffic_signals") signalKeys += key(n.point)
        val signalizedWays: MutableSet<Way> = java.util.Collections.newSetFromMap(java.util.IdentityHashMap())
        if (signalKeys.isNotEmpty()) {
            for (w in roads) if (w.points.any { key(it) in signalKeys }) signalizedWays += w
        }
        val allBands = crossMarks.mapNotNull { if (it.kind == Kind.CROSSWALK && it.points.size >= 2) bandOf(it.points) else null }
        val bandReach = (allBands.maxOfOrNull { it.halfWalk } ?: 0.0) + 20.0
        for (w0 in roads) {
            val t = w0.tags
            val l = layouts.getValue(w0)
            val bands = if (indexed) bandsAt(w0.points, allBands, bandReach) else allBands
            val firstMark = out.size
            val hw = t["highway"].orEmpty()
            val ly = paintLayer(t)
            val isMotorway = hw == "motorway" || hw == "motorway_link"
            val fwOne = isFreeway(t) && l.oneway
            // Urban at-grade signalized/crossed trunk boulevards & short slip ramps are NOT
            // grade-separated freeways: skip freeway cream/white EDGE lines & casing there so they never slice across
            // intersections, medians, or curved turn slips. In drive mode, restrict freeway edges to multi-lane motorways.
            val drawFwStyle = if (mainlineArrows) {
                fwOne && hw == "motorway" && l.fwd >= 2
            } else {
                fwOne && (isMotorway || (w0 !in crossed && w0 !in signalizedWays && (hw != "trunk_link" || pathLen(w0.points) >= 75.0)))
            }
            val drawFwEdges = drawFwStyle && (hw == "motorway" || l.fwd >= 2)
            var surfaceDrawn = false
            val ruled = !mainlineArrows && PaintedRoadRules.appliesTo(t["highway"])
            val road = if (ruled) PaintedRoadRules.Road(t, l.oneway, country) else null
            // P2: a plaza, pedestrian way, unmarked or covered road carries no paint at all (browse map; the 2D drive keeps its own rules).
            val bare = !mainlineArrows && PaintedRoadRules.isUnmarked(t)
            val bikes = if (bare) 0 else (if (l.bikeRight) 1 else 0) + (if (l.bikeLeft) 1 else 0)
            // On the map the road is there already, as wide or wider: only one that is wider than the map's gets a surface.
            fun hidden(width: Double) = mapRoads && width <= mapWidthM(w0, l)
            if (!ruled && (l.painted || bikes > 0) && !hidden(l.width + bikes * 2 * BIKE_OUT_M + 0.6)) { out += Mark(Kind.SURFACE, w0.points, widthM = l.width + bikes * 2 * BIKE_OUT_M + 0.6); surfaceDrawn = true }
            var ruledDrawn = false
            // Drive mode fits lane offsets cleanly inside the basemap road width (40°-lat dp meters, matching widenStreets).
            val driveTotalLanes = (l.fwd + l.bwd + l.both).coerceAtLeast(1)
            val driveW40 = basemapWidth40M(t, l.oneway)
            val driveLaneW = if (mainlineArrows) minOf(LANE_M, (driveW40 - 1.4) / driveTotalLanes).coerceAtLeast(1.75) else LANE_M
            val driveSpan = driveTotalLanes * driveLaneW
            val driveLeft = -driveSpan / 2.0
            val driveCenter = driveLeft + l.bwd * driveLaneW
            for ((raw, startJ, endJ) in rawPieces(w0.points, jn)) {
                val rawLen = pathLen(raw)
                // Suppress lane/center/edge/arrow marks on short interior connector segments inside divided intersections.
                val interiorBox = startJ && endJ && rawLen < 28.0 &&
                    hasCrossingRoad(raw, true, ly, jnArms) && hasCrossingRoad(raw, false, ly, jnArms)
                if (interiorBox) continue
                val trimS = if (startJ) junctionTrimAt(raw, true, ly, jnArms) else 0.0
                val trimE = if (endJ) junctionTrimAt(raw, false, ly, jnArms) else 0.0
                if (road != null && !bare && rulePiece(out, raw, startJ, endJ, road, l, bands, trimS, trimE)) ruledDrawn = true
                val s0 = if (startJ) bandStop(raw, true, bands) ?: trimS else 0.0
                val s1 = if (endJ) bandStop(raw, false, bands) ?: trimE else 0.0
                val piece = trimEnds(raw, s0, s1) ?: continue
                if (drawFwEdges && pathLen(piece) >= 18.0) {
                    // P3: a one-way multi-lane freeway carries a solid edge line 0.84 m inside each deck edge, cream on the median side in the countries that paint it.
                    val half = if (mainlineArrows) {
                        (driveW40 / 2.0 - FREEWAY_EDGE_IN_M).coerceAtLeast(1.8)
                    } else {
                        (if (road != null) road.w else l.width) / 2 + 0.3 - FREEWAY_EDGE_IN_M
                    }
                    val medianLeft = !(road?.lht ?: PaintedRoadRules.Road(t, true, country).lht)
                    val cream = if (country != null && country.uppercase() in CREAM_EDGE) Color.CREAM else Color.WHITE
                    for (lp in cutAtBands(piece, bands)) {
                        out += Mark(Kind.EDGE, lp, half, widthM = FREEWAY_EDGE_W_M, color = if (medianLeft) Color.WHITE else cream)
                        out += Mark(Kind.EDGE, lp, -half, widthM = FREEWAY_EDGE_W_M, color = if (medianLeft) cream else Color.WHITE)
                    }
                }
                if (l.painted && !ruled) {
                    // The drive (mainlineArrows) paints lane dividers and arrows on motorway, trunk, primary, secondary, and tertiary.
                    val driveClass = !mainlineArrows || t["highway"]?.removeSuffix("_link") in DRIVE_PAINT_CLASSES
                    val pieceLen = pathLen(piece)
                    val fwdTurnsHere = if (l.reversed) null else l.turnFwd
                    val bwdTurnsHere = if (l.reversed) l.turnFwd else l.turnBwd
                    val hasTurnArrows = (endJ && fwdTurnsHere != null) || (startJ && bwdTurnsHere != null)
                    // Straight mainline arrows on longer pieces (avoid cramming arrows on short urban approach stubs or duplicating turn arrows).
                    fun mainline(firstOff: Double, n: Int, backward: Boolean) {
                        if (!mainlineArrows || !driveClass || n < 2 || piece.size < 2) return
                        if (pieceLen < 55.0 || (hasTurnArrows && pieceLen < 110.0)) return
                        val (p, heading) = along(piece, pieceLen / 2.0) ?: return
                        for (i in 0 until n) {
                            out += Mark(Kind.ARROW, listOf(side(p, heading, firstOff + (i + 0.5) * driveLaneW)),
                                icon = "arrow-through", rotDeg = if (backward) (heading + 180.0) % 360.0 else heading)
                        }
                    }
                    val lines = cutAtBands(piece, bands)
                    if (l.oneway) {
                        if (driveClass) for (lp in lines) for (k in 1 until l.fwd) out += Mark(Kind.LANE, lp, driveLeft + k * driveLaneW)
                        mainline(driveLeft, l.fwd, l.reversed)
                    } else {
                        val fStart = driveCenter + l.both * driveLaneW
                        val cCol = PaintedRoadRules.centerColor(country)
                        for (lp in lines) {
                            if (driveClass) for (k in 1 until l.bwd) out += Mark(Kind.LANE, lp, driveLeft + k * driveLaneW)
                            out += Mark(Kind.CENTER, lp, driveCenter, color = cCol)
                            if (l.both > 0) out += Mark(Kind.CENTER, lp, driveCenter + driveLaneW, color = cCol)
                            if (driveClass) for (k in 1 until l.fwd) out += Mark(Kind.LANE, lp, fStart + k * driveLaneW)
                        }
                        mainline(driveLeft, l.bwd, true)
                        mainline(fStart, l.fwd, false)
                    }
                }
                if (l.bikeRight && !bare) out += Mark(Kind.BIKE, piece, l.width / 2 + BIKE_OUT_M)
                if (l.bikeLeft && !bare) out += Mark(Kind.BIKE, piece, -(l.width / 2 + BIKE_OUT_M))
                // Turn arrows, one per lane, before the junction the lane drives into. Travel along the
                // way = toward the piece's end; against it = toward its start. A one-way tagged -1 runs
                // against its geometry.
                val fwdTurns = if (l.reversed) null else l.turnFwd
                val bwdTurns = if (l.reversed) l.turnFwd else l.turnBwd
                if (ruled || bare) continue
                val shortInterior = startJ && endJ && rawLen < 28.0
                if (!shortInterior && endJ && fwdTurns != null) arrows(out, piece, fwdTurns, forward = true,
                    firstLaneOffset = if (l.oneway) driveLeft else driveCenter + l.both * driveLaneW, laneW = driveLaneW)
                // Against the way: a one-way tagged -1 fills the whole carriageway, so its first lane (left
                // in its travel direction) is at the way's right edge.
                if (!shortInterior && startJ && bwdTurns != null) arrows(out, piece.reversed(), bwdTurns, forward = false,
                    firstLaneOffset = if (l.oneway) driveSpan / 2.0 else driveCenter, laneW = driveLaneW)
            }
            if (road != null && (ruledDrawn || bikes > 0 || w0 in crossed || drawFwStyle) && !hidden(road.w + bikes * 2 * BIKE_OUT_M + 0.6)) { out += Mark(Kind.SURFACE, w0.points, widthM = road.w + bikes * 2 * BIKE_OUT_M + 0.6); surfaceDrawn = true }
            val deck = (if (road != null) road.w else l.width) + 0.6
            if (drawFwStyle && !hidden(deck)) {
                if (!surfaceDrawn) out += Mark(Kind.SURFACE, w0.points, widthM = deck)
                out += Mark(Kind.CASING, w0.points, widthM = deck + FREEWAY_CASING_EXTRA_M)
            }
            val fw = isFreeway(t) && (isMotorway || drawFwStyle)
            if (fw || ly != 0) for (i in firstMark until out.size) out[i] = out[i].copy(freeway = fw, layer = ly)
        }
        if (!mainlineArrows) intersectionFills(out, roads, jn)
        out += crossMarks
        medians(out, layouts, roads, sideRoads, jn, allBands, !mainlineArrows, mapRoads)
        return out
    }

    private fun pathLen(pts: List<LatLng>): Double = (1 until pts.size).sumOf { pts[it - 1].distanceTo(pts[it]) }

    /**
     * One piece of a road under the measured rules (L1 to L9, S3, A1 to A3): lines stop [PaintedRoadRules.STOP_PAST_BAND_M] on
     * the road side of this generator's own crosswalk band at a junction end (the old [JUNCTION_TRIM_M] where it has none),
     * edge lines and per-lane arrows by [PaintedRoadRules]. True when it drew a line.
     */
    private fun rulePiece(out: MutableList<Mark>, raw: List<LatLng>, startJ: Boolean, endJ: Boolean, road: PaintedRoadRules.Road,
                          l: Layout, bands: List<Band>, trimS: Double = NO_BAND_TRIM_M, trimE: Double = NO_BAND_TRIM_M): Boolean {
        // The crosswalk band says where the lines stop; the modeled width of the crossing road (which can run too wide) only decides where there is no band.
        val s0 = if (startJ) bandStop(raw, true, bands) ?: trimS else 0.0
        val s1 = if (endJ) bandStop(raw, false, bands) ?: trimE else 0.0
        val piece = trimEnds(raw, s0, s1) ?: return false
        if (pathLen(piece) < SCRAP_M) return false
        val plan = PaintedRoadRules.plan(road, PaintedRoadRules.Piece(pathLen(raw), startJ, endJ,
            if (startJ) bandStop(raw, true, bands, justBand = true) else null, if (endJ) bandStop(raw, false, bands, justBand = true) else null))
        for (lp in cutAtBands(piece, bands, PaintedRoadRules.STOP_PAST_BAND_M)) {
            if (pathLen(lp) < SCRAP_M) continue
            for (ln in plan.lines) out += Mark(ln.kind, lp, ln.offsetM, color = ln.color)
        }
        // A2: arrows only where turn:lanes is tagged. Travel with the way ends at the piece's end; a one-way tagged -1 runs against it.
        // Never draw turn arrows on a short interior connector segment inside a divided intersection.
        val shortInterior = startJ && endJ && pathLen(raw) < 28.0
        val withWay = if (l.reversed) null else l.turnFwd
        val againstWay = if (l.reversed) l.turnFwd else l.turnBwd
        if (!shortInterior && endJ && withWay != null) ruleArrows(out, piece, road, plan, withWay, forward = true, bands)
        if (!shortInterior && startJ && againstWay != null) ruleArrows(out, piece, road, plan, againstWay, forward = false, bands)
        return plan.lines.isNotEmpty()
    }

    /** A1 and the arrow tree: an arrow in the middle of each listed lane that gets one, [PaintedRoadRules.ARROW_BACK_M] before the lines end. */
    private fun ruleArrows(out: MutableList<Mark>, piece: List<LatLng>, road: PaintedRoadRules.Road, plan: PaintedRoadRules.Plan,
                           turns: List<String>, forward: Boolean, bands: List<Band>) {
        val toward = if (forward) piece else piece.reversed()
        val back = toward.reversed()
        // A second crosswalk may lie where the arrows go: they stand behind it.
        val (p, backHeading) = generateSequence(PaintedRoadRules.ARROW_BACK_M) { it + 2.0 }.takeWhile { it <= ARROW_MOST_BACK_M }.mapNotNull { along(back, it) }
            .firstOrNull { (q, _) -> bands.none { it.c.distanceTo(q) < it.halfWalk + 4.0 && Math.abs((q.lng - it.c.lng) * 111_320.0 * Math.cos(Math.toRadians(q.lat)) * it.ux + (q.lat - it.c.lat) * 110_540.0 * it.uy) < bandDepth(2 * it.halfWalk) / 2 + ARROW_HALF_M } } ?: return
        val heading = (backHeading + 180.0) % 360.0
        val maxOff = (road.w / 2.0 - 1.35).coerceAtLeast(0.0)
        turns.forEachIndexed { i, v ->
            if (!PaintedRoadRules.arrowKept(v, road)) return@forEachIndexed
            val icon = arrowIcon(v) ?: return@forEachIndexed
            val off = PaintedRoadRules.arrowOffset(road, plan, forward, i, turns.size).coerceIn(-maxOff, maxOff)
            out += Mark(Kind.ARROW, listOf(side(p, heading, if (forward) off else -off)), icon = icon, rotDeg = heading)
        }
    }

    /** One arrow per lane, [ARROW_BACK_M] - [JUNCTION_TRIM_M] before the end of [toward] (already
     *  trimmed, oriented in the travel direction). Lanes are listed left to right in that direction. */
    private fun arrows(out: MutableList<Mark>, toward: List<LatLng>, turns: List<String>, forward: Boolean, firstLaneOffset: Double, laneW: Double = LANE_M) {
        val rev = toward.reversed()
        val (p, backHeading) = along(rev, ARROW_BACK_M - JUNCTION_TRIM_M) ?: return
        val heading = (backHeading + 180.0) % 360.0
        turns.forEachIndexed { i, v ->
            val icon = arrowIcon(v) ?: return@forEachIndexed
            // Offsets are in the way's own frame. Forward lanes count rightward from the first lane's
            // left edge; backward lanes, seen in their travel direction, count leftward in the way's frame.
            val wayOff = if (forward) firstLaneOffset + (i + 0.5) * laneW else firstLaneOffset - (i + 0.5) * laneW
            // `side` takes an offset to the right of the heading it is given: the way's heading for
            // forward lanes, the reverse for backward ones (so the sign flips).
            val pt = side(p, heading, if (forward) wayOff else -wayOff)
            out += Mark(Kind.ARROW, listOf(pt), icon = icon, rotDeg = heading)
        }
    }

    private fun stopsAndNodeCrossings(out: MutableList<Mark>, ways: List<Way>, layouts: Map<Way, Layout>, nodes: List<Node>, jn: Set<Long>, crossingWayVertices: Set<Long>,
                                      country: String?, byConvention: Boolean, sideRoads: List<Way>) {
        if (nodes.isEmpty()) return
        val byVertex = HashMap<Long, MutableList<Pair<Way, Int>>>()
        for (w in ways) { if (layouts[w] == null) continue; for ((i, p) in w.points.withIndex()) byVertex.getOrPut(key(p)) { ArrayList(2) } += w to i }
        val sideAt = HashMap<Long, Pair<Way, Int>>()
        for (w in sideRoads) for ((i, p) in w.points.withIndex()) sideAt.getOrPut(key(p)) { w to i }
        for (n in nodes) {
            val hw = n.tags["highway"]
            val k = key(n.point)
            val on = byVertex[k] ?: (if (hw == "crossing") sideAt[k]?.let { listOf(it) } else null) ?: continue
            if (hw == "crossing") {
                if (!PaintConvention.crossingPainted(n.tags) || k in jn || k in crossingWayVertices) continue
                val (w, i) = on.first()
                val l = layouts[w]
                val heading = if (i < w.points.size - 1) w.points[i].bearingTo(w.points[i + 1]) else w.points[i - 1].bearingTo(w.points[i])
                val half = if (l == null) SERVICE_M / 2 else (if (legacyCrossings) l.width / 2 + 1.0 else PaintedRoadRules.width(w.tags, l.oneway) / 2) + (if (l.bikeLeft || l.bikeRight) 1.8 else 0.0)
                out += Mark(Kind.CROSSWALK, listOf(side(n.point, heading, -half), side(n.point, heading, half)), source = "node",
                    style = PaintConvention.crossingStyle(n.tags, country))
                continue
            }
            val tagged = n.tags["road_marking"]?.contains("stop_line") == true
            if (hw != "stop" && hw != "traffic_signals" && !tagged) continue
            // The browse paint draws a stop line only where the data or the country's practice supports it ([PaintConvention]); the 2D drive keeps its own.
            if (byConvention && !tagged) {
                val conv = PaintConvention.of(country)
                if (if (hw == "stop") !conv.stopAtStopSigns else !conv.stopAtSignals) continue
            }
            val dir = n.tags["direction"]
            for ((w, i) in on) {
                val l = layouts.getValue(w)
                val atJunction = k in jn
                // Approaches into this node: along the way from lower indices, against it from higher.
                val approaches = ArrayList<Boolean>(2)
                val canFwd = i > 0 && !(l.oneway && l.reversed)
                val canBwd = i < w.points.size - 1 && (!l.oneway || l.reversed)
                if (atJunction) {
                    if (canFwd) approaches += true
                    if (canBwd) approaches += false
                } else {
                    // A stop node set back from the junction: the approach is the one driving toward
                    // the nearer junction, unless the node says which way it faces.
                    when (dir) {
                        "forward" -> if (canFwd) approaches += true
                        "backward" -> if (canBwd) approaches += false
                        else -> {
                            val ahead = (i + 1 until w.points.size).firstOrNull { key(w.points[it]) in jn }
                            val behind = (i - 1 downTo 0).firstOrNull { key(w.points[it]) in jn }
                            val dAhead = ahead?.let { w.points[i].distanceTo(w.points[it]) } ?: Double.MAX_VALUE
                            val dBehind = behind?.let { w.points[i].distanceTo(w.points[it]) } ?: Double.MAX_VALUE
                            if (dAhead < dBehind && canFwd) approaches += true else if (dBehind < dAhead && canBwd) approaches += false
                        }
                    }
                }
                for (forward in approaches) {
                    // The approach as a polyline ending at the node, in travel direction.
                    val path = if (forward) w.points.subList(0, i + 1) else w.points.subList(i, w.points.size).reversed()
                    val back = if (atJunction) STOP_BACK_M else 0.0
                    val (p, h0) = along(path.reversed(), back) ?: continue
                    val heading = (h0 + 180.0) % 360.0
                    // Across the approaching lanes: from the center (or the left edge of a one-way) to the
                    // right edge, in the travel direction's own frame.
                    // Travel frame = the way's frame driving with it, mirrored driving against it.
                    val from = when {
                        l.oneway -> -l.width / 2
                        forward -> l.center + l.both * LANE_M
                        else -> -l.center
                    }
                    out += Mark(Kind.STOP, listOf(side(p, heading, from), side(p, heading, l.width / 2)))
                }
            }
        }
    }

    /** The width a road is drawn at: its SURFACE mark's (browse rules width + 0.6 m drawn line, else lane width + 0.6 m), or the map's own where that is wider,
     *  so a median fills exactly the gap between the two drawn carriageways. */
    private fun drawnSurfaceWidth(w: Way, l: Layout, ruledBrowse: Boolean, mapRoads: Boolean): Double {
        val bikes = (if (l.bikeRight) 1 else 0) + (if (l.bikeLeft) 1 else 0)
        val base = if (ruledBrowse && PaintedRoadRules.appliesTo(w.tags["highway"])) PaintedRoadRules.width(w.tags, l.oneway) else l.width
        val own = base + bikes * 2 * BIKE_OUT_M + 0.6
        return if (mapRoads) maxOf(own, mapWidthM(w, l)) else own
    }

    /**
     * Fills the interior box of divided 4-way intersections (where two crossing divided roads form a hollow square
     * between their 4 one-way carriageways, leaving a dark void in the center of the intersection). Clusters junction
     * vertices connected by short road segments (<= 42 m), checks that at least 4 vertices form a
     * compact intersection box (35..2400 m², diameter <= 55 m), and emits one slightly padded polygon fill.
     */
    private fun intersectionFills(out: MutableList<Mark>, roads: List<Way>, jn: Set<Long>) {
        if (jn.size < 3) return
        val pts = HashMap<Long, LatLng>()
        val adj = HashMap<Long, MutableSet<Long>>()
        for (w in roads) {
            val lyr = paintLayer(w.tags)
            if (lyr != 0) continue // bridges keep their own elevated deck
            if (w.tags["highway"].orEmpty().endsWith("_link")) continue // a slip lane closes a ring around its traffic island, which is not pavement
            var prevKey: Long? = null
            var segLen = 0.0
            for (i in w.points.indices) {
                if (i > 0) segLen += w.points[i - 1].distanceTo(w.points[i])
                val k = key(w.points[i])
                if (k in jn) {
                    pts[k] = w.points[i]
                    val pk = prevKey
                    if (pk != null && pk != k && segLen in 4.0..42.0) {
                        adj.getOrPut(pk) { HashSet() } += k
                        adj.getOrPut(k) { HashSet() } += pk
                    }
                    prevKey = k
                    segLen = 0.0
                }
            }
        }
        val seen = HashSet<Long>()
        for (start in adj.keys) {
            if (!seen.add(start)) continue
            val comp = ArrayList<Long>()
            val q = ArrayDeque<Long>()
            q.add(start)
            while (q.isNotEmpty() && comp.size <= 8) {
                val u = q.removeFirst()
                comp += u
                for (v in adj[u].orEmpty()) if (seen.add(v)) q.add(v)
            }
            if (comp.size !in 4..6) continue
            // Require a cycle (actual enclosed intersection box, not an open T-stub or linear chain).
            var edges = 0
            for (u in comp) for (v in adj[u].orEmpty()) if (v in comp) edges++
            if (edges / 2 < comp.size) continue
            val coords = comp.mapNotNull { pts[it] }
            if (coords.size < 3) continue
            var maxD = 0.0
            for (i in coords.indices) for (j in i + 1 until coords.size) maxD = maxOf(maxD, coords[i].distanceTo(coords[j]))
            if (maxD > 55.0 || maxD < 6.0) continue
            val lat0 = coords.sumOf { it.lat } / coords.size
            val lng0 = coords.sumOf { it.lng } / coords.size
            val kx = 111_320.0 * Math.cos(Math.toRadians(lat0)); val ky = 110_540.0
            val xy = coords.map { doubleArrayOf((it.lng - lng0) * kx, (it.lat - lat0) * ky) }
            val hull = convexHull2d(xy)
            if (hull.size < 3) continue
            var area = 0.0
            for (i in hull.indices) {
                val a = hull[i]; val b = hull[(i + 1) % hull.size]
                area += a[0] * b[1] - b[0] * a[1]
            }
            area = abs(area) / 2.0
            if (area !in 35.0..2400.0) continue
            // Compactness check (avoid filling thin acute gore slivers).
            var perim = 0.0
            for (i in hull.indices) {
                val a = hull[i]; val b = hull[(i + 1) % hull.size]
                perim += Math.hypot(b[0] - a[0], b[1] - a[1])
            }
            if (perim <= 0.0 || (4.0 * Math.PI * area) / (perim * perim) < 0.35) continue
            val cx = hull.sumOf { it[0] } / hull.size
            val cy = hull.sumOf { it[1] } / hull.size
            val padded = hull.map { p ->
                val dx = p[0] - cx; val dy = p[1] - cy
                val len = Math.hypot(dx, dy).coerceAtLeast(1e-6)
                val px = p[0] + dx / len * 1.8
                val py = p[1] + dy / len * 1.8
                LatLng(lat0 + py / ky, lng0 + px / kx)
            }
            out += Mark(Kind.INTERSECTION, padded)
        }
    }

    private fun convexHull2d(pts: List<DoubleArray>): List<DoubleArray> {
        val s = pts.sortedWith(compareBy<DoubleArray> { it[0] }.thenBy { it[1] })
        fun cross(o: DoubleArray, a: DoubleArray, b: DoubleArray) = (a[0] - o[0]) * (b[1] - o[1]) - (a[1] - o[1]) * (b[0] - o[0])
        val lo = ArrayList<DoubleArray>()
        for (p in s) { while (lo.size >= 2 && cross(lo[lo.size - 2], lo.last(), p) <= 0.0) lo.removeAt(lo.lastIndex); lo += p }
        val hi = ArrayList<DoubleArray>()
        for (p in s.asReversed()) { while (hi.size >= 2 && cross(hi[hi.size - 2], hi.last(), p) <= 0.0) hi.removeAt(hi.lastIndex); hi += p }
        if (lo.isNotEmpty()) lo.removeAt(lo.lastIndex)
        if (hi.isNotEmpty()) hi.removeAt(hi.lastIndex)
        return lo + hi
    }

    /** Medians: a one-way half of a divided road paired with the opposite-direction half of the same
     *  name 8 to 40 m away; the strip between their ACTUAL drawn surfaces is filled. Each pair is drawn once,
     *  stopping well clear of intersections, crosswalks, and any third road/turn-bay passing between them. */
    private fun medians(out: MutableList<Mark>, layouts: Map<Way, Layout>, streets: List<Way>, sideRoads: List<Way>, jn: Set<Long>, bands: List<Band>, ruledBrowse: Boolean, mapRoads: Boolean) {
        // A driveway or an alley between two halves counts too: no strip is laid over it.
        val roads = streets + sideRoads
        val halves = streets.filter { w -> layouts[w]?.oneway == true && w.tags["name"] != null }
        if (halves.size < 2) return
        val cell = 0.0006
        val grid = HashMap<Long, MutableList<Int>>()
        val allRoadGrid = HashMap<Long, MutableList<Int>>()
        fun ck(lat: Double, lng: Double) = Math.floor(lat / cell).toLong() * 10_000_000L + Math.floor(lng / cell).toLong()
        fun indexWays(list: List<Way>, target: HashMap<Long, MutableList<Int>>) {
            for ((wi, w) in list.withIndex()) {
                val cells = HashSet<Long>()
                for (j in 0 until w.points.size - 1) {
                    val a = w.points[j]; val b = w.points[j + 1]
                    val steps = (maxOf(abs(b.lat - a.lat), abs(b.lng - a.lng)) / (cell / 2)).toInt() + 1
                    for (s2 in 0..steps) {
                        val t = s2.toDouble() / steps
                        cells += ck(a.lat + (b.lat - a.lat) * t, a.lng + (b.lng - a.lng) * t)
                    }
                }
                for (c in cells) target.getOrPut(c) { ArrayList() } += wi
            }
        }
        indexWays(halves, grid)
        indexWays(roads, allRoadGrid)
        val jnPts = ArrayList<LatLng>()
        if (jn.isNotEmpty()) {
            val seenJn = HashSet<Long>()
            for (w in roads) for (p in w.points) { val k = key(p); if (k in jn && seenJn.add(k)) jnPts += p }
        }
        val surfaceW = DoubleArray(roads.size) { i -> layouts[roads[i]]?.let { drawnSurfaceWidth(roads[i], it, ruledBrowse, mapRoads) } ?: SERVICE_M }
        val halfW = DoubleArray(halves.size) { drawnSurfaceWidth(halves[it], layouts.getValue(halves[it]), ruledBrowse, mapRoads) }
        for ((ai, a) in halves.withIndex()) {
            val la = layouts.getValue(a)
            val name = a.tags["name"]
            val total = (1 until a.points.size).sumOf { a.points[it - 1].distanceTo(a.points[it]) }
            if (total < 30) continue
            val run = ArrayList<LatLng>(); var runW = 0.0; var runN = 0
            fun flush() {
                if (run.size >= 2) out += Mark(Kind.MEDIAN, ArrayList(run), widthM = runW.coerceIn(1.2, 14.0))
                run.clear(); runW = 0.0; runN = 0
            }
            var m = 12.0
            while (m < total - 12.0) {
                val (p, ha) = along(a.points, m) ?: break
                val headA = if (la.reversed) (ha + 180) % 360 else ha
                var best: Triple<LatLng, Double, Int>? = null
                val cLat = Math.floor(p.lat / cell).toLong(); val cLng = Math.floor(p.lng / cell).toLong()
                for (dy in -1..1) for (dx in -1..1) {
                    for (bi in grid[(cLat + dy) * 10_000_000L + (cLng + dx)] ?: continue) {
                        if (bi <= ai) continue // each pair once, from the lower index
                        val b = halves[bi]
                        if (b.tags["name"] != name) continue
                        val lb = layouts.getValue(b)
                        for (j in 0 until b.points.size - 1) {
                            val q = nearestOnSeg(p, b.points[j], b.points[j + 1])
                            val d = p.distanceTo(q)
                            if (d < 8.0 || d > 40.0 || (best != null && d >= best.second)) continue
                            val kx = 111_320.0 * Math.cos(Math.toRadians(p.lat))
                            val along = (q.lng - p.lng) * kx * Math.sin(Math.toRadians(headA)) + (q.lat - p.lat) * 110_540.0 * Math.cos(Math.toRadians(headA))
                            if (abs(along) > MEDIAN_MAX_ALONG * d) continue
                            val hb0 = b.points[j].bearingTo(b.points[j + 1])
                            val headB = if (lb.reversed) (hb0 + 180) % 360 else hb0
                            val diff = abs(((headA - headB + 540) % 360) - 180)
                            if (diff > 150) best = Triple(q, d, bi)
                        }
                    }
                }
                val bq = best
                if (bq != null) {
                    val bWay = halves[bq.third]
                    val gap = bq.second - halfW[ai] / 2.0 - halfW[bq.third] / 2.0
                    val f = ((halfW[ai] + gap) / 2.0 / bq.second).coerceIn(0.0, 1.0) // half way between the two curbs, not between the middles of a wide and a narrow half
                    val mid = LatLng(p.lat + (bq.first.lat - p.lat) * f, p.lng + (bq.first.lng - p.lng) * f)
                    val nearJn = jnPts.any { it.distanceTo(mid) < 14.0 }
                    val nearBand = bands.any { it.c.distanceTo(mid) < it.halfWalk + 5.0 }
                    var blockedByOther = false
                    if (!nearJn && !nearBand && gap >= 1.5) {
                        val mLat = Math.floor(mid.lat / cell).toLong(); val mLng = Math.floor(mid.lng / cell).toLong()
                        outer@ for (dy in -1..1) for (dx in -1..1) {
                            for (ri in allRoadGrid[(mLat + dy) * 10_000_000L + (mLng + dx)] ?: continue) {
                                val r = roads[ri]
                                if (r === a || r === bWay) continue
                                val clearance = surfaceW[ri] / 2.0 + gap / 2.0 // its pavement would lie under the strip
                                for (j in 0 until r.points.size - 1) {
                                    if (mid.distanceTo(nearestOnSeg(mid, r.points[j], r.points[j + 1])) < clearance) {
                                        blockedByOther = true
                                        break@outer
                                    }
                                }
                            }
                        }
                    }
                    if (gap >= 1.5 && !nearJn && !nearBand && !blockedByOther) {
                        if (runN > 0 && abs(gap - runW) > 2.5) flush()
                        run += mid; runW = if (runN == 0) gap else minOf(runW, gap); runN++ // as wide as the gap at its narrowest
                    } else flush()
                } else flush()
                m += 15.0
            }
            flush()
        }
    }

    private fun nearestOnSeg(p: LatLng, a: LatLng, b: LatLng): LatLng {
        val kx = Math.cos(Math.toRadians(a.lat))
        val bx = (b.lng - a.lng) * kx; val by = b.lat - a.lat
        val px = (p.lng - a.lng) * kx; val py = p.lat - a.lat
        val l2 = bx * bx + by * by
        val t = if (l2 <= 0) 0.0 else ((px * bx + py * by) / l2).coerceIn(0.0, 1.0)
        return LatLng(a.lat + by * t, a.lng + (b.lng - a.lng) * t)
    }

    @Serializable private data class Geom(val lat: Double, val lon: Double)
    @Serializable private data class El(
        val type: String = "", val id: Long = 0L, val tags: Map<String, String>? = null, val geometry: List<Geom>? = null,
        val lat: Double? = null, val lon: Double? = null,
    )
    @Serializable private data class Resp(val elements: List<El> = emptyList(), val remark: String? = null)

    private val json = Json { ignoreUnknownKeys = true }

    /** The streets, crossings, paint nodes and curb points of [boxes], one request for all; side roads ([SIDE_ROADS]) only where a crossing touches them, so a parking lot's aisles cost nothing. */
    internal fun overpassQuery(vararg boxes: String): String {
        fun each(selector: String) = boxes.joinToString("") { "$selector$it;" }
        return "[out:json][timeout:18];" +
            "(" + each("way[\"footway\"=\"crossing\"]") + each("way[\"cycleway\"=\"crossing\"]") + each("way[\"highway\"=\"crossing\"]") + ")->.x;" +
            "(" + each("node[\"highway\"=\"crossing\"]") + ")->.c;node(w.x)->.v;(" +
            each("way[\"highway\"~\"^(motorway|trunk|primary|secondary|tertiary|unclassified|residential|living_street)(_link)?$\"]") + ".x;" +
            "way(bn.v)[\"highway\"~\"^(service|busway)$\"];way(bn.c)[\"highway\"~\"^(service|busway)$\"];" +
            each("node[\"highway\"~\"^(stop|traffic_signals|crossing)$\"]") + each("node[\"road_marking\"~\"stop_line\"]") + each("node[\"barrier\"=\"kerb\"]") +
            ");out tags geom;"
    }

    /**
     * [ways] with only the side roads that carry a crossing TAGGED as marked, written as plain service roads (an aisle or driveway under a crosswalk is
     * drawn as pavement like any other). An untagged sidewalk line over a driveway or an alley says nothing about paint, so it brings no road and no bars.
     */
    internal fun crossedSideRoads(ways: List<Way>, nodes: List<Node>): List<Way> {
        if (ways.none { it.tags["highway"] in SIDE_ROADS }) return ways
        val at = markedCrossingPoints(ways, nodes)
        return ways.mapNotNull { crossedSideRoad(it, at) }
    }

    /** The points of every crossing tagged as marked. */
    internal fun markedCrossingPoints(ways: List<Way>, nodes: List<Node>): Set<Long> {
        fun marked(t: Map<String, String>) = (t["crossing"] != null || t["crossing:markings"] != null) && PaintConvention.crossingPainted(t)
        val at = HashSet<Long>()
        for (w in ways) if (isCrossing(w.tags) && marked(w.tags)) for (p in w.points) at += key(p)
        for (n in nodes) if (n.tags["highway"] == "crossing" && marked(n.tags)) at += key(n.point)
        return at
    }

    /** [w] as [crossedSideRoads] gives it, with the marked crossings' points [at]: itself when it is no side road, null when no such crossing touches it. */
    internal fun crossedSideRoad(w: Way, at: Set<Long>): Way? =
        if (w.tags["highway"] !in SIDE_ROADS) w
        else if (w.points.none { key(it) in at }) null
        else Way(w.tags - "service" + ("highway" to "service"), w.points)

    private fun isCrossing(t: Map<String, String>) = t["footway"] == "crossing" || t["cycleway"] == "crossing" || t["highway"] == "crossing"

    /** A road with a class of its own, no service road and no path. */
    fun isStreet(t: Map<String, String>): Boolean = t["highway"].let { it == "motorway" || it == "motorway_link" || PaintedRoadRules.appliesTo(it) }

    /** A road that is read for the crossings on it, not for its place. */
    internal fun isSideRoad(t: Map<String, String>): Boolean = t["highway"] in SIDE_ROADS && !isCrossing(t)

    /** How long a server may stay silent before the next one is asked as well, and how long any may take in all. */
    private const val SILENT_MS = 3_000L
    private const val ANSWER_S = 22L

    /**
     * Streets, crossings, stop signs, signals and curb points of [boxes] (south, west, north, east), in one request. Null when no server
     * answered. An answer without a single street is not believed on one server's word: a second one is asked, and if none backs it the
     * reply is marked unsure ([PaintSquares.Reply.sure]).
     */
    fun fetch(http: OkHttpClient, boxes: List<DoubleArray>): PaintSquares.Reply? {
        val query = overpassQuery(*boxes.map { b -> b.joinToString(",", "(", ")") { String.format(java.util.Locale.US, "%.7f", it) } }.toTypedArray())
        val client = http.newBuilder().connectTimeout(5, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).callTimeout(ANSWER_S, TimeUnit.SECONDS).build()
        fun PaintSquares.Reply.bare() = ways.none { JUNCTION_CLASSES.matches(it.way.tags["highway"].orEmpty()) }
        val (server, first) = OverpassEndpoints.first(client, query, SILENT_MS) { parse(it.byteStream()) } ?: return null
        if (!first.bare()) return first
        val second = OverpassEndpoints.first(client, query, SILENT_MS, skip = server) { parse(it.byteStream()) }?.second
            ?: return PaintSquares.Reply(first.ways, first.nodes, sure = false)
        if (!second.bare()) OverpassEndpoints.markFailed(server)
        return second
    }

    /** The same reply read from [url] (a saved answer served locally while iterating, so a test does
     *  not keep asking the public servers); null on any failure. */
    fun fetchFrom(http: OkHttpClient, url: String): Pair<List<Way>, List<Node>>? = runCatching {
        http.newCall(okhttp3.Request.Builder().url(url).build()).execute().use { r ->
            if (!r.isSuccessful) null else r.body?.byteStream()?.let { parse(it) }?.let { p ->
                val nodes = p.nodes.map { it.node }
                crossedSideRoads(p.ways.map { it.way }, nodes) to nodes
            }
        }
    }.getOrNull()

    /** A reply with a `remark` of an error is one the server gave up on half way (it still says 200), so it is none. */
    @OptIn(ExperimentalSerializationApi::class)
    internal fun parse(stream: java.io.InputStream): PaintSquares.Reply {
        val resp = json.decodeFromStream<Resp>(stream)
        if (resp.remark?.contains("error", ignoreCase = true) == true) throw java.io.IOException("cut short")
        val ways = resp.elements.mapNotNull { e ->
            val g = e.geometry ?: return@mapNotNull null
            if (e.type != "way" || g.size < 2) return@mapNotNull null
            PaintSquares.RawWay(e.id, Way(e.tags.orEmpty(), g.map { LatLng(it.lat, it.lon) }))
        }
        val nodes = resp.elements.mapNotNull { e ->
            if (e.type != "node" || e.lat == null || e.lon == null) null else PaintSquares.RawNode(e.id, Node(e.tags.orEmpty(), LatLng(e.lat, e.lon)))
        }
        return PaintSquares.Reply(ways, nodes)
    }
}
