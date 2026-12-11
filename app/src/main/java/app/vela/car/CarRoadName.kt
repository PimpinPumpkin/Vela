package app.vela.car

import app.vela.core.nav.NavSession
import app.vela.core.nav.isBareRouteLabel
import app.vela.core.nav.isHistoricRef
import app.vela.core.nav.roadLabelAt
import app.vela.core.nav.routeKey
import app.vela.core.util.RoadNameShort

/**
 * The road the car map's pill names during a drive: the phone pill's rule (the road you are on,
 * following its silent renames, else on an unnamed ramp the road it leads onto), as the app's
 * language reads it ([app.vela.ui.nav.DriveNames]), shortened as the car's turn card is. Null when there is nothing
 * to name.
 */
internal class CarRoadName(val text: String, private val fromRef: Boolean) {
    fun fit(nameRoom: Float, refRoom: Float, measure: (String) -> Float, cutName: () -> String): String? {
        val width = measure(text)
        if (width <= nameRoom || (fromRef && width <= refRoom)) return text
        val parts = text.split('/', ';', ',').map(String::trim)
        if (!fromRef && parts.none(::isBareRouteLabel)) return cutName().ifEmpty { null }
        if (width <= refRoom) return text
        if (isHistoricRef(text) || parts.any { !isBareRouteLabel(it) || routeKey(it) == null }) return null
        // Close only the family-number gap. I-35 W and I-35W are different signs.
        fun compact(s: String) = FAMILY_GAP.replace(s, "$1").takeIf { it != s && measure(it) <= refRoom }
        return compact(text) ?: if (parts.size == 1) null else parts.firstNotNullOfOrNull {
            if (measure(it) <= refRoom) it else compact(it)
        }
    }

    companion object {
        private val FAMILY_GAP = Regex("""\b([A-Z]{1,2})[ -]+(?=\d)""")

        /** [shown] gives a name as the app's language reads it ([app.vela.ui.nav.DriveNames.text]). */
        fun of(s: NavSession.State, shown: (String) -> String = { it }): String? = forPill(s, shown)?.text

        fun forPill(s: NavSession.State, shown: (String) -> String = { it }): CarRoadName? {
            val mans = s.route?.maneuvers ?: return null
            return roadLabelAt(mans, s.nav.stepIndex, s.nav.distanceToNextManeuver, orNext = true) { label, fromRef ->
                CarRoadName(RoadNameShort.shorten(shown(label)), fromRef)
            }?.takeIf { it.text.isNotBlank() }
        }
    }
}
