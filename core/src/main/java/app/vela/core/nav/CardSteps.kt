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
}
