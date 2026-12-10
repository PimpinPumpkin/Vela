package app.vela.core.nav

import app.vela.core.model.TrafficSpan

/**
 * Keeps the congestion near the car steady from one recheck to the next (SPEC 4.6, Rechecks and
 * faster routes). Google's spans for one jam come and go between answers a minute apart;
 * replaced whole, they would change the line's color under the car at every recheck. From the
 * car to the end of the near window ([NEAR_M], dial `trafficHoldM`):
 *
 * - a stretch reported worse than shown, or reported where nothing was, shows at once;
 * - a stretch still reported, at a lower level than shown, drops one level per recheck;
 * - a stretch shown and not reported stays at its level until [MISSES] rechecks in a row leave
 *   it out, then clears;
 * - while the car crawls, a miss from the car to [CRAWL_M] ahead does not count.
 *
 * Past the window a recheck's spans replace the route's whole ([NavSession.liveSpans]). The only
 * memory is the misses, kept per line (by identity): another line starts it over.
 */
class TrafficHold {
    /** A stretch of the line, in meters along it, shown congested and left out by the last
     *  [count] rechecks in a row. */
    data class Miss(val startM: Double, val endM: Double, val count: Int)

    /** The near window after one recheck: the [spans] to show in it and the [misses] to carry
     *  to the next. [held] counts the stretches with a part kept that the recheck left out,
     *  [eased] those kept a level over what it reported (and none left out). */
    data class Step(val spans: List<TrafficSpan>, val misses: List<Miss>, val held: Int, val eased: Int)

    private var line: Any? = null
    private var misses: List<Miss> = emptyList()

    /**
     * One recheck on [line] (the route's polyline, compared by identity): [shown] are the route's
     * spans and [fresh] the recheck's, both on that line, and the window runs from [fromM] (the
     * car) to [toM]. A miss before [slowToM] does not count. Returns what to show in the window.
     */
    @Synchronized
    fun step(line: Any, shown: List<TrafficSpan>, fresh: List<TrafficSpan>, fromM: Double, toM: Double, slowToM: Double = fromM): Step {
        if (line !== this.line) {
            this.line = line
            misses = emptyList()
        }
        return merge(shown, fresh, misses, fromM, toM, slowToM).also { misses = it.misses }
    }

    /** Forget the misses: a new drive. */
    @Synchronized
    fun reset() {
        line = null
        misses = emptyList()
    }

    companion object {
        /** How far ahead of the car the hold applies. The drive camera at 30 m/s frames about
         *  1,000 m ahead of the arrow, and a car crawling (under [NavSession.CRAWL_FRACTION] of a
         *  30 m/s road's pace) covers at most about 470 m between two crawl rechecks (45 s), so a
         *  stretch held at the far edge of the view is still in the window at the next recheck. */
        const val NEAR_M = 1_500.0

        /** Rechecks in a row that must leave a shown stretch out before it clears. */
        const val MISSES = 2

        /** How far ahead of a crawling car its crawl keeps a shown stretch from counting a miss:
         *  under what it can cover before the next crawl recheck, so only road it is about to be on. */
        const val CRAWL_M = 300.0

        private enum class Kind { NONE, HELD, EASED }

        private class Piece(val from: Double, val to: Double, val level: Int, val kind: Kind, val miss: Int)

        /** The highest level among [spans] at [m], 0 where none covers it. */
        private fun levelAt(spans: List<TrafficSpan>, m: Double): Int {
            var best = 0
            for (s in spans) if (m >= s.startMeters && m < s.startMeters + s.lengthMeters && s.level > best) best = s.level
            return best
        }

        /**
         * The rules of [TrafficHold] for one recheck, with no memory of its own: the window from
         * [fromM] to [toM] is cut at every span and miss edge, and each piece takes the rule for
         * its shown level, its fresh level and its miss count. Misses past [toM] are kept as they
         * were (the recheck said nothing there); those behind [fromM] go.
         */
        fun merge(
            shown: List<TrafficSpan>,
            fresh: List<TrafficSpan>,
            misses: List<Miss>,
            fromM: Double,
            toM: Double,
            slowToM: Double = fromM,
            maxMisses: Int = MISSES,
        ): Step {
            val beyond = misses.mapNotNull { m ->
                val s = maxOf(m.startM, toM)
                if (m.endM - s < 1.0) null else m.copy(startM = s)
            }
            if (toM <= fromM) return Step(emptyList(), beyond, 0, 0)
            val cuts = sortedSetOf(fromM, toM)
            fun cut(m: Double) {
                if (m > fromM && m < toM) cuts += m
            }
            for (s in shown) { cut(s.startMeters); cut(s.startMeters + s.lengthMeters) }
            for (s in fresh) { cut(s.startMeters); cut(s.startMeters + s.lengthMeters) }
            for (m in misses) { cut(m.startM); cut(m.endM) }
            cut(slowToM)
            val edges = cuts.toList()
            val pieces = ArrayList<Piece>(edges.size)
            for (k in 0 until edges.size - 1) {
                val a = edges[k]
                val b = edges[k + 1]
                val mid = (a + b) / 2
                val s = levelAt(shown, mid)
                val f = levelAt(fresh, mid)
                val miss = misses.firstOrNull { mid >= it.startM && mid < it.endM }?.count ?: 0
                pieces += when {
                    // Reported as bad or worse, or newly: at once.
                    f >= s -> Piece(a, b, f, Kind.NONE, 0)
                    // Reported lower: one level down.
                    f > 0 -> maxOf(f, s - 1).let { Piece(a, b, it, if (it > f) Kind.EASED else Kind.NONE, 0) }
                    // Left out under a crawling car: kept, the miss not counted.
                    mid < slowToM -> Piece(a, b, s, Kind.HELD, miss)
                    // Left out once too often: clear.
                    miss + 1 >= maxMisses -> Piece(a, b, 0, Kind.NONE, 0)
                    else -> Piece(a, b, s, Kind.HELD, miss + 1)
                }
            }
            val spans = ArrayList<TrafficSpan>()
            var held = 0
            var eased = 0
            var k = 0
            while (k < pieces.size) {
                val p = pieces[k]
                if (p.level <= 0) { k++; continue }
                var end = p.to
                var anyHeld = p.kind == Kind.HELD
                var anyEased = p.kind == Kind.EASED
                var j = k + 1
                while (j < pieces.size && pieces[j].level == p.level && pieces[j].from == end) {
                    end = pieces[j].to
                    anyHeld = anyHeld || pieces[j].kind == Kind.HELD
                    anyEased = anyEased || pieces[j].kind == Kind.EASED
                    j++
                }
                if (end - p.from >= 1.0) {
                    spans += TrafficSpan(p.level, p.from, end - p.from)
                    if (anyHeld) held++ else if (anyEased) eased++
                }
                k = j
            }
            val left = ArrayList<Miss>()
            for (p in pieces) {
                if (p.miss <= 0) continue
                val last = left.lastOrNull()
                if (last != null && last.count == p.miss && last.endM == p.from) left[left.size - 1] = last.copy(endM = p.to)
                else left += Miss(p.from, p.to, p.miss)
            }
            return Step(spans, left + beyond, held, eased)
        }
    }
}
