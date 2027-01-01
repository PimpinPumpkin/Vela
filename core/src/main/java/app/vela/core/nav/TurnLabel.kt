package app.vela.core.nav

import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType

/** The label at the coming turn on a map with no turn card, the instrument cluster's (SPEC 10.6). */
object TurnLabel {
    /** Steps with no turn to point at. */
    private val UNLABELED = setOf(
        ManeuverType.DEPART, ManeuverType.ARRIVE, ManeuverType.CONTINUE, ManeuverType.STRAIGHT, ManeuverType.UNKNOWN,
    )

    /** The index of the step to label, from [TurnCard.laneShowM] before its turn. Past a quiet step
     *  it is the one the voice looks at ([NavState.aheadStep]). Null while the turn card leads with
     *  anything but a step ([CardSteps.lead]). */
    fun step(s: NavSession.State, speedMps: Double): Int? {
        val route = s.route
        if (route == null || !s.navigating || s.paused || s.arrived) return null
        val lead = CardSteps.lead(s.nav, s.nextStop?.label) as? CardSteps.Lead.Step ?: return null
        val inHand = s.nav.stepIndex
        val i = maxOf(inHand, s.nav.aheadStep)
        val toTurn = lead.meters + if (i > inHand) NavEngine.gapAlong(route, inHand, i) else 0.0
        val turn = route.maneuvers.getOrNull(i) ?: return null
        return i.takeIf { toTurn <= TurnCard.laneShowM(speedMps) && turn.type !in UNLABELED }
    }

    /** Steps whose own stretch is often unnamed: the road after it is where the turn goes. */
    private val LEADS_ON = setOf(ManeuverType.RAMP_LEFT, ManeuverType.RAMP_RIGHT, ManeuverType.ROUNDABOUT)

    /** The road step [i] enters, for an unnamed ramp or roundabout the one it leads onto, or null. */
    fun road(steps: List<Maneuver>, i: Int): String? =
        roadLabelAt(steps, i + 1, steps[i].distanceMeters, orNext = steps[i].type in LEADS_ON)
}
