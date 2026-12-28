package app.vela.ui.nav

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.background
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.draw.clip
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp
import app.vela.core.junction.ArmKind
import app.vela.core.junction.ArrowDir
import app.vela.core.junction.JunctionSketch
import app.vela.core.model.Lane
import app.vela.core.model.ManeuverType
import app.vela.ui.dpadHighlight
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** Settings > Navigation "Junction picture", off by default. */
object JunctionPicture {
    val on = androidx.compose.runtime.mutableStateOf(false)

    fun init(context: android.content.Context) { on.value = prefs(context).getBoolean(KEY, false) }

    fun set(context: android.content.Context, value: Boolean) {
        on.value = value
        prefs(context).edit().putBoolean(KEY, value).apply()
    }

    private fun prefs(c: android.content.Context) = c.getSharedPreferences("vela_settings", android.content.Context.MODE_PRIVATE)
    private const val KEY = "junction_picture"
}

/** The picture's height over its width in portrait. */
private const val PICTURE_ASPECT = 0.66f

/**
 * The junction ahead, drawn under the turn card as one panel with it: the road you are on with its lanes and an arrow painted in each,
 * and a yellow arrow from the lanes to take into the road to take. A city junction has its cross street and green corners; a freeway
 * exit or fork is one carriageway with the exit lanes leaving it. Built from the step alone (its lanes, its turn, a roundabout's
 * shape): it says which lane and which way, and does not claim to look like the place. The lane strip moves to its foot. A tap
 * hides it for this turn.
 */
@Composable
internal fun JunctionPanel(sketch: JunctionSketch, lanes: List<Lane>, type: ManeuverType, dark: Boolean, color: Color, ink: Color, onDismiss: () -> Unit) {
    val cfg = LocalConfiguration.current
    val pal = remember(dark) { JunctionPalette.of(dark) }
    val shape = RoundedCornerShape(bottomStart = 16.dp, bottomEnd = 16.dp)
    val hide = androidx.compose.ui.res.stringResource(app.vela.R.string.nav_junction_hide)
    CompositionLocalProvider(LocalContentColor provides ink) {
        Column(Modifier.fillMaxWidth().dpadHighlight(shape).clip(shape).background(color).clickable(onClickLabel = hide, onClick = onDismiss)) {
            val box = if (cfg.screenHeightDp >= cfg.screenWidthDp) Modifier.fillMaxWidth().aspectRatio(1f / PICTURE_ASPECT)
                else Modifier.fillMaxWidth().height(min(cfg.screenHeightDp * 0.4f, 180f).dp)
            Canvas(box.clipToBounds()) { drawJunction(sketch, pal) }
            Box(Modifier.fillMaxWidth().background(Color.Black.copy(alpha = 0.22f)), contentAlignment = Alignment.Center) {
                val strip = Color.Black.copy(alpha = 0.22f).compositeOver(color)
                LaneDiagram(lanes, type, on = ink, plain = true, dimInk = androidx.compose.ui.graphics.lerp(ink, strip, 0.55f))
            }
        }
    }
}

/** Grass, curbs, asphalt and paint by day and at night. */
private class JunctionPalette(
    val ground: Color, val ground2: Color, val kerbTop: Color, val kerbSide: Color, val asphalt: Color, val asphalt2: Color,
    val paint: Color, val centerLine: Color, val guide: Color, val guideEdge: Color, val guideShine: Color, val freeGround: Color,
) {
    companion object {
        fun of(dark: Boolean) = if (!dark) JunctionPalette(
            Color(0xFF7DC67D), Color(0xFF7ABF7B), Color(0xFFEDFAF8), Color(0xFF64676E), Color(0xFF232329), Color(0xFF2E2F37),
            Color(0xF2F2F2F2), Color(0xFFE6A800), Color(0xFFF5C400), Color(0xFF7A5A00), Color(0xFFFFD21F), Color(0xFF7FAE80),
        ) else JunctionPalette(
            Color(0xFF3F6D37), Color(0xFF385C28), Color(0xFFB4BAC0), Color(0xFF3C3F46), Color(0xFF121317), Color(0xFF1B1C22),
            Color(0xE6D2D6DA), Color(0xFFB88400), Color(0xFFE8B800), Color(0xFF5A4300), Color(0xFFFFD84A), Color(0xFF385C28),
        )
    }
}

/** Lane width and lens: the scene is built in lane units (one unit = [LANE_M] meters) and projected by one pinhole camera. */
private const val LANE_M = 3.5f

/**
 * One perspective camera for the whole scene, 35.4 m up and pitched 50 degrees, set on a panel 438 px wide. A point is (x, y) in lane
 * units on the ground (x right, y forward, the junction's center at 0,0) plus a height [lift] in meters; every drawn point goes through [pt].
 */
private class Cam(val w: Float, private val sc: Float = 1f) {
    private val k = w / 438f
    private val th = Math.toRadians(50.0)
    private val sinT = sin(th).toFloat(); private val cosT = cos(th).toFloat()
    // [sc] scales the scene about the bottom edge's center.
    fun pt(x: Float, y: Float, lift: Float = 0f): Offset {
        val yy = max(BOTTOM + (y - BOTTOM) * sc, Y_CLAMP) // nothing nearer than the bottom edge is drawn: the lens would fold
        val xm = x * sc * LANE_M; val zc = JUNCTION_Z + yy * LANE_M + Z_SHIFT
        val hh = CAM_H - lift
        val depth = hh * sinT + zc * cosT
        val yc = -hh * cosT + zc * sinT
        return Offset((222f + FOCAL * xm / depth) * k, (135.5f - FOCAL * yc / depth - 88f) * k)
    }
    companion object {
        const val CAM_H = 35.4f; const val FOCAL = 263.9f; const val Z_SHIFT = 14.9f
        const val JUNCTION_Z = 7f   // the junction center is 7 m past the near kerb: a 14 m cross street
        const val Y_CLAMP = -10.5f
        const val BOTTOM = -6.7f    // the lane unit at the picture's bottom edge
    }
}

private typealias P = Pair<Float, Float>

private fun DrawScope.fillPoly(cam: Cam, pts: List<P>, color: Color, lift: Float = 0f, brush: Brush? = null) {
    if (pts.size < 3) return
    val p = Path()
    pts.forEachIndexed { i, (x, y) -> val o = cam.pt(x, y, lift); if (i == 0) p.moveTo(o.x, o.y) else p.lineTo(o.x, o.y) }
    p.close()
    if (brush != null) drawPath(p, brush) else drawPath(p, color)
}

private fun rect(x0: Float, y0: Float, x1: Float, y1: Float): List<P> = listOf(x0 to y0, x1 to y0, x1 to y1, x0 to y1)

/** A polyline thickened to a polygon [width] wide (lane units). */
private fun stroke(pts: List<P>, width: Float): List<P> {
    val l = ArrayList<P>(); val r = ArrayList<P>()
    for (i in pts.indices) {
        val a = pts[max(0, i - 1)]; val b = pts[min(pts.lastIndex, i + 1)]
        var dx = b.first - a.first; var dy = b.second - a.second
        val len = sqrt(dx * dx + dy * dy).coerceAtLeast(1e-4f); dx /= len; dy /= len
        val nx = dy * width / 2f; val ny = -dx * width / 2f
        l += (pts[i].first - nx) to (pts[i].second - ny); r += (pts[i].first + nx) to (pts[i].second + ny)
    }
    return l + r.reversed()
}

private fun head(tipFrom: P, dir: P, len: Float, half: Float): List<P> {
    val bx = tipFrom.first; val by = tipFrom.second
    return listOf(bx - dir.second * half to by + dir.first * half, bx + dir.second * half to by - dir.first * half, bx + dir.first * len to by + dir.second * len)
}

private fun rad(deg: Double) = deg * PI / 180.0
private fun dirOf(bearing: Double): P = sin(rad(bearing)).toFloat() to cos(rad(bearing)).toFloat()

// Paint, in meters turned into lane units: dashes 3 m on 6 m off and 0.18 m wide, double center line 0.18 m each with a 0.15 m gap, a 0.5 m stop line, kerb 0.7 m wide and 0.17 m high.
private const val M = 1f / LANE_M
private const val KERB = 0.7f * M
private const val KERB_H = 0.17f
private const val OPP_GAP = 1.2f // a motorway's median, lane units
private const val CROSS_MIN_LANES = 3 // a cross street is an avenue here, not a two-lane road
private const val ROAD_SHARE = 0.44f // of the picture's width at its bottom edge
private const val PX_PER_LANE = 35.35f // one lane's width at the bottom edge of a 438 px wide picture
private const val LINE = 0.18f * M

private fun DrawScope.drawJunction(s: JunctionSketch, pal: JunctionPalette) {
    val fw = s.freeway
    val n = s.lanes.size
    // A motorway carriageway is one way: no opposing lanes and no center line.
    val opp = if (fw) 0 else s.oppositeLanes
    val total = (n + opp).toFloat()
    val lh = s.leftHand
    // The approach road's lanes: right-hand traffic keeps them right of the center line, left-hand traffic left of it.
    val xc = if (lh) -total / 2f + n else -total / 2f + opp
    val laneX = { i: Int -> if (lh) -total / 2f + i + 0.5f else xc + i + 0.5f }
    val exit = s.arms.first { it.kind == ArmKind.EXIT }
    val through = s.arms.firstOrNull { it.kind == ArmKind.THROUGH }
    // Fit: the road at the bottom edge takes ROAD_SHARE of the picture's width (a motorway: the approach lanes; a city road: both ways).
    val fit = (ROAD_SHARE * 438f / (PX_PER_LANE * (if (fw) n else n + opp))).coerceIn(0.6f, 1.8f)
    val cam = Cam(size.width, fit)
    val big = 60f
    val ground = Brush.verticalGradient(listOf(if (fw) pal.freeGround else pal.ground, if (fw) pal.freeGround else pal.ground2))
    val asphalt = Brush.verticalGradient(listOf(pal.asphalt, pal.asphalt2))
    drawRect(ground)

    val validX = s.lanes.indices.filter { s.lanes[it].valid }.map { laneX(it) }
    val xs = if (validX.isEmpty()) laneX(n / 2) else validX.average().toFloat()
    // A fork or exit leaves the side of the road, not its middle: its arm starts in the lanes to take, just ahead of the bottom edge.
    val shallow = !s.ring && abs(exit.bearingDeg) < 60.0
    val ox = if (shallow) xs else 0f
    val oy = if (shallow) -2.4f else 0f
    val oneWay = fw && shallow
    // The exit road is as wide as its lane count (the lanes the data sends into it, one each way at least); a ramp is one way.
    val exitHw = if (oneWay) exit.lanesEachWay / 2f else max(exit.lanesEachWay, if (shallow || s.ring) 1 else CROSS_MIN_LANES).toFloat()
    // A plain 90 degree turn at a four-way junction: the corner blocks are raised kerbs with a rounded corner.
    val fourWay = !s.ring && !shallow && through != null && abs(abs(exit.bearingDeg) - 90.0) < 1.0
    val d = dirOf(exit.bearingDeg); val nrm: P = d.second to -d.first
    val sgn = if (exit.bearingDeg < 0) -1f else 1f
    // The gore: the wedge between the lanes that go on and the exit lanes, from the exit's inner corner to where the road ahead has lost them.
    val innerX = ox - sgn * nrm.first * exitHw; val innerY = oy - sgn * nrm.second * exitHw
    val goreL = big // the gore's edge lines run off the picture: a mid-picture end of the wedge read as a road end
    val tipX = innerX + d.first * goreL; val tipY = innerY + d.second * goreL
    data class Road(val bearing: Double, val hw: Float, val ox: Float = 0f, val oy: Float = 0f)
    fun quad(r: Road, grow: Float): List<P> {
        val dd = dirOf(r.bearing); val nn: P = dd.second to -dd.first
        val hw = r.hw + grow
        return listOf(
            (r.ox + nn.first * hw - dd.first * grow) to (r.oy + nn.second * hw - dd.second * grow),
            (r.ox - nn.first * hw - dd.first * grow) to (r.oy - nn.second * hw - dd.second * grow),
            (r.ox - nn.first * hw + dd.first * big) to (r.oy - nn.second * hw + dd.second * big),
            (r.ox + nn.first * hw + dd.first * big) to (r.oy + nn.second * hw + dd.second * big),
        )
    }
    val exitRoad = Road(exit.bearingDeg, exitHw, ox, oy)
    fun mains(grow: Float): List<List<P>> = if (oneWay) {
        val lo = -total / 2f - grow; val hi = total / 2f + grow
        // Past the gore tip the road ahead is narrower by the lanes that left it.
        // One polygon: two abutting rectangles left a hairline seam across the road where they met.
        listOf(
            if (sgn > 0) listOf(lo to -big, hi to -big, hi to innerY, innerX + grow to innerY, innerX + grow to big, lo to big)
            else listOf(lo to -big, hi to -big, hi to big, innerX - grow to big, innerX - grow to innerY, lo to innerY),
        )
    } else buildList {
        add(quad(Road(180.0, total / 2f), grow)); if (through != null) add(quad(Road(0.0, total / 2f), grow))
        // At an at-grade turn the exit road is a cross street: it runs on across the junction too.
        if (!s.ring && !shallow) add(quad(Road(exit.bearingDeg + 180.0, exitHw), grow))
    }
    fun disc(r: Float, c: Color, lift: Float = 0f) {
        val pts = (0 until 40).map { val a = it * 2 * PI / 40; (r * sin(a)).toFloat() to (r * cos(a)).toFloat() }
        fillPoly(cam, pts, c, lift)
    }
    val ringOuter = 3.4f; val ringInner = 1.5f
    val edge = if (fw) 0.08f else KERB
    if (!fourWay) {
        mains(edge).forEach { fillPoly(cam, it, pal.kerbTop) }
        fillPoly(cam, quad(exitRoad, edge), pal.kerbTop)
    }
    if (s.ring) disc(ringOuter + KERB, pal.kerbTop)
    mains(0f).forEach { fillPoly(cam, it, pal.asphalt, brush = asphalt) }
    // A motorway is a divided road: the other carriageway runs beside it on the side away from the exit, past a barrier in the median,
    // so the picture is road to the edge.
    val oppLo = if (!fw || s.ring) 0f else if (sgn > 0) -total / 2f - OPP_GAP - total else total / 2f + OPP_GAP
    if (fw && !s.ring) {
        fillPoly(cam, rect(oppLo - edge, -big, oppLo + total + edge, big), pal.kerbTop)
        fillPoly(cam, rect(oppLo, -big, oppLo + total, big), pal.asphalt, brush = asphalt)
        val mid = if (sgn > 0) oppLo + total + OPP_GAP / 2f else oppLo - OPP_GAP / 2f
        fillPoly(cam, rect(mid - 0.12f, -big, mid + 0.12f, big), pal.kerbTop)
    }
    fillPoly(cam, quad(exitRoad, 0f), pal.asphalt, brush = asphalt)
    if (s.ring) { disc(ringOuter, pal.asphalt); disc(ringInner + KERB, pal.kerbTop); disc(ringInner, pal.ground) }
    if (fourWay) {
        // Each corner block is a raised kerb: a darker side face on the ground, the light top face and the grass lifted 0.17 m, the corner rounded (5 m).
        val w = total / 2f; val g = KERB; val r = 5f * M
        for (sx in listOf(-1f, 1f)) for (sy in listOf(-1f, 1f)) {
            val cx = sx * w; val cy = sy * exitHw
            fun at(u: Float, v: Float): P = (cx + sx * u) to (cy + sy * v)
            fun arc(rr: Float) = (0..10).map { val th = it * PI / 20.0; at(r - (rr * cos(th)).toFloat(), r - (rr * sin(th)).toFloat()) }
            val outline = listOf(at(-g, big)) + arc(r + g) + listOf(at(big, -g), at(big, big))
            val block = listOf(at(0f, big)) + arc(r) + listOf(at(big, 0f), at(big, big))
            fillPoly(cam, outline, pal.kerbSide)
            fillPoly(cam, outline, pal.kerbTop, KERB_H)
            fillPoly(cam, block, pal.ground, KERB_H, ground)
        }
    }

    // Lane lines: dashed between lanes of one direction, a double center line between the directions (city roads only), a stop line.
    val e = (if (s.ring) ringOuter else if (abs(exit.bearingDeg) >= 60.0) exitHw else 1.2f) + 0.5f
    fun dashed(x: Float, y0: Float, y1: Float) {
        var y = max(y0, Cam.BOTTOM - 4f)
        while (y < y1) { fillPoly(cam, rect(x - LINE / 2, y, x + LINE / 2, min(y + 3f * M, y1)), pal.paint); y += 9f * M }
    }
    if (fw) {
        for (i in 1 until n) {
            val goesOn = !s.lanes[i - 1].valid && !s.lanes[i].valid
            dashed(laneX(i) - 0.5f, -big, if (goesOn || !shallow) big else oy)
        }
        if (!s.ring) for (i in 1 until n) dashed(oppLo + i, -big, big)
    } else {
        val sides = if (through != null) listOf(-1, 1) else listOf(-1)
        for (sg in sides) {
            val a = if (sg < 0) -big else e + 0.2f; val b = if (sg < 0) -(e + 0.2f) else big
            for (i in 1 until n) dashed(laneX(i) - 0.5f, a, b)
            for (j in 1 until opp) dashed(if (lh) xc + j else -total / 2f + j, a, b)
            val cx = if (lh) -total / 2f + n else xc
            val gap = 0.075f * M
            fillPoly(cam, rect(cx - gap - LINE, a, cx - gap, b), pal.centerLine); fillPoly(cam, rect(cx + gap, a, cx + gap + LINE, b), pal.centerLine)
        }
        // the stop line across the approach lanes, 0.4 m
        val sx0 = if (lh) -total / 2f else xc; val sx1 = if (lh) xc else total / 2f
        fillPoly(cam, rect(sx0, -(e + 0.1f), sx1, -(e + 0.1f) + 0.5f * M), pal.paint)
    }
    if (!s.ring && !shallow) {
        // The cross street's own lines, both ways out of the junction: dashed between its lanes (when it has two or more each way), a double center line.
        val st = total / 2f + KERB
        for (sd in listOf(1f, -1f)) for (k in 1 until exit.lanesEachWay) for (o in listOf(-k.toFloat(), k.toFloat())) {
            var t = st
            while (t < 40f) {
                fillPoly(cam, stroke(listOf((d.first * sd * t + nrm.first * o) to (d.second * sd * t + nrm.second * o), (d.first * sd * (t + 3f * M) + nrm.first * o) to (d.second * sd * (t + 3f * M) + nrm.second * o)), LINE), pal.paint); t += 9f * M
            }
        }
        for (sd in listOf(1f, -1f)) for (o in listOf(-(0.075f * M + LINE / 2), 0.075f * M + LINE / 2)) {
            fillPoly(cam, stroke(listOf((d.first * sd * st + nrm.first * o) to (d.second * sd * st + nrm.second * o), (d.first * sd * big + nrm.first * o) to (d.second * sd * big + nrm.second * o)), LINE), pal.centerLine)
        }
    }
    if (oneWay) {
        // The exit lanes as lanes of their own, then the gore's edge lines (the gore itself is the grass wedge between them).
        for (k in 1 until exit.lanesEachWay) {
            val off = k - exit.lanesEachWay / 2f
            var t = 0f
            while (t < 8f) {
                val bx = ox + nrm.first * off + d.first * t; val by = oy + nrm.second * off + d.second * t
                fillPoly(cam, stroke(listOf(bx to by, bx + d.first * 3f * M to by + d.second * 3f * M), LINE), pal.paint); t += 9f * M
            }
        }
        fillPoly(cam, stroke(listOf(innerX to innerY, tipX to tipY), 0.3f * M), pal.paint)
        fillPoly(cam, stroke(listOf(innerX to innerY, innerX to tipY), 0.3f * M), pal.paint)
    }
    // A painted arrow in every lane (through lanes straight), bright where the lane serves this maneuver, dim like the row elsewhere.
    s.lanes.forEachIndexed { i, ln ->
        val col = if (ln.valid) pal.paint else pal.paint.copy(alpha = pal.paint.alpha * 0.8f)
        // the ribbon runs in the valid lane, so that lane's arrow is left to the ribbon (the lane row names it)
        if (abs(laneX(i) - xs) > 0.6f || fw && !ln.valid) for (a in ln.arrows) paintArrow(cam, laneX(i), -(e + 0.2f) - 5.5f * M, a, col)
    }

    // The guidance ribbon: 0.85 of a lane wide, from the center of the lane(s) to take through the junction into the exit lane.
    val side: P = if (lh) -d.second to d.first else d.second to -d.first
    val off = if (oneWay) 0f else exitHw / 2f
    // The ribbon ends inside the exit road, well past the kerb of the road it leaves.
    val reach = if (shallow) 7.5f else if (s.ring) ringOuter + 3.2f else total / 2f + 2.8f
    val ex = ox + d.first * reach + side.first * off; val ey = oy + d.second * reach + side.second * off
    val path = ArrayList<P>()
    val sy = Cam.BOTTOM + 0.1f
    if (s.ring) {
        val rm = (ringOuter + ringInner) / 2f
        bezier(xs to sy, xs to sy + 3f, 0f to -rm - 1.6f, 0f to -rm, path, 12)
        val ccw = !s.ringClockwise
        val phiE = exit.bearingDeg
        var sweep = if (ccw) ((180.0 - phiE) % 360.0 + 360.0) % 360.0 else ((phiE - 180.0) % 360.0 + 360.0) % 360.0
        if (sweep < 20.0) sweep += 360.0
        val steps = (sweep / 8.0).toInt().coerceAtLeast(6)
        for (k in 1..steps) {
            val phi = 180.0 + (if (ccw) -1 else 1) * sweep * k / steps
            path += (rm * sin(rad(phi))).toFloat() to (rm * cos(rad(phi))).toFloat()
        }
        path += ex to ey
    } else {
        val dist = sqrt((ex - xs) * (ex - xs) + (ey - sy) * (ey - sy))
        bezier(xs to sy, xs to sy + dist * 0.55f, (ex - d.first * dist * 0.4f) to (ey - d.second * dist * 0.4f), ex to ey, path, 32)
    }
    val last = path.last(); val prev = path[path.size - 2]
    var tx = last.first - prev.first; var ty = last.second - prev.second
    val tl = sqrt(tx * tx + ty * ty).coerceAtLeast(1e-4f); tx /= tl; ty /= tl
    val wd = 0.85f
    val dirT: P = tx to ty
    fillPoly(cam, stroke(path, wd * 1.08f), pal.guideEdge)
    fillPoly(cam, stroke(path, wd * 0.96f), pal.guide)
    fillPoly(cam, stroke(path, wd * 0.4f), pal.guideShine.copy(alpha = 0.7f))
    fillPoly(cam, head(last, dirT, 1.1f, wd * 0.98f), pal.guideEdge)
    fillPoly(cam, head(last, dirT, 1.0f, wd * 0.88f), pal.guide)
}

private fun bezier(p0: P, p1: P, p2: P, p3: P, out: MutableList<P>, steps: Int) {
    for (i in 0..steps) {
        val t = i / steps.toFloat(); val u = 1 - t
        val a = u * u * u; val b = 3 * u * u * t; val c = 3 * u * t * t; val d = t * t * t
        out += (a * p0.first + b * p1.first + c * p2.first + d * p3.first) to (a * p0.second + b * p1.second + c * p2.second + d * p3.second)
    }
}

/**
 * One painted road-marking arrow at lane center [x], its base at [y]: about 5 m long, a 0.3 m shaft, a head 1.6 m long and 1.1 m wide;
 * a turn arrow bends to its side after the shaft, as the standard markings do. Drawn flat on the ground through the camera, so it is
 * foreshortened with the road.
 */
private fun DrawScope.paintArrow(cam: Cam, x: Float, y: Float, dir: ArrowDir, color: Color) {
    val ang = when (dir) {
        ArrowDir.STRAIGHT -> 0.0; ArrowDir.RIGHT -> 90.0; ArrowDir.SLIGHT_RIGHT -> 40.0
        ArrowDir.LEFT, ArrowDir.UTURN -> -90.0; ArrowDir.SLIGHT_LEFT -> -40.0
    }
    val shaft = 0.3f * M; val headLen = 1.6f * M; val headHalf = 0.55f * M
    val pts = ArrayList<P>()
    val tip: P; val td: P
    if (ang == 0.0) {
        pts += x to y; pts += x to y + 3.5f * M; tip = x to y + 3.5f * M; td = 0f to 1f
    } else {
        val bend = y + 2.6f * M; val v = dirOf(ang)
        pts += x to y; pts += x to bend - 0.5f * M; pts += x + v.first * 0.45f * M to bend + v.second * 0.45f * M + 0.1f * M; pts += x + v.first * 1.9f * M to bend + v.second * 1.9f * M
        tip = pts.last(); td = v
    }
    fillPoly(cam, stroke(pts, shaft), color)
    fillPoly(cam, head(tip, td, headLen, headHalf), color)
}
