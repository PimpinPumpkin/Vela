package app.vela.ui.place

import app.vela.core.model.TransitMode
import app.vela.core.model.TransitStep

/** A walk shorter than this many minutes is not in the chain: Google's chain leaves out the 1 and 2 minute walks of a change of
 *  vehicle and of the last stretch, and draws the 6 and 7 minute ones. Between 3 and 5 is not measured; the bound is the lowest. */
internal const val MIN_CHAIN_WALK_MIN = 3

/** The legs a trip's chain draws: every ride, and a walk from [MIN_CHAIN_WALK_MIN] minutes. A walk whose length cannot be read is
 *  kept, and a trip of walking alone keeps its walk. The detail timeline still lists every walk. */
internal fun chainLegs(steps: List<TransitStep>): List<TransitStep> {
    val legs = steps.filter { it.line != null || it.mode == TransitMode.WALK }
    if (legs.none { it.line != null }) return legs
    return legs.filter { leg ->
        leg.line != null || (leg.durationText?.let { walkMinutes(it) }?.toIntOrNull() ?: MIN_CHAIN_WALK_MIN) >= MIN_CHAIN_WALK_MIN
    }
}
