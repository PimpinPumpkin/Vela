package app.vela.service

import app.vela.R
import app.vela.core.model.ManeuverType
import app.vela.core.nav.CardSteps
import app.vela.core.nav.NavSession

/**
 * What the drive's notification says: its title, the distance on the live update's status chip
 * and the turn its large icon draws. It leads with what the phone's turn card leads with
 * ([CardSteps.lead]): off the route it says "Rerouting", or "No signal" and where the route is,
 * with no distance and no turn, since the old route's next turn is the one just missed. The
 * heads-up banner a spoken "Rerouting" raises is this notification. Away from a GPX track the
 * session's text ("Go to the start of the route") goes with the distance to the track and the
 * departure glyph, as on the card. Waiting at a stop it says "Arrived at <stop>" with the flag and
 * no distance, as the card does. Pure: [str] and [dist] are the service's `getString` and
 * `formatDistance`.
 */
internal object NavNotifText {
    fun title(s: NavSession.State, str: (Int, Array<out Any>) -> String, dist: (Double) -> String): String {
        val lead = CardSteps.lead(s.nav)
        val meters = lead.meters
        val at = s.atStop
        return when {
            s.arrived -> str(R.string.navservice_notif_title_arrived, emptyArray())
            at != null -> if (at.label.isBlank()) str(R.string.nav_arrived_at_your_stop, emptyArray())
                else str(R.string.nav_arrived_at_stop, arrayOf(at.label))
            lead is CardSteps.Lead.Off -> when (lead.why) {
                CardSteps.OffLine.REROUTING ->
                    str(R.string.nav_rerouting, emptyArray()).replaceFirstChar { it.titlecase(java.util.Locale.getDefault()) }
                CardSteps.OffLine.NO_SIGNAL -> str(R.string.nav_no_signal, emptyArray()) +
                    (lead.back?.let { " · " + str(app.vela.ui.nav.backToRouteRes(it.side), arrayOf(dist(it.meters))) } ?: "")
            }
            s.maneuverText.isEmpty() -> str(R.string.navservice_notif_title_navigating, emptyArray())
            meters != null && meters > 0.0 -> str(R.string.navservice_notif_title_in_distance, arrayOf(dist(meters), s.maneuverText))
            else -> s.maneuverText
        }
    }

    /** The live update chip's distance, or null for no chip text. */
    fun chipMeters(s: NavSession.State): Double? =
        if (s.arrived || s.atStop != null) null else CardSteps.lead(s.nav).meters?.takeIf { it > 0.0 }

    /** The turn the large icon draws, or null for none. */
    fun glyph(s: NavSession.State): ManeuverType? = if (s.arrived || s.atStop != null) ManeuverType.ARRIVE else when (CardSteps.lead(s.nav)) {
        is CardSteps.Lead.Off -> null
        is CardSteps.Lead.ToTrack -> ManeuverType.DEPART
        is CardSteps.Lead.Step -> s.route?.maneuvers?.getOrNull(s.nav.stepIndex)?.type
    }
}
