package app.vela.core.gtiles

/**
 * The street names of a tile as Google writes them ("N 44th St", "Rue Réaumur"), SPEC 6.5: each runs along the short path Google gives it, whose middle is
 * where the name stands. A record within [REPEAT_DP] of one of the same name taken before it is left out, so a street is not named at every block.
 */
object GStreetNames {
    /** The coarsest tiles whose street names are taken. */
    const val TILES = 13
    /** The kind of a name in [GAreaJson]'s features; [CLASS] is its size of letters, `n` the words. */
    const val KIND = "STREET"
    const val CLASS = "s"

    /** Letter styles of a name along a path that is no street's: rail lines, ferry routes, water. */
    private val NOT_STREETS = setOf(19451, 19513, 19208, 19550, 19551, 19552, 19569, 19571)
    /** The letter styles of main roads and of alleys, passages and lanes without traffic; every other style is a plain street's. */
    private val MAIN_NAMES = setOf(4476, 7615, 17808, 24016)
    private val SMALL_NAMES = setOf(1953, 2789, 2850, 19456, 19462, 19487, 28112)
    /** Room a letter takes along its street, dp, with a little to spare, and the two ends'. */
    private const val LETTER_DP = 9.0
    private const val ENDS_DP = 8.0
    /** One name is not written again within this far of itself, in a tile (dp at the tile's own zoom). The tile's records are places it may stand, more than
     *  Google writes: on 20 stills beside theirs Google's never stood under 90 dp apart, mostly 150 to 370. */
    private const val REPEAT_DP = 200.0

    class Name(val words: String, /** "primary", "minor" or "service". */ val cls: String, val path: IntArray)

    fun of(t: GTile): List<Name> {
        if (t.z < TILES) return emptyList()
        val said = HashMap<String, ArrayList<IntArray>>()
        val apart = REPEAT_DP * t.extent / 256
        val out = ArrayList<Name>()
        for (n in t.names) {
            val main = n.main.singleOrNull() ?: continue
            val path = n.path ?: continue
            if (n.type.isNotEmpty() || n.second.isNotEmpty() || main.text.isBlank() || main.style in NOT_STREETS) continue
            val at = middle(path)
            val before = said.getOrPut(main.text) { ArrayList() }
            if (before.any { kotlin.math.hypot((it[0] - at[0]).toDouble(), (it[1] - at[1]).toDouble()) < apart }) continue
            before += at
            val cls = when (main.style) { in MAIN_NAMES -> "primary"; in SMALL_NAMES -> "service"; else -> "minor" }
            // A tile is 256 dp wide at its own zoom. The map places a name only on a line that holds all of it, and Google's paths are barely as long.
            out += Name(main.text, cls, stretch(path, (main.text.length * LETTER_DP + ENDS_DP) * t.extent / 256))
        }
        return out
    }

    /** [p] run on straight at both ends by the same length until it is [least] units long, so its middle stays where it was. */
    internal fun stretch(p: IntArray, least: Double): IntArray {
        val n = p.size / 2
        val long = (0 until n - 1).sumOf { kotlin.math.hypot((p[2 * it + 2] - p[2 * it]).toDouble(), (p[2 * it + 3] - p[2 * it + 1]).toDouble()) }
        if (long >= least || long == 0.0) return p
        val by = (least - long) / 2
        val out = p.copyOf()
        /** Moves the end at point [end] outward, away from the nearest other point of the path ([step] leads inward). */
        fun run(end: Int, step: Int) {
            var i = end + step
            while (p[2 * i] == p[2 * end] && p[2 * i + 1] == p[2 * end + 1]) i += step
            val dx = (p[2 * end] - p[2 * i]).toDouble(); val dy = (p[2 * end + 1] - p[2 * i + 1]).toDouble()
            val f = by / kotlin.math.hypot(dx, dy)
            out[2 * end] = Math.round(p[2 * end] + f * dx).toInt(); out[2 * end + 1] = Math.round(p[2 * end + 1] + f * dy).toInt()
        }
        run(0, 1); run(n - 1, -1)
        return out
    }

    /** The middle of a path, x and y. */
    internal fun middle(p: IntArray): IntArray {
        fun long(i: Int) = kotlin.math.hypot((p[2 * i + 2] - p[2 * i]).toDouble(), (p[2 * i + 3] - p[2 * i + 1]).toDouble())
        val n = p.size / 2 - 1
        var left = (0 until n).sumOf(::long) / 2
        var i = 0
        while (i < n - 1 && left > long(i)) left -= long(i++)
        val f = if (long(i) == 0.0) 0.0 else left / long(i)
        val dx = p[2 * i + 2] - p[2 * i]; val dy = p[2 * i + 3] - p[2 * i + 1]
        return intArrayOf(Math.round(p[2 * i] + f * dx).toInt(), Math.round(p[2 * i + 1] + f * dy).toInt())
    }
}
