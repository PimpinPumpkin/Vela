package app.vela.core.data.transit

import app.vela.core.model.LatLng
import app.vela.core.model.TransitStep
import app.vela.core.model.distanceTo

/** Picks the ride leg of a directions answer that is the line tapped on a departure board, for the
 *  stop timeline when the board has no trip id to fetch. Only the same line counts: a leg of another
 *  line would put its stops under the tapped line's name, so no match is null. */
object BoardRide {
    private val NAME_SPLIT = Regex("[\\s\\-/]")

    /** The ride in [rides] whose line is [label], boarding nearest [stop]. A same-line leg running the
     *  other way boards farther off and loses. Null when no ride is that line or [label] is blank. */
    fun pick(label: String?, stop: LatLng, rides: List<TransitStep>): TransitStep? =
        rides.filter { labelMatches(label, it.line?.name) }
            .minByOrNull { it.boardStop?.location?.distanceTo(stop) ?: Double.MAX_VALUE }

    /** Does a board label (a short route code, "N" or "42") name an itinerary line ("N-Judah")?
     *  Exact, or the label is the name's first token, so "1" does not match a "10" line. */
    fun labelMatches(label: String?, name: String?): Boolean {
        if (label.isNullOrBlank() || name.isNullOrBlank()) return false
        if (name.trim().equals(label.trim(), ignoreCase = true)) return true
        return name.trim().split(NAME_SPLIT).firstOrNull()?.equals(label.trim(), ignoreCase = true) == true
    }
}
