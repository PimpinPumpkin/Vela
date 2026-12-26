package app.vela.ui.map

import androidx.compose.runtime.mutableStateOf

/** The tap on the map's own location dot. It opens the "Your location" sheet
 *  ([app.vela.ui.place.YourLocationSheetHost]). */
internal object LocationDotTap {
    val open = mutableStateOf(false)

    /** How far from the drawn dot's edge a tap still counts as on it. */
    const val MARGIN_DP = 8f
}

/** Px from the finger to the nearest drawn edge of something, null when it is farther than
 *  [reach]. [hit] tells whether a box of that half size around the finger meets it. In steps of a
 *  32nd of [reach], the same for every caller, so two equal distances compare equal. */
internal fun drawnEdgePx(reach: Float, hit: (Float) -> Boolean): Float? {
    if (!hit(reach)) return null
    var out = 0f
    var on = reach
    repeat(5) { val mid = (out + on) / 2f; if (hit(mid)) on = mid else out = mid }
    return on
}
