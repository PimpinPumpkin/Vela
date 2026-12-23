package app.vela.core.nav

import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType

/**
 * How far the road the car is on really goes. The open router splits one freeway run into pieces with a "keep slight left onto I 5" in
 * between that changes nothing for the driver, so the distance to the next step is not the distance to the next thing to do.
 */
object StayOn {
    private val KEEPS = setOf(
        ManeuverType.FORK_LEFT, ManeuverType.FORK_RIGHT, ManeuverType.KEEP_LEFT, ManeuverType.KEEP_RIGHT, ManeuverType.STRAIGHT, ManeuverType.CONTINUE,
    )

    /**
     * The step the stretch ends at and the meters to it, for the next step [step] of [steps], [toNext] meters away. Forks and straights
     * that stay on the road the car is on, without an exit number, are counted through; [step] itself when there is none.
     */
    fun target(steps: List<Maneuver>, step: Int, toNext: Double): Pair<Int, Double> {
        val leg = steps.getOrNull(step - 1) ?: return step to toNext
        val on = leg.roadAt(leg.distanceMeters - toNext).let { (name, ref) -> keys(name, ref) }
        if (on.isEmpty()) return step to toNext
        var i = step
        var d = toNext
        while (i + 1 < steps.size && steps[i + 1].type != ManeuverType.ARRIVE) {
            val m = steps[i]
            if (m.type !in KEEPS || TurnCard.roadSigns(m.instruction).any { it.isExit } || keys(m.road, m.ref).none { it in on }) break
            d += m.distanceMeters
            i++
        }
        return i to d
    }

    private fun keys(name: String?, ref: String?): Set<String> = setOfNotNull(
        ref?.trim()?.takeIf { it.isNotEmpty() }?.let { "ref:" + TurnCard.routeKey(it.uppercase()) },
        name?.lowercase()?.filter { it.isLetterOrDigit() }?.takeIf { it.isNotEmpty() },
    )
}
