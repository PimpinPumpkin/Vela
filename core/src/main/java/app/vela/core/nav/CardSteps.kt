package app.vela.core.nav

import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType

/**
 * Which steps a turn card shows, the same on the phone's card, the glance screen of a turn wake
 * and the car's card (SPEC 10.2, Drive chrome; 10.6).
 *
 * A roundabout's own exit step (an EXIT_ROUNDABOUT straight after the ROUNDABOUT it leaves)
 * repeats the roundabout, so it is passed over as the "then" of the entry and when swiping ahead
 * or back: shown, it read as a second roundabout.
 */
object CardSteps {
    /** True when step [i] is the exit step of the roundabout entered at step i - 1. */
    fun isRingExit(ms: List<Maneuver>, i: Int): Boolean =
        i in 1 until ms.size && ms[i].type == ManeuverType.EXIT_ROUNDABOUT && ms[i - 1].type == ManeuverType.ROUNDABOUT

    /** The step a card shows after step [i]: the next one, or the one after a roundabout's exit step. */
    fun next(ms: List<Maneuver>, i: Int): Int = if (isRingExit(ms, i + 1)) i + 2 else i + 1

    /** The step a card shows before step [i] when swiping back. */
    fun prev(ms: List<Maneuver>, i: Int): Int = if (isRingExit(ms, i - 1)) i - 2 else i - 1

    /** Meters from step [i] to [next] of it: its own leg, and the exit step's when that is passed over. */
    fun gapM(ms: List<Maneuver>, i: Int): Double {
        val own = ms.getOrNull(i)?.distanceMeters ?: return 0.0
        return if (isRingExit(ms, i + 1)) own + ms[i + 1].distanceMeters else own
    }

    /** True when [b] has the steps of [a]: as many, each of the same type at the same place. A copy
     *  of a route with lights, stop signs or traffic added keeps them; a reroute, a faster route or
     *  a stop added does not. A swiped-ahead step survives only the first. */
    fun sameSteps(a: List<Maneuver>, b: List<Maneuver>): Boolean =
        a.size == b.size && a.indices.all { a[it].type == b[it].type && a[it].location == b[it].location }

    /** Why a card shows no step: off the route while a new one is asked for, or with no signal to
     *  ask with ([NavState.backToRoute] says where the route is). The old route's next turn, its
     *  lanes and its "then" are stale either way. */
    enum class OffLine { REROUTING, NO_SIGNAL }

    /** The card's [OffLine] state for [nav], or null on the route. */
    fun offLine(nav: NavState): OffLine? = when {
        nav.backToRoute != null -> OffLine.NO_SIGNAL
        nav.offRoute -> OffLine.REROUTING
        else -> null
    }

    /** What a card leads with, and the distance its headline gives ([meters], none off the route). */
    sealed interface Lead {
        val meters: Double?

        /** Off the route ([offLine]): "Rerouting", or "No signal" and where the route is ([back]). */
        data class Off(val why: OffLine, val back: BackToRoute?) : Lead {
            override val meters: Double? get() = null
        }

        /** A GPX track ride away from its line ([NavState.toTrackM]): the session's text says to go
         *  to its start or back to it, [meters] to it. The track's own turns and distances count
         *  from the track, not from the rider, so none shows. */
        data class ToTrack(override val meters: Double) : Lead

        /** The next stop, named [label], [meters] to it, while the next step waits for it
         *  ([NavState.stopFirstM], NavEngine's stop first). A card shows the stop with the arrival
         *  glyph, and the waiting step as its "then", [thenM] past the stop. */
        data class Stop(override val meters: Double, val label: String, val thenM: Double) : Lead

        /** The next step, [meters] to it. */
        data class Step(override val meters: Double) : Lead
    }

    /** What the phone's turn card leads with for [nav], which the drive's other surfaces (the
     *  notification and its status chip, the picture-in-picture card, the car's card and the card
     *  on the phone while the car shows the drive) follow: off the route the old route's next turn
     *  is the one just missed, so they say why instead; away from a GPX track, the way to it; while
     *  the next step waits for the stop before it, the stop. [stopLabel] is that stop's name, the
     *  drive's next stop (`NavSession.State.nextStop`); with none, or a blank one, the card leads
     *  with the step. */
    fun lead(nav: NavState, stopLabel: String?): Lead = offLine(nav)?.let { Lead.Off(it, nav.backToRoute) }
        ?: nav.toTrackM.takeIf { it >= 0.0 }?.let { Lead.ToTrack(it) }
        ?: stopLabel?.takeIf { nav.stopFirstM >= 0.0 && it.isNotBlank() }?.let {
            Lead.Stop(nav.stopFirstM, it, (nav.distanceToNextManeuver - nav.stopFirstM).coerceAtLeast(0.0))
        }
        ?: Lead.Step(nav.distanceToNextManeuver)

    /** The step a card shows as its "then" under [lead], by index in [ms], and the meters from what
     *  the card leads with to it: behind a stop the step that waits for it ([stepIndex]),
     *  [Lead.Stop.thenM] past the stop; else the step after it ([next]), [gapM] past it. Null off
     *  the route, away from a GPX track, or with no such step. Whether it shows is the card's
     *  distance rule ([TurnCard.carThenShown], [TurnCard.thenShown]). */
    fun then(lead: Lead, ms: List<Maneuver>, stepIndex: Int): Pair<Int, Double>? = when (lead) {
        is Lead.Stop -> stepIndex.takeIf { it in ms.indices }?.let { it to lead.thenM }
        is Lead.Step -> next(ms, stepIndex).takeIf { it in ms.indices }?.let { it to gapM(ms, stepIndex) }
        is Lead.Off, is Lead.ToTrack -> null
    }
}
