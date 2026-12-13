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
 * departure glyph, as on the card. With the next step waiting for the stop before it, the stop's
 * name goes with the distance to the stop and the arrival glyph. Pure: [str] and [dist] are the
 * service's `getString` and `formatDistance`, and [shown] gives the turn's words as the card shows
 * them, a street in a script the app's language cannot read by its Latin name
 * ([app.vela.ui.nav.DriveNames]).
 */
internal object NavNotifText {
    /** What the card leads with for [s]; the stop's name is the drive's next stop's. */
    private fun lead(s: NavSession.State): CardSteps.Lead = CardSteps.lead(s.nav, s.nextStop?.label)

    fun title(s: NavSession.State, str: (Int, Array<out Any>) -> String, dist: (Double) -> String, shown: (String) -> String = { it }): String {
        val lead = lead(s)
        val meters = lead.meters
        return when {
            s.arrived -> str(R.string.navservice_notif_title_arrived, emptyArray())
            lead is CardSteps.Lead.Off -> when (lead.why) {
                CardSteps.OffLine.REROUTING ->
                    str(R.string.nav_rerouting, emptyArray()).replaceFirstChar { it.titlecase(java.util.Locale.getDefault()) }
                CardSteps.OffLine.NO_SIGNAL -> str(R.string.nav_no_signal, emptyArray()) +
                    (lead.back?.let { " · " + str(app.vela.ui.nav.backToRouteRes(it.side), arrayOf(dist(it.meters))) } ?: "")
            }
            // A place name, shown as the card shows it.
            lead is CardSteps.Lead.Stop ->
                if (lead.meters > 0.0) str(R.string.navservice_notif_title_in_distance, arrayOf(dist(lead.meters), lead.label)) else lead.label
            s.maneuverText.isEmpty() -> str(R.string.navservice_notif_title_navigating, emptyArray())
            meters != null && meters > 0.0 -> str(R.string.navservice_notif_title_in_distance, arrayOf(dist(meters), shown(s.maneuverText)))
            else -> shown(s.maneuverText)
        }
    }

    /** The live update chip's distance, or null for no chip text. */
    fun chipMeters(s: NavSession.State): Double? =
        if (s.arrived) null else lead(s).meters?.takeIf { it > 0.0 }

    /** The turn the large icon draws, or null for none. */
    fun glyph(s: NavSession.State): ManeuverType? = if (s.arrived) ManeuverType.ARRIVE else when (lead(s)) {
        is CardSteps.Lead.Off -> null
        is CardSteps.Lead.ToTrack -> ManeuverType.DEPART
        is CardSteps.Lead.Stop -> ManeuverType.ARRIVE
        is CardSteps.Lead.Step -> s.route?.maneuvers?.getOrNull(s.nav.stepIndex)?.type
    }
}
