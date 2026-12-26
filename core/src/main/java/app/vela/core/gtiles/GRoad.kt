package app.vela.core.gtiles

/**
 * A road as Google's tiles of zoom 14 to 16 carry it, a line with a class (from 17 a street is an area, which this does not read). [fill]: how wide its surface is drawn, [edge]: how much the
 * outline adds on both sides together, in eighths of a dp at Google's zoom 14, 15, 16 and 17, out of its own style table (Dec 25 2026). The least first: that is the order they are painted in.
 * [farFill], [farEdge]: the same at its zoom 5 to 13, where only the larger roads are in the tiles; 0: not drawn.
 */
enum class GRoad(val fill: IntArray, val edge: IntArray, val farFill: IntArray = intArrayOf(0, 0, 0, 0, 0, 0, 0, 6, 6), val farEdge: IntArray = IntArray(9)) {
    /** A service road, a driveway, a gated street; its outline is hardly seen. */
    PRIVATE(intArrayOf(3, 8, 16, 48), intArrayOf(4, 4, 4, 4)),
    LOCAL(intArrayOf(6, 8, 16, 48), intArrayOf(0, 0, 0, 0)),
    /** A small street in Japan, with an outline: 786 lines there at zoom 15, not one in Milan, Paris, London or Rome (Dec 25 2026). It was taken for a one-way street. */
    LOCAL_JAPAN(intArrayOf(8, 8, 16, 48), intArrayOf(0, 4, 4, 4)),
    LESSER(intArrayOf(8, 12, 24, 64), intArrayOf(0, 8, 8, 8)),
    /** A main road that is a veil of a line further out. */
    MAIN_FAINT(intArrayOf(12, 24, 40, 120), intArrayOf(4, 11, 11, 11), intArrayOf(0, 0, 0, 0, 4, 8, 8, 10, 10), intArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 8)),
    MAIN(intArrayOf(12, 24, 40, 120), intArrayOf(4, 11, 11, 11), intArrayOf(0, 0, 0, 0, 0, 6, 8, 8, 10), intArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 4)),
    MAJOR(intArrayOf(24, 40, 80, 144), intArrayOf(8, 16, 16, 16), intArrayOf(0, 0, 0, 6, 6, 6, 8, 16, 16), intArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 4)),
    /** A major road with an outline from zoom 12. */
    MAJOR_EDGED(intArrayOf(24, 40, 80, 144), intArrayOf(8, 16, 16, 16), intArrayOf(0, 0, 0, 4, 4, 6, 9, 12, 19), intArrayOf(0, 0, 0, 0, 0, 0, 0, 5, 6)),
    TUNNEL(intArrayOf(16, 28, 40, 80), intArrayOf(12, 16, 16, 16), intArrayOf(8, 8, 8, 8, 8, 8, 8, 8, 12), IntArray(9) { 12 }),
    /** A highway of the third rank, as wide as the others from zoom 15 only. */
    HIGHWAY_SLIM(intArrayOf(16, 32, 64, 104), intArrayOf(16, 20, 16, 16), intArrayOf(0, 4, 4, 6, 8, 8, 8, 11, 16), intArrayOf(0, 0, 0, 0, 4, 8, 8, 8, 16)),
    /** Of the second rank far out: by night a dark line there (England's A roads), like the others from zoom 10. */
    HIGHWAY_DIM(intArrayOf(20, 32, 64, 104), intArrayOf(16, 20, 16, 16), intArrayOf(6, 6, 8, 8, 8, 8, 16, 18, 20), intArrayOf(6, 4, 4, 4, 4, 8, 8, 8, 16)),
    HIGHWAY(intArrayOf(20, 32, 64, 104), intArrayOf(16, 20, 16, 16), intArrayOf(7, 7, 7, 8, 8, 12, 16, 18, 20), intArrayOf(4, 4, 4, 4, 4, 8, 8, 8, 16)),
    /** A city expressway on its own level (Tokyo's Shuto), in a blue of its own. */
    EXPRESS(intArrayOf(16, 32, 64, 104), intArrayOf(16, 20, 16, 16), intArrayOf(7, 7, 7, 8, 8, 12, 16, 18, 20), intArrayOf(4, 4, 4, 4, 4, 8, 8, 8, 16)),
    FREEWAY(intArrayOf(16, 28, 40, 80), intArrayOf(12, 16, 16, 16), intArrayOf(8, 8, 8, 8, 8, 8, 8, 8, 12), IntArray(9) { 12 });

    /** The name its shapes carry. */
    val key: String get() = PREFIX + name

    companion object {
        /** The tile zooms whose roads are lines; the ones under 14 hold the larger roads alone. */
        val TILES = 5..16
        /** What the name of every road class starts with. */
        const val PREFIX = "R_"

        /** The class of a line by its type chain; null: no road, or one that stays the map's own like the rails: for feet alone (957), or a thin cyan line of one width at every zoom (978, a ferry by its look). */
        fun of(type: IntArray): GRoad? {
            fun has(vararg t: Int) = t.any { it in type }
            return when {
                !has(908) || has(957, 978) -> null
                has(943) -> if (has(949, 950, 951)) FREEWAY else TUNNEL
                has(968) -> PRIVATE
                has(937) -> if (has(942)) EXPRESS else if (has(938)) HIGHWAY_SLIM else if (has(940)) HIGHWAY_DIM else HIGHWAY
                has(931) -> if (has(934)) MAJOR_EDGED else MAJOR
                has(924) -> if (has(928)) MAIN_FAINT else MAIN
                has(917) -> LESSER // Japan's type 918 looks like 919 on Google's screen, though its style table makes it half as wide
                has(913) -> LOCAL_JAPAN
                has(911) -> LOCAL
                else -> null
            }
        }

        /** The parts of the line [p] inside a tile [e] units wide: a tile's lines run a little past its border, where the neighbor's go on. */
        internal fun clip(p: IntArray, e: Int): List<IntArray> {
            if (p.all { it in 0..e }) return listOf(p)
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
}
