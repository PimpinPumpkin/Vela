package app.vela.ui.map

/** The frame of a planned trip in the route picker (SPEC 4.8c). */
internal object TripFrame {
    /** Free space on all four sides of the trip, dp. Small screens get less ([fitPadding]). */
    private const val MARGIN_DP = 20f
    /** The strip starts this far under the endpoints card. */
    private const val UNDER_CARD_DP = 8.5f

    fun marginPx(density: Float): Int = (MARGIN_DP * density).toInt()

    /** The destination pin above its tip, with 2 dp of air. */
    private const val PIN_UP_DP = 39f

    /**
     * More room under the card when the trip's end, at [endLat], is in the northern fifth of the trip: the box fitted is that of the
     * lines, and the pin stands above its tip, so on a short trip it went under the card.
     */
    fun pinRoomPx(endLat: Double, northLat: Double, southLat: Double, density: Float): Int =
        if (endLat < northLat - (northLat - southLat) * 0.2) 0 else ((PIN_UP_DP - MARGIN_DP) * density).toInt()
    fun topPx(cardBottomPx: Int, density: Float): Int = if (cardBottomPx > 0) cardBottomPx + (UNDER_CARD_DP * density).toInt() else 0
}

/**
 * When a planned trip is framed again as the sheet over it moves. A trip is framed for the sheet it opens with. The full sheet
 * and the way back from it leave the map alone. When the sheet goes down to its bar the trip grows by two fifths of the freed
 * height, and coming up again it shrinks so that both ends stay in view.
 */
internal class SheetFrame {
    private var key: Int? = null
    private var inset = 0
    private var firstMs = 0L

    /** The trip left the map: the next one is framed, also when it is the same trip over the same sheet. */
    fun forget() { key = null }

    /** The bottom inset to frame trip [k] for with [now] px of the map covered, or null to leave the map. */
    fun insetFor(k: Int, now: Int, mapHeight: Int, nowMs: Long): Int? {
        val was = inset
        if (k == key && (now == was || now >= mapHeight * FULL)) return null
        val same = k == key
        if (!same) firstMs = nowMs
        key = k
        inset = now
        // Less than a sixth is a row that came or went. Just after the trip opened it is the measured sheet in place of a guess.
        val toBar = same && was - now > mapHeight / 6 && nowMs - firstMs > SETTLING_MS
        return if (toBar) was - (was - now) * 2 / 5 else now
    }

    private companion object {
        /** From this share of the map on the sheet is its full one. */
        const val FULL = 0.7f
        const val SETTLING_MS = 1_000L
    }
}
