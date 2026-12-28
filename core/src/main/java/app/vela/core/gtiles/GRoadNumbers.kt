package app.vela.core.gtiles

/**
 * A road's number as a tile marks it: [ink] the letter style, which says the sign, [cls] the road as the basemap classes it, [from] Google's zoom the record
 * begins at (for a board: the map's), [rank] the kind of road Google's style groups it by; [x], [y] in the tile.
 */
class GBadge(val text: String, val ink: Int, val cls: String, val from: Float, val x: Int, val y: Int, val rank: Int = 0) {
    /** A board of an interchange or of a station's exit, not a road's number. */
    val board: Boolean get() = ink in GRoadNumbers.BOARD_INKS

    /**
     * The zoom of the MAP (Google's less one) from which its screen shows this number, by the road's rank. From 759 places a number may stand in nine cities
     * and regions at its zoom 8 to 12 and 300 closer in: of highways (18724, 4489) not one of 230 one zoom after its own, two thirds two after; of the smaller
     * roads (664, 3908) three quarters one after, and up to 13 half of them at their own.
     */
    val stands: Int get() {
        val own = Math.round(from)
        return when (rank) {
            18724, 4489 -> own + 1
            3908 -> if (own <= 13) own - 1 else own
            664 -> if (own <= 13 && kotlin.math.abs(from - own) < 0.02f) own - 1 else own
            else -> own
        }
    }
}

/**
 * The road numbers of a tile, SPEC 6.5. Google's tile gives each place a number may stand and the zoom it begins at; its screen shows one or two of a road
 * from a zoom that goes by the road's rank ([GBadge.stands]). Exit numbers of a freeway come the same way, and the boards of interchanges and station exits.
 */
object GRoadNumbers {
    /** The coarsest tiles whose road numbers are taken. */
    const val TILES = 8
    /** The kind of a number in [GAreaJson]'s features; `b` its picture, [FROM] ten times the map zoom it is shown from, [BOARD] on a board. */
    const val KIND = "BADGE"
    const val FROM = "r"
    const val BOARD = "s"

    /** Letter styles of the boards without a type: a city expressway's exit (Shibuya IC) and a station's (A3a), the second in two, mostly both at one place. */
    const val INTERCHANGE_INK = 797
    const val STATION_EXIT_INK = 676
    const val STATION_EXIT_INK_2 = 678
    internal val BOARD_INKS = setOf(INTERCHANGE_INK, STATION_EXIT_INK, STATION_EXIT_INK_2)
    /** Google's screen has no station exit at its zoom 16, though coarser tiles name one from there. */
    private const val EXITS_FROM = 15.95f
    private const val ROAD = 908
    /** One number is not written again within this far of itself, in a tile (dp at the tile's own zoom); further out Google puts two of a road closer. */
    private const val APART_DP = 150.0
    private const val FAR_APART_DP = 100.0
    private const val CLOSE = 17
    private const val TWIN_DP = 12.0

    /** A number to draw: [picture] its picture's name, [from] as [FROM]. */
    class Mark(val picture: String, val from: Int, val board: Boolean, val x: Int, val y: Int)

    /** The numbers of [t] to draw, the better known road first. [picture] names each one's sign; a number without one is left out. */
    fun of(t: GTile, picture: (GBadge) -> String?): List<Mark> {
        if (t.z < TILES) return emptyList()
        val said = HashMap<String, ArrayList<GBadge>>()
        val apart = (if (t.z < CLOSE) FAR_APART_DP else APART_DP) * t.extent / 256
        val twin = TWIN_DP * t.extent / 256
        val out = ArrayList<Mark>()
        for (b in badges(t).sortedBy { if (it.board) it.from else it.stands.toFloat() }) {
            if (!b.board && b.from > t.z) continue
            val before = said.getOrPut(b.text) { ArrayList() }
            if (before.any { kotlin.math.hypot((it.x - b.x).toDouble(), (it.y - b.y).toDouble()) < if (b.board) twin else apart }) continue
            val name = picture(b) ?: continue
            before += b
            // A board stands at its first zoom already.
            out += Mark(name, if (b.board) (b.from * 10).toInt() else b.stands * 10, b.board, b.x, b.y)
        }
        return out
    }

    /** Every road number and board that stands at a point inside [t]. */
    fun badges(t: GTile): List<GBadge> = t.names.mapNotNull { n ->
        val at = n.at ?: return@mapNotNull null
        val board = n.type.isEmpty() && n.main.any { it.style in BOARD_INKS && it.text.isNotBlank() }
        if (n.path != null || !board && ROAD !in n.type || at[0] !in 0 until t.extent || at[1] !in 0 until t.extent) return@mapNotNull null
        val text = (if (board) n.main.map { it.text.trim() }.filter { it.isNotEmpty() }.joinToString("\n") else n.main.joinToString("") { it.text }.trim())
            .ifEmpty { return@mapNotNull null }
        val zoom = 31f - n.style / 512f
        GBadge(
            text, if (board) n.main.first { it.style in BOARD_INKS }.style else n.main[0].style,
            when { 943 in n.type || 941 in n.type -> "motorway"; 937 in n.type -> "trunk"; 931 in n.type -> "primary"; 924 in n.type -> "secondary"; else -> "" },
            if (!board) zoom else boardFrom(zoom).let { if (n.main.any { m -> m.style == INTERCHANGE_INK }) it else maxOf(it, EXITS_FROM) },
            at[0], at[1], n.rank,
        ).takeIf { it.from in 2f..22f } // outside that the number is no zoom
    }

    /** A board's first map zoom out of its record's: the next whole zoom of Google's. Half of them carry 16384 more in that field, which reads as 32 zooms less. */
    private fun boardFrom(zoom: Float): Float = when {
        zoom in 2f..22f -> kotlin.math.ceil(zoom) - 1.05f
        zoom + 32 in 2f..22f -> kotlin.math.ceil(zoom + 33) - 1.05f
        else -> 16f
    }
}
