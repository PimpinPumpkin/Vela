package app.vela.core.search

import app.vela.core.model.LatLng
import app.vela.core.model.Place
import app.vela.core.model.distanceTo
import app.vela.core.util.PlaceNames

/**
 * A recently viewed place lists above the network's suggestions. One that is a far branch of a
 * chain with a branch near the user goes below them instead (SPEC 5.6, Suggestions and addresses):
 * typed again somewhere else, "starbucks" means the one here.
 */
object FarHistory {
    /** A branch farther than this from the user is far, and one inside it is near. Dial `suggestPastFarKm`. */
    const val FAR_KM = 15.0

    /** Whether [past] goes below [suggestions] for a user at [you]. Never one with no house number
     *  in its address, which may be a town that shares a nearby business's name. */
    fun goesBelow(past: Place, suggestions: List<Place>, you: LatLng?, farKm: Double = FAR_KM): Boolean {
        if (you == null || farKm <= 0.0 || past.address?.any { it.isDigit() } != true) return false
        val farM = farKm * 1000.0
        if (past.location.distanceTo(you) <= farM) return false
        return suggestions.any { s ->
            s.location.distanceTo(you) <= farM &&
                PlaceNames.match(s.name, past.name).let { it == PlaceNames.Match.EXACT || it == PlaceNames.Match.VARIANT }
        }
    }
}
