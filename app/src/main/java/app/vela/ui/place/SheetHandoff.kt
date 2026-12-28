package app.vela.ui.place

import android.os.SystemClock

/**
 * The results list and a place opened from it (SPEC 10.1). The list notes its height and whether it stands at the
 * top, and a picked row arms the opening: from a half-height list the place sheet starts at the list's height and
 * grows, over a full-height list it rises with the list behind it. Plain fields, so nothing recomposes for them.
 */
internal object SheetHandoff {
    /** The results sheet's height in px as last laid out, 0 where it does not apply (a side panel). */
    var listPx = 0
        private set
    /** The results sheet stood at its top stop then. */
    var listFull = false
        private set
    /** The screen's pixels per dp, for the drop of the list behind a place. */
    var density = 1f
        private set
    private var armedAt = Long.MIN_VALUE
    private var takenAt = Long.MIN_VALUE

    fun listShown(heightPx: Int, full: Boolean, pxPerDp: Float = 1f) {
        listPx = heightPx
        listFull = full
        density = pxPerDp
    }

    /** A row of the list was picked. */
    fun arm(now: Long = SystemClock.uptimeMillis()) {
        armedAt = now
    }

    /** True while the place that opens is the one just picked in the list. */
    fun armed(now: Long = SystemClock.uptimeMillis()): Boolean =
        listPx > 0 && armedAt != Long.MIN_VALUE && now - armedAt < ARM_MS

    /** The height the place sheet starts at, once for each pick: the list's when it was not at the top, else 0. */
    fun takeStartPx(now: Long = SystemClock.uptimeMillis()): Int {
        if (!armed(now) || listFull || takenAt == armedAt) return 0
        takenAt = armedAt
        return listPx
    }

    private const val ARM_MS = 1500L
}
