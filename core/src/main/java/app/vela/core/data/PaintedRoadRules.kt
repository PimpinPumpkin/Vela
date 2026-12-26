package app.vela.core.data

import app.vela.core.roadsurface.PavementWidths

import app.vela.core.data.PaintedRoads.Color
import app.vela.core.data.PaintedRoads.Kind

/**
 * Lane-line rules for [PaintedRoads], fitted to the street paint Google Maps draws at 202 junctions, from OpenStreetMap's tags alone.
 * Pure functions: tags in, line offsets out. Offsets are meters right of the way's direction, like [PaintedRoads.Mark.offsetM].
 */
object PaintedRoadRules {
    /** L4: nominal lane width, the widest a lane is laid, and the margin behind a solid white edge line. */
    const val LANE_W = 3.1
    const val LANE_MAX_W = 3.7
    /** Lanes are laid at least this wide ([PaintedRoads.LANE_M]); a narrower fit is the margins squeezing them, and the block grows past them. */
    const val LANE_MIN_W = 3.3
    const val EDGE_IN_M = 2.5
    /** Plain edge lines are right 12% of the time and unpredictable from tags, so they are off; the margins they imply still place the lanes. */
    const val DRAW_EDGE_LINES = false
    /** L5: the hand rule draws an edge line on a side where the spare width is at least this. */
    const val EDGE_MIN_SPARE = 1.4
    /** L1: an untagged residential or unclassified road gets a center line from this width. */
    const val RES_CENTER_MIN_W = 7.0
    /** L9: dash and gap at the z20 view; the layer's dash array (5, 7.5) in line widths draws them at zoom 19. */
    const val DASH_M = 0.94
    const val GAP_M = 1.39
    /** S3: lines stop this far on the road side of the generator's own crosswalk band. */
    const val STOP_PAST_BAND_M = 0.3
    /** A1: an arrow sits this far before the end of the lines. */
    const val ARROW_BACK_M = 5.0

    private val RANK = mapOf("motorway" to 7, "trunk" to 6, "primary" to 5, "secondary" to 4, "tertiary" to 3, "unclassified" to 2,
        "residential" to 1, "trunk_link" to 4, "primary_link" to 4, "secondary_link" to 3, "tertiary_link" to 2)
    private val CENTER_CLASSES = setOf("trunk", "primary", "secondary", "tertiary", "unclassified", "residential")
    /** P3: outside the measured countries a road without a center tag gets one from this rank (4 = secondary). */
    private const val CENTER_MIN_RANK_ABROAD = 4
    /** L2: the Americas paint yellow center lines; measured in the US, Canada follows its rule. Everywhere else white. */
    private val YELLOW = setOf("US", "CA", "MX", "AG", "AI", "AR", "AW", "BB", "BL", "BM", "BO", "BQ", "BR", "BS", "BZ", "CL", "CO", "CR", "CU",
        "CW", "DM", "DO", "EC", "FK", "GD", "GF", "GP", "GT", "GY", "HN", "HT", "JM", "KN", "KY", "LC", "MF", "MQ", "MS", "NI", "PA", "PE",
        "PM", "PR", "PY", "SR", "SV", "SX", "TC", "TT", "UY", "VC", "VE", "VG", "VI")

    /** The hand rule's edge lines (L5) are drawn too on roads of at least this rank (4 = secondary), beside the trees': on 79 held-out
     *  junctions rank 3 draws 78 km of lines where 55 are real (recall .66, precision .49), rank 5 and the trees alone fall to recall .55. */
    private const val HAND_EDGE_MIN_RANK = 4

    /** L2: the center line's color for a country code (ISO 3166 alpha-2, any case); unknown or null is white. */
    fun centerColor(country: String?): Color = if (country != null && country.uppercase() in YELLOW) Color.YELLOW else Color.WHITE

    /** Surfaces nobody paints lines on, at any class, and the hard paver surfaces of plazas and old streets, unmarked on tertiary and below (a boulevard tagged sett can still have a center line). */
    private val UNPAVED = setOf("unpaved", "gravel", "dirt", "ground", "grass", "compacted", "fine_gravel", "pebblestone", "earth", "sand", "mud", "grass_paver")
    private val PAVERS = setOf("sett", "cobblestone", "paving_stones", "unhewn_cobblestone", "cobblestone:flattened", "pavers", "bricks", "brick")

    /**
     * Rule P2: a way that carries no lane, center, edge, bike or arrow paint, from its tags alone: an area, a pedestrian or living street, a circular junction (a plaza ring), a road
     * tagged `lane_markings=no`, a covered way (under a deck or building), an unpaved surface, or a paver surface on tertiary and below.
     */
    fun isUnmarked(t: Map<String, String>): Boolean {
        if (!PaintConvention.enabled) return false
        if (t["area"] == "yes") return true
        val hw = t["highway"]
        if (hw == "pedestrian" || hw == "living_street") return true
        if (t["junction"] == "circular") return true
        if (t["lane_markings"] == "no") return true
        val cov = t["covered"]
        if (cov != null && cov != "no") return true
        val sf = t["surface"] ?: return false
        return sf in UNPAVED || sf in PAVERS && (RANK[hw] ?: 0) <= 3
    }

    /** Rule P3: the way's tags say it has a center line (`lane_markings=yes` with 2 or more lanes, or a `centre_line` or `divider` tag). */
    fun centerTagged(t: Map<String, String>): Boolean {
        if (!PaintConvention.enabled) return false
        val lanes = intTag(t, "lanes") ?: 0
        if (t["lane_markings"] == "yes" && lanes >= 2) return true
        return listOf("centre_line", "centreline", "divider").any { k -> t[k].let { it != null && it != "no" } }
    }

    fun appliesTo(highway: String?): Boolean = highway != null && highway != "motorway" && highway != "motorway_link" && highway in RANK

    /** Lane counts of a road: [fwd] and [bwd] lanes, whether the way says how many ([counted]). */
    class Counts(val fwd: Int, val bwd: Int, val counted: Boolean)

    private fun turns(v: String?): List<String>? = v?.split('|')?.map { it.trim() }
    private fun intTag(t: Map<String, String>, k: String): Int? = t[k]?.trim()?.takeIf { it.isNotEmpty() && it.all(Char::isDigit) }?.toInt()

    /** L6 and the lane split: tagged counts, else turn:lanes counts, else an even split; with [w] (the width) an untagged count comes from it. */
    fun counts(t: Map<String, String>, oneway: Boolean, w: Double?): Counts {
        val n = intTag(t, "lanes")
        val tf = turns(if (oneway) t["turn:lanes"] else t["turn:lanes:forward"]); val tb = if (oneway) null else turns(t["turn:lanes:backward"])
        val counted = n != null || intTag(t, "lanes:forward") != null || intTag(t, "lanes:backward") != null || tf != null
        if (oneway) {
            val k = n ?: tf?.size ?: if (w != null && w > 0) maxOf(1, Math.rint(w / LANE_W).toInt()) else 1
            return Counts(minOf(k, 8), 0, counted)
        }
        val both = minOf(1, intTag(t, "lanes:both_ways") ?: 0)
        var f = intTag(t, "lanes:forward") ?: tf?.size
        var b = intTag(t, "lanes:backward") ?: tb?.size
        val total = (n ?: when {
            f != null && b != null -> f + b + both
            w != null && w > 0 -> maxOf(2, Math.rint((w - 1.0) / LANE_W).toInt())
            else -> (f ?: 1) + (b ?: 1) + both
        }) - both
        if (f == null && b == null) { f = (total + 1) / 2; b = total - f } else if (f == null) f = maxOf(1, total - b!!) else if (b == null) b = maxOf(1, total - f)
        return Counts(maxOf(1, minOf(f!!, 6)), maxOf(1, minOf(b!!, 6)), counted)
    }

    private class WM(val a: Double, val b: Double, val uncounted: Double? = null)
    private val WIDTH = mapOf(
        "unclassified|twoway" to WM(3.0, 3.2, 5.36), "unclassified|oneway" to WM(3.0, 3.2, 3.95), "primary|oneway" to WM(2.62, 3.2),
        "tertiary|oneway" to WM(4.59, 3.2, 10.38), "tertiary|twoway" to WM(4.74, 3.2, 12.12), "residential|twoway" to WM(3.12, 3.2, 9.99),
        "primary|twoway" to WM(3.93, 3.2, 13.6), "trunk|twoway" to WM(1.02, 3.2), "secondary|twoway" to WM(4.59, 3.2),
        "residential|oneway" to WM(4.3, 3.2, 7.11), "secondary|oneway" to WM(4.07, 3.2, 12.2))
    private val WIDTH_DEFAULT = WM(4.2, 3.2)

    /** W1: the carriageway width without any outline. */
    fun width(t: Map<String, String>, oneway: Boolean): Double {
        t["width"]?.replace("m", "")?.trim()?.toDoubleOrNull()?.let { if (it in 3.0..40.0) return it }
        val hw = (t["highway"] ?: "").removeSuffix("_link")
        val c = counts(t, oneway, null)
        val m = WIDTH["$hw|${if (oneway) "oneway" else "twoway"}"] ?: WIDTH_DEFAULT
        val n = c.fwd + c.bwd
        return if (c.counted) m.a + m.b * n else m.uncounted ?: (m.a + m.b * n)
    }

    /** A road's rule inputs, computed once per way. */
    class Road(val tags: Map<String, String>, val oneway: Boolean, val country: String?, pavement: Boolean = false) {
        val hw = (tags["highway"] ?: "").removeSuffix("_link")
        val rank = RANK[tags["highway"]] ?: 0
        val w = if (pavement) minOf(width(tags, oneway), PavementWidths.widthM(tags)) else width(tags, oneway)
        private val minorUntagged = (hw == "residential" || hw == "unclassified") && !counts(tags, oneway, null).counted
        val c = counts(tags, oneway, if (minorUntagged) null else w)
        private val widthTagged = (tags["width"]?.replace("m", "")?.trim()?.toDoubleOrNull() ?: 0.0) >= RES_CENTER_MIN_W
        val lht = DrivingConvention.isLeft(country, tags)
        /** L1 */
        val bikeLane = listOf("cycleway", "cycleway:both", "cycleway:left", "cycleway:right").any { tags[it] == "lane" }
        /** Rule P3: the US and Canada (and no country) keep the measured rule; elsewhere a center line needs a tag or a class of secondary or above (every tertiary, unclassified and residential center in the 60-site aerial study was drawn where none was). */
        private val measured = country == null || PaintConvention.of(country).untaggedResidentialCenter
        val unmarked = isUnmarked(tags)
        val centerOk = !oneway && !unmarked && hw in CENTER_CLASSES && when {
            centerTagged(tags) -> true
            measured -> hw != "residential" && hw != "unclassified" || c.counted || widthTagged || bikeLane
            else -> rank >= CENTER_MIN_RANK_ABROAD
        }
    }

    class Line(val offsetM: Double, val kind: Kind, val color: Color)
    /** [edges]: lane boundaries left to right, [leftLanes]: lanes left of the center line (all lanes block for a one-way). */
    class Plan(val lines: List<Line>, val edges: List<Double>, val leftLanes: Int)

    /** What the generator knows about one piece (between junctions): its length and how far the nearest crosswalk band is from each end. */
    class Piece(val lenM: Double, val startJ: Boolean, val endJ: Boolean, val xing0: Double?, val xing1: Double?)

    private fun tagged(t: Map<String, String>, vararg keys: String): Double = if (keys.any { t[it] != null && t[it] !in NOT_A_LANE }) 1.0 else 0.0
    private val NOT_A_LANE = setOf("no", "separate", "none")
    private fun cyc(t: Map<String, String>, s: String) = tagged(t, "cycleway", "cycleway:both", "cycleway:$s")
    private fun park(t: Map<String, String>, s: String) = tagged(t, "parking:lane:both", "parking:lane:$s", "parking:both", "parking:$s")

    /** edge_l, depth-4 tree (trees_depth4.txt). No outline here: W_p10 and W_p90 are W, dl and dr half of it; a missing crossing is -1. */
    private fun edgeLeft(r: Road, p: Piece): Boolean {
        val t = r.tags; val w = r.w
        val cycL = cyc(t, "left"); val cycR = cyc(t, "right")
        return if (cycL <= 0.5) {
            if (w <= 13.98) { if (cycR <= 0.5) false else park(t, "left") > 0.5 } else if (w <= 17.32) r.c.bwd > 1.5 else false
        } else {
            val x0 = p.xing0 ?: -1.0
            if (x0 <= 4.06) { if (w <= 12.16) false else p.startJ } else if (r.c.fwd <= 1.5) w / 2 > 4.61 else w > 12.01
        }
    }

    /** edge_r, depth-4 tree. */
    private fun edgeRight(r: Road): Boolean {
        val t = r.tags; val w = r.w
        val cycL = cyc(t, "left"); val cycR = cyc(t, "right")
        val ms = t["maxspeed"]?.trim()?.split(' ')?.first()?.toDoubleOrNull() ?: -1.0
        val dr = w / 2
        return if (cycL <= 0.5) {
            if (dr <= 5.16) false else if (ms <= 27.5) cycR > 0.5 else false
        } else {
            if (w <= 18.54) { if (ms <= 27.5) dr > 5.94 else false } else true
        }
    }

    /**
     * L1 to L5: the center line, the dashed lane dividers and the solid white edge lines of one piece, laid across the
     * OSM-derived width. Edge lines come from the depth-4 trees, plus the hand rule (a side whose spare width, W minus the lanes
     * at 3.1 m, halved, is at least 1.4 m) on secondary and up. Lanes fill the space between the edge lines, each at most 3.7 m; extra width stays as equal margins.
     */
    fun plan(r: Road, p: Piece): Plan {
        val n = r.c.fwd + r.c.bwd
        val w = r.w
        val hand = (w - n * LANE_W) / 2 >= EDGE_MIN_SPARE
        val h = hand && r.rank >= HAND_EDGE_MIN_RANK
        var eL = edgeLeft(r, p) || h; var eR = edgeRight(r) || h
        // Margins the lanes keep clear of the curb: the drawn edge lines, plus (L4) the parking margin the hand rule finds room for.
        var mL = eL || hand; var mR = eR || hand
        // The margins and the lanes between them must fit; a tree that asks for more than the road holds is ignored.
        if ((mL || mR) && w - (if (mL) EDGE_IN_M else 0.0) - (if (mR) EDGE_IN_M else 0.0) < n * 2.6) { eL = false; eR = false; mL = false; mR = false }
        var lo = -w / 2 + if (mL) EDGE_IN_M else 0.0
        var hi = w / 2 - if (mR) EDGE_IN_M else 0.0
        // A lane is at least LANE_MIN_W wide (never wider than LANE_MAX_W, never so wide that the lanes leave the road); the block of lanes sits
        // centered between the margins and grows past them where the margins would squeeze it.
        val lw = minOf(maxOf((hi - lo) / maxOf(n, 1), LANE_MIN_W), LANE_MAX_W, w / maxOf(n, 1))
        val mid = (lo + hi) / 2
        val xs = List(n + 1) { mid + (it - n / 2.0) * lw }
        val out = ArrayList<Line>()
        val lb = if (r.oneway) 0 else if (r.lht) r.c.fwd else r.c.bwd
        if (!r.oneway && r.centerOk) out += Line(xs[lb], Kind.CENTER, centerColor(r.country))
        for (i in 1 until n) if (r.oneway || i != lb) out += Line(xs[i], Kind.LANE, Color.WHITE)
        // No plain edge line is drawn ([DRAW_EDGE_LINES]): there is a solid white line at this spot on about 12% of road length, and nothing
        // in the way's tags predicts which (US held-out, road-relative: dropping them takes precision .634 to .783 for recall .626 to .514).
        // The margins above still place the lane block, so the dividers stay where they were.
        if (DRAW_EDGE_LINES) {
            if (eL) out += Line(-w / 2 + EDGE_IN_M, Kind.EDGE, Color.WHITE)
            if (eR) out += Line(w / 2 - EDGE_IN_M, Kind.EDGE, Color.WHITE)
        }
        return Plan(out, xs, lb)
    }

    /** The turn token's class in the arrow tree. */
    private fun token(v: String): Int = when (v.trim().lowercase()) {
        "", "none" -> 1; "through" -> 2; "left" -> 3; "right" -> 4
        "through;left", "left;through" -> 5; "through;right", "right;through" -> 6; else -> 7
    }

    /** Paint arrows are a plain left or a plain right on the browse map, never a straight, combined or U-turn arrow. The browse layer draws only these, whatever the generator emits for an area with no country. */
    fun browseArrow(icon: String): Boolean = icon == "arrow-left" || icon == "arrow-right"

    /** A2 and the arrow tree: whether the lane that [value] (one entry of `turn:lanes`) describes gets an arrow. */
    fun arrowKept(value: String, r: Road): Boolean {
        val tk = token(value)
        // No area known (no country): nothing measured applies, so every tagged lane keeps the arrow its tag names.
        if (r.country == null) return tk != 1
        return tk in 3..4 && (r.w <= 14.45 || r.w > 16.91)
    }

    /** A1: the lateral offset of the middle of lane [i] of [k] listed lanes, for a direction of travel with or against the way. */
    fun arrowOffset(r: Road, plan: Plan, forward: Boolean, i: Int, k: Int): Double {
        val xs = plan.edges
        val lb = plan.leftLanes
        // The block of lanes this direction owns, left to right in the way's frame.
        val (a, b) = when {
            r.oneway -> xs.first() to xs.last()
            forward != r.lht -> xs[lb] to xs.last()  // right-hand traffic, travel with the way: right of the center
            else -> xs.first() to xs[lb]
        }
        val wd = (b - a) / k
        return if (forward) a + (i + 0.5) * wd else b - (i + 0.5) * wd
    }
}
