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
 * taken: the fewest bubbles in the way, then the most of it on the screen. Pure.
 */
internal fun fitRouteBubbles(asks: List<BubbleAsk>, visible: PxBox, blocked: List<PxBox>, picked: Int, gap: Float): List<BubbleFit> {
    val fits = arrayOfNulls<BubbleFit>(asks.size)
    val boxes = arrayOfNulls<PxBox>(asks.size)
    fun boxOf(a: BubbleAsk, f: BubbleFit) = f.corner.box(a.line[f.at], a.w, a.h)
    val order = asks.indices.sortedBy { if (it == picked) 0 else 1 }
    val mid = Px((visible.left + visible.right) / 2f, (visible.top + visible.bottom) / 2f)
    for (i in order) {
        val a = asks[i]
        if (a.line.isEmpty()) continue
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
        move@ for (k in a.line.indices.sortedBy { abs(it - now.at) }) {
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

private const val EPS = 1e-6f
