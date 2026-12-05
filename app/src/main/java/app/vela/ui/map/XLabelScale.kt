package app.vela.ui.map

/**
 * The scale of the cross-street bubbles' distances from the route (their offset up the street, the
 * clearance, its floor and the furniture gap), picked from the drive camera's zoom. The meters fit
 * the screen at town speed, about zoom 17.5. Zoomed in, a bubble at fixed meters sits further out
 * on the screen, and the zoom-in before a turn or at a stop pushed it off the sides.
 *
 * The scale moves between [LEVELS], one for each zoom in [ZOOMS], and never with the zoom itself:
 * each new scale places every bubble again, and MapLibre fades a moved symbol in as a new one. The
 * level changes only after the zoom has stayed [MARGIN] past the midpoint to another level for
 * [SETTLE_MS], so the zoom's ride with speed between levels moves nothing. It then takes the level
 * nearest the zoom, which can skip one: braking to a stop goes from 1 to 0.5 in one move.
 *
 * One drive's label loop owns an instance and feeds it the camera's zoom every 500 ms.
 */
internal class XLabelScale {
    private var index = -1
    private var awaySince = NOT_AWAY

    /** The scale in force. The first call takes the level nearest [zoom] at once. */
    fun current(zoom: Double): Double {
        if (index < 0) index = nearest(zoom)
        return LEVELS[index]
    }

    /** The scale once the camera is at [zoom] at [nowMs] (a monotonic clock). */
    fun update(zoom: Double, nowMs: Long): Double {
        if (index < 0) return current(zoom)
        if (!leaves(zoom, index)) {
            awaySince = NOT_AWAY
        } else {
            if (awaySince == NOT_AWAY) awaySince = nowMs
            if (nowMs - awaySince >= SETTLE_MS) {
                index = nearest(zoom)
                awaySince = NOT_AWAY
            }
        }
        return LEVELS[index]
    }

    companion object {
        /** The scales: 2^(17.5 - zoom) at each of [ZOOMS], rounded. */
        val LEVELS = doubleArrayOf(1.0, 0.7, 0.5)
        val ZOOMS = doubleArrayOf(17.5, 18.0, 18.5)
        const val MARGIN = 0.15
        const val SETTLE_MS = 1_500L
        private const val NOT_AWAY = Long.MIN_VALUE

        /** The level nearest [zoom]: the midpoints between [ZOOMS] split them. */
        fun nearest(zoom: Double): Int {
            var i = 0
            while (i + 1 < ZOOMS.size && zoom >= mid(i)) i++
            return i
        }

        /** Whether [zoom] is [MARGIN] or more past a midpoint out of [level]. Then [nearest] is
         *  another level. */
        fun leaves(zoom: Double, level: Int): Boolean =
            (level + 1 < ZOOMS.size && zoom >= mid(level) + MARGIN) || (level > 0 && zoom <= mid(level - 1) - MARGIN)

        private fun mid(i: Int) = (ZOOMS[i] + ZOOMS[i + 1]) / 2
    }
}
