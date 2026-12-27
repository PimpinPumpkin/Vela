package app.vela.ui.place

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * One printed line of a name: [row] holds it, [print] is the reader's whole line, leader dots included. [head] takes no price from a
 * column: a heading ("Dessert :"), or a line with its price already in it.
 */
internal class MenuName(val row: Int, val box: MenuBox, val print: MenuBox, val head: Boolean)

/**
 * Pairs a column of prices with the names left of it as two lists read top to bottom, without crossings. What tells the right pairing from
 * one slipped by a row is not the distance between the two but how evenly the drop from name to price changes down the column: a folded or
 * bent page moves it slowly, where the slope of a name says nothing about its price past the fold. A wrong price is worse than none, so
 * a price that a nearly as even pairing would give elsewhere gets no name.
 */
internal object PhotoMenuColumns {
    /** How much worse the best other place for a price has to be before the pairing is believed. */
    private const val CLEAR = 0.6f

    /**
     * How far off a name's own slope, in price heights, its price may lie and still be considered. Past a fold the slope says little: a
     * photographed page had right pairs about 2.5 off, and a tighter limit left only the pairing slipped by a row. Evenness decides.
     */
    private const val OFF = 3.5f

    /** The price stands in a list that writes each price under its name, not beside it. */
    const val UNDER = -2

    /** The prices that stand under one another, top to bottom; a price by itself is a column of one. */
    fun columns(prices: List<MenuBox>): List<List<Int>> =
        if (prices.isEmpty()) emptyList() else chains(FloatArray(prices.size) { prices[it].cx }, FloatArray(prices.size) { prices[it].cy }, median(prices.map { it.h }), 6f, 0.35f)

    /** For each of [prices] the index in [names] of its line, -1 where there is none or it is not clear which, or [UNDER]. [dots]: leader dots read apart. */
    fun match(names: List<MenuName>, prices: List<MenuBox>, dots: List<MenuBox>, slopes: MenuSlopes): IntArray {
        val out = IntArray(prices.size) { -1 }
        if (names.isEmpty() || prices.isEmpty()) return out
        val h = median(prices.map { it.h })
        val x0 = FloatArray(names.size); val y0 = FloatArray(names.size); val x1 = FloatArray(names.size)
        names.forEachIndexed { i, n ->
            val r = Math.toRadians(n.box.turn.toDouble()); val dx = (n.box.w / 2 * cos(r)).toFloat()
            x0[i] = n.box.cx - dx; x1[i] = n.box.cx + dx; y0[i] = n.box.cy - (n.box.w / 2 * sin(r)).toFloat()
        }
        fun left(j: Int) = prices[j].cx - prices[j].w / 2
        fun reaches(i: Int, j: Int) = x1[i] < left(j) + 0.5f * h
        val margins = chains(FloatArray(names.size) { x0[it] }, y0, h, 8f, 0.25f).filter { it.size > 1 }
        // Leader dots from a name up to a price settle it, followed along their own slope.
        fun follows(end: MenuBox, next: MenuBox, off: Float): Boolean {
            val r = Math.toRadians(end.turn.toDouble()); val c = cos(r).toFloat(); val s = sin(r).toFloat()
            val dx = next.cx - end.cx; val dy = next.cy - end.cy; val along = dx * c + dy * s
            return along > 0 && abs(dy * c - dx * s) < off * h && along - (end.w + next.w) / 2 < 1.5f * h
        }
        val led = IntArray(prices.size) { -1 }
        for ((i, n) in names.withIndex()) {
            var end = n.print
            while (true) end = dots.firstOrNull { it.cx > end.cx && follows(end, it, 0.6f) } ?: break
            if (end === n.print && end.w <= n.box.w + h) continue // no dots read
            prices.indices.firstOrNull { follows(end, prices[it], 0.35f) }?.let { led[it] = i }
        }
        for (column in columns(prices)) {
            if (column.size < 2) continue
            val stacked = column.count { j -> names.indices.any { i -> prices[j].cy - y0[i] in 0.5f * h..1.8f * h && (abs(x0[i] - left(j)) < 0.7f * h || abs((x0[i] + x1[i]) / 2 - prices[j].cx) < 0.7f * h) } }
            if (stacked * 2 > column.size) { column.forEach { out[it] = UNDER }; continue }
            // The names of this column start in one line down the page, the nearest such line left of the prices.
            val votes = column.mapNotNull { j ->
                margins.mapNotNull { m -> m.filter { reaches(it, j) && abs(y0[it] - prices[j].cy) < 1.5f * h }.maxOfOrNull { x0[it] }?.let { m to it } }.maxByOrNull { it.second }?.first
            }.groupingBy { it }.eachCount().filter { it.value > 1 }.keys
            val top = prices[column.first()].cy - 3 * h; val bottom = prices[column.last()].cy + 3 * h
            val near = (if (votes.isEmpty()) names.indices.toList() else votes.flatten())
                .filter { i -> !names[i].head && y0[i] in top..bottom && column.any { reaches(i, it) } }
            if (near.isEmpty()) continue
            val body = median(near.map { names[it].box.h })
            val ids = near.filter { names[it].box.h <= 1.3f * body }.sortedBy { y0[it] } // larger type is a heading
            val n = ids.size; val m = column.size
            val pitch = FloatArray(n) { a -> min(if (a > 0) y0[ids[a]] - y0[ids[a - 1]] else 3 * h, if (a < n - 1) y0[ids[a + 1]] - y0[ids[a]] else 3 * h).coerceIn(0.45f * h, 3 * h) }
            fun off(a: Int, b: Int) = abs(slopes.from(names[ids[a]].box, prices[column[b]]).second)
            fun may(a: Int, b: Int) = reaches(ids[a], column[b]) && off(a, b) < OFF * h && led[column[b]].let { it < 0 || it == ids[a] }
            val aside = Array(n) { a -> FloatArray(m) { b -> 0.01f * min(off(a, b) / h, 3f) } } // of two even pairings the level one first
            fun solve(allowed: (Int, Int) -> Boolean) = align(n, m, { a, b -> prices[column[b]].cy - y0[ids[a]] }, { y0[ids[it]] }, pitch, { a, b -> aside[a][b] }, allowed)
            val best = solve(::may)
            fun level(w: Way) = (0 until m).all { w.of[it] < 0 || off(w.of[it], it) <= 0.35f * h }
            for (b in 0 until m) {
                val a = best.of[b]
                if (a < 0) continue
                val other = solve { i, j -> may(i, j) && !(j == b && names[ids[i]].row == names[ids[a]].row) }
                // Two pairings about as even: only one that lies level all the way down, as on a flat page, is believed.
                val pick = when {
                    other.cost >= best.cost + CLEAR -> a
                    level(best) && !level(other) -> a
                    level(other) && !level(best) -> other.of[b]
                    else -> -1
                }
                if (pick >= 0) out[column[b]] = ids[pick]
            }
        }
        return out
    }

    /** Runs down the page of things that start at about the same [x]: a column, which may slant and drift. */
    private fun chains(x: FloatArray, y: FloatArray, h: Float, down: Float, slant: Float): List<List<Int>> {
        val out = ArrayList<ArrayList<Int>>()
        for (i in x.indices.sortedBy { y[it] }) {
            val c = out.filter { val l = it.last(); val dy = y[i] - y[l]; dy > 0.4f * h && dy < down * h && abs(x[i] - x[l]) < 0.8f * h + slant * min(dy, 6 * h) }
                .minByOrNull { abs(x[i] - x[it.last()]) }
            if (c != null) c += i else out += arrayListOf(i)
        }
        return out
    }

    /** A pairing: [of] each price its name, or -1. */
    private class Way(val cost: Float, val of: IntArray)

    /**
     * The most even pairing of [n] names with [m] prices in their order: a name or a price left out costs 1, a change of the [drop] from one
     * pair to the next costs its square in half line spacings, and more than half a spacing is no pairing. [extra] only breaks ties.
     */
    private fun align(n: Int, m: Int, drop: (Int, Int) -> Float, y: (Int) -> Float, pitch: FloatArray, extra: (Int, Int) -> Float, allowed: (Int, Int) -> Boolean): Way {
        val cost = FloatArray(n * m) { Float.MAX_VALUE }; val from = IntArray(n * m) { -1 }
        var end = (n + m).toFloat(); var last = -1
        for (i in 0 until n) for (j in 0 until m) {
            if (!allowed(i, j)) continue
            var c = (i + j).toFloat(); var f = -1
            for (a in max(0, i - 24) until i) for (b in max(0, j - 8) until j) {
                val k = a * m + b
                if (cost[k] >= c) continue
                val p = min(pitch[a], pitch[i])
                val jump = max(0f, abs(drop(i, j) - drop(a, b)) - 0.08f * (y(i) - y(a))) // a long gap may drift more
                if (jump > 0.5f * p) continue
                val e = jump / (0.5f * p); val t = cost[k] + e * e + (i - a - 1) + (j - b - 1)
                if (t < c) { c = t; f = k }
            }
            c += extra(i, j)
            cost[i * m + j] = c; from[i * m + j] = f
            val whole = c + (n - 1 - i) + (m - 1 - j)
            if (whole < end) { end = whole; last = i * m + j }
        }
        val of = IntArray(m) { -1 }
        while (last >= 0) { of[last % m] = last / m; last = from[last] }
        return Way(end, of)
    }

    private fun median(v: List<Float>) = v.sorted()[v.size / 2]
}
