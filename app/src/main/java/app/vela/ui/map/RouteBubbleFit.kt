package app.vela.ui.map

import kotlin.math.abs

/** A point of a route on the screen, in px. */
internal data class Px(val x: Float, val y: Float)

/** A box on the screen, in px. */
internal data class PxBox(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    fun near(o: PxBox, gap: Float) = left < o.right + gap && o.left < right + gap && top < o.bottom + gap && o.top < bottom + gap
    fun covers(p: Px) = p.x > left && p.x < right && p.y > top && p.y < bottom
    fun overlap(o: PxBox): Float {
        val w = minOf(right, o.right) - maxOf(left, o.left)
        val h = minOf(bottom, o.bottom) - maxOf(top, o.top)
        return if (w > 0f && h > 0f) w * h else 0f
    }

    /** The share of this box inside [o]. */
    fun inside(o: PxBox): Float {
        val area = (right - left) * (bottom - top)
        return if (area <= 0f) 0f else (overlap(o) / area).coerceIn(0f, 1f)
    }
}

/** Which corner of the bubble its tail hangs from. The body lies on the other side of the point. */
internal enum class TailCorner(val left: Boolean, val top: Boolean) {
    BOTTOM_RIGHT(false, false), BOTTOM_LEFT(true, false), TOP_RIGHT(false, true), TOP_LEFT(true, true);

    fun mirrored() = entries.first { it.left != left && it.top == top }
    fun flipped() = entries.first { it.left == left && it.top != top }

    /** The bubble of [w] by [h] px whose tail tip is at [p]. */
    fun box(p: Px, w: Float, h: Float): PxBox {
        val l = if (left) p.x else p.x - w
        val t = if (top) p.y else p.y - h
        return PxBox(l, t, l + w, t + h)
    }
}

/** One route's bubble before it is placed: its line on the screen, the point on it where it would
 *  stand, the corner it would have, and its size. */
internal class BubbleAsk(val line: List<Px>, val at: Int, val corner: TailCorner, val w: Float, val h: Float)

/** Where it stands: an index into its line, and the corner its tail hangs from. */
internal data class BubbleFit(val at: Int, val corner: TailCorner)

/**
 * Places the route picker's time bubbles (SPEC 4.8, Time bubbles) so that each is whole on the
 * screen, clear of [blocked] (the trip's two ends), off the other routes' lines where a corner
 * allows it, and none covers another.
 *
 * Each bubble keeps the point and corner it asks for when they fit. If not it tries its other
 * corners, then the next points along its route toward the middle of [visible]. The picked route's
 * bubble ([picked]) is placed first, so the others give way to it. A last pass keeps [gap] between
 * any two: the others move first, the picked one last. When nothing fits, the best place found is
 * taken: the fewest bubbles in the way, then the most of it on the screen.
 *
 * With [apart] over 0 a route that somewhere runs at least that far from every other one gets its
 * bubble there ([ownPlace]). The point and corner it asks for count for a route without such a place. Pure.
 */
internal fun fitRouteBubbles(asks: List<BubbleAsk>, visible: PxBox, blocked: List<PxBox>, picked: Int, gap: Float, apart: Float = 0f): List<BubbleFit> {
    val own = asks.indices.map { if (apart > 0f) ownStretch(asks.map(BubbleAsk::line), it, apart) else null }
    val fits = arrayOfNulls<BubbleFit>(asks.size)
    val boxes = arrayOfNulls<PxBox>(asks.size)
    fun boxOf(a: BubbleAsk, f: BubbleFit) = f.corner.box(a.line[f.at], a.w, a.h)
    val order = asks.indices.sortedBy { if (it == picked) 0 else 1 }
    val mid = Px((visible.left + visible.right) / 2f, (visible.top + visible.bottom) / 2f)
    for (i in order) {
        val a = asks[i]
        if (a.line.isEmpty()) continue
        val mine = own[i]?.let { ownPlace(asks, i, it, visible, boxes.filterNotNull() + blocked, gap) }
        if (mine != null) {
            fits[i] = mine
            boxes[i] = boxOf(a, mine)
            continue
        }
        val start = a.at.coerceIn(a.line.indices)
        val step = towardMiddle(a.line, start, mid)
        // The picked bubble keeps its half: over the line's point, as a pin stands.
        val corners = if (i == picked) listOf(a.corner, a.corner.mirrored())
        else listOf(a.corner, a.corner.mirrored(), a.corner.flipped(), a.corner.flipped().mirrored())
        var best = BubbleFit(start, a.corner)
        var bestSeen = -1f
        var bestClear = false
        var k = start
        search@ while (k in a.line.indices) {
            for (corner in corners) {
                val fit = BubbleFit(k, corner)
                val box = boxOf(a, fit)
                val seen = box.inside(visible)
                val clear = boxes.none { it != null && it.near(box, 0f) } && blocked.none { it.near(box, 0f) } &&
                    (i == picked || asks.indices.none { j -> j != i && asks[j].line.any(box::covers) })
                if (seen > bestSeen + EPS || (seen >= bestSeen - EPS && clear && !bestClear)) {
                    best = fit
                    bestSeen = seen
                    bestClear = clear
                }
                if (clear && seen >= 1f - EPS) break@search
            }
            if (step == 0) break
            k += step
        }
        fits[i] = best
        boxes[i] = boxOf(a, best)
    }
    for (i in order.reversed()) {
        val a = asks[i]
        val now = fits[i] ?: continue
        val rest = boxes.filterIndexed { j, _ -> j != i }.filterNotNull() + blocked
        fun hits(b: PxBox) = rest.count { it.near(b, gap) }
        var best = now
        var bestHits = hits(boxes[i]!!)
        if (bestHits == 0) continue
        var bestOver = rest.sumOf { it.overlap(boxes[i]!!).toDouble() }
        var bestSeen = boxes[i]!!.inside(visible)
        move@ for (k in (own[i]?.at ?: a.line.indices.toList()).sortedBy { abs(it - now.at) }) {
            for (corner in listOf(now.corner, now.corner.mirrored())) {
                val fit = BubbleFit(k, corner)
                val box = boxOf(a, fit)
                val seen = box.inside(visible)
                val h = hits(box)
                val over = rest.sumOf { it.overlap(box).toDouble() }
                val done = h == 0 && seen >= 1f - EPS
                if (done || h < bestHits || (h == bestHits && (over < bestOver - EPS || (over <= bestOver + EPS && seen > bestSeen + EPS)))) {
                    best = fit
                    bestHits = h
                    bestOver = over
                    bestSeen = seen
                }
                if (done) break@move
            }
        }
        fits[i] = best
        boxes[i] = boxOf(a, best)
    }
    return asks.indices.map { fits[it] ?: BubbleFit(0, asks[it].corner) }
}

/** The way along [line] from [at] that comes nearer [mid]: 1, -1, or 0 for a single point. */
private fun towardMiddle(line: List<Px>, at: Int, mid: Px): Int {
    fun far(k: Int): Float { val dx = line[k].x - mid.x; val dy = line[k].y - mid.y; return dx * dx + dy * dy }
    return when {
        line.size < 2 -> 0
        at == 0 -> 1
        at == line.lastIndex -> -1
        else -> if (far(at + 1) <= far(at - 1)) 1 else -1
    }
}

/**
 * Where a route runs by itself: [at], its points at least so far from every other route, those nearest the middle of the
 * longest such stretch first; [near], the closest point of another route to each of its points; [core], the points within a
 * quarter of that stretch from its middle.
 */
private class OwnStretch(val at: List<Int>, val near: List<Px>, val core: Set<Int>)

private fun ownStretch(lines: List<List<Px>>, i: Int, apart: Float): OwnStretch? {
    val pts = lines[i]
    val others = lines.filterIndexed { j, o -> j != i && o.isNotEmpty() }
    if (others.isEmpty() || pts.isEmpty()) return null
    val near = pts.map { p -> others.map { nearestOn(it, p) }.minBy { gapOf(it, p) } }
    val free = pts.indices.filter { k -> gapOf(near[k], pts[k]) >= apart }
    if (free.isEmpty()) return null
    val along = FloatArray(pts.size)
    for (k in 1 until pts.size) along[k] = along[k - 1] + gapOf(pts[k], pts[k - 1])
    var from = free[0]
    var bestFrom = from
    var bestTo = from
    for ((n, k) in free.withIndex()) {
        if (n > 0 && free[n - 1] != k - 1) from = k
        if (along[k] - along[from] > along[bestTo] - along[bestFrom]) { bestFrom = from; bestTo = k }
    }
    val middle = (along[bestFrom] + along[bestTo]) / 2
    val reach = (along[bestTo] - along[bestFrom]) / 4
    return OwnStretch(free.sortedBy { abs(along[it] - middle) }, near, free.filterTo(HashSet()) { abs(along[it] - middle) <= reach })
}

/**
 * The bubble's place on its route's own stretch, near the middle, with its body turned away from the nearest other route, to
 * the side and up or down. At the screen's edge left and right give way first. A line under the body is avoided where that is
 * possible near the middle, but covering one is better than leaving it. Null when no point has room.
 */
private fun ownPlace(asks: List<BubbleAsk>, i: Int, s: OwnStretch, visible: PxBox, taken: List<PxBox>, gap: Float): BubbleFit? {
    val a = asks[i]
    for (pass in 0..3) for (k in s.at) {
        if (pass < 2 && k !in s.core) continue
        val p = a.line[k]
        val o = s.near[k]
        val want = TailCorner.entries.first { it.left == (o.x <= p.x) && it.top == (o.y - p.y <= 0.15f * gapOf(o, p)) }
        for (corner in if (pass < 2) listOf(want, want.mirrored()) else listOf(want, want.mirrored(), want.flipped(), want.flipped().mirrored())) {
            val r = corner.box(p, a.w, a.h)
            if (r.inside(visible) < 1f - EPS || taken.any { it.near(r, gap) }) continue
            val body = PxBox(r.left + 1, r.top + 1, r.right - 1, r.bottom - 1) // a line along its edge is beside it
            if (lengthInside(a.line, body) > a.h * 0.4f) continue // its own line leaves by the tail
            if (pass % 2 == 1 || asks.indices.none { it != i && lengthInside(asks[it].line, body) > 0f }) return BubbleFit(k, corner)
        }
    }
    return null
}

private fun gapOf(a: Px, b: Px): Float = kotlin.math.hypot(a.x - b.x, a.y - b.y)

/** The point of the line [pts] nearest to [p]. */
private fun nearestOn(pts: List<Px>, p: Px): Px {
    var best = pts[0]
    for (i in 1 until pts.size) {
        val a = pts[i - 1]
        val dx = pts[i].x - a.x
        val dy = pts[i].y - a.y
        val l = dx * dx + dy * dy
        val t = if (l <= 0f) 0f else (((p.x - a.x) * dx + (p.y - a.y) * dy) / l).coerceIn(0f, 1f)
        val at = Px(a.x + t * dx, a.y + t * dy)
        if (gapOf(at, p) < gapOf(best, p)) best = at
    }
    return best
}

/** How much of the line [pts] runs inside [r], px. */
internal fun lengthInside(pts: List<Px>, r: PxBox): Float {
    var sum = 0f
    for (i in 1 until pts.size) {
        val a = pts[i - 1]
        val dx = pts[i].x - a.x
        val dy = pts[i].y - a.y
        var t0 = 0f
        var t1 = 1f
        fun cut(p: Float, q: Float) { // p * t <= q
            when {
                p == 0f -> if (q < 0f) t1 = -1f
                p < 0f -> t0 = maxOf(t0, q / p)
                else -> t1 = minOf(t1, q / p)
            }
        }
        cut(-dx, a.x - r.left); cut(dx, r.right - a.x); cut(-dy, a.y - r.top); cut(dy, r.bottom - a.y)
        if (t1 > t0) sum += (t1 - t0) * kotlin.math.hypot(dx, dy)
    }
    return sum
}

private const val EPS = 1e-6f

/** Whether [line] has a stretch at least [apart] px from every one of [others]. */
internal fun runsApart(line: List<Px>, others: List<List<Px>>, apart: Float): Boolean = ownStretch(listOf(line) + others, 0, apart) != null
