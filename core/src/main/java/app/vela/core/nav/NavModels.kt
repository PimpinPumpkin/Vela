package app.vela.core.nav

import app.vela.core.model.ManeuverType

/** Immutable snapshot of progress along a route. Driven by [NavEngine.update]. */
data class NavState(
    val stepIndex: Int = 0,
    val distanceToNextManeuver: Double = 0.0,
    val remainingDistance: Double = 0.0,
    val remainingDuration: Double = 0.0,
    val offRoute: Boolean = false,
    val offRouteHits: Int = 0,
    val retryReroute: Boolean = false, // the session set the hits back to ask again for a reroute it could
                                       // not start: [offRoute] holds while the hits rebuild (NavEngine.update)
    val arrived: Boolean = false,
    val spoken: Set<Int> = emptySet(), // prompt band SLOTS (0=far, 1=near) already spoken this step —
                                       // slots, not meters: the thresholds scale with live speed
    val traveledM: Double = 0.0,       // monotonic meters traveled along the route (forward-progress anchor)
    val reacquireHits: Int = 0,        // consecutive far global re-acquire candidates — a big along-jump
                                       // must persist before it's adopted (single outliers can't teleport)
    val onRouteStreak: Int = 0,        // consecutive on-corridor+moving fixes — the SUSTAINED "back on the
                                       // line" signal (offRoute clears on ONE grazing fix, too weak to
                                       // abandon a reroute on; NavSession's back-on-course discard gates on
                                       // this instead so a single spurious graze can't kill a real reroute)
    val rerouteBlocked: Boolean = false, // an off-route excursion latched INSIDE the destination zone —
                                         // the deferred reroute fires if it leaves the zone (edge-only
                                         // suppression was a permanent silent limbo)
    val stopFirstM: Double = -1.0,     // meters to the next stop while it comes before the step at [stepIndex] and that step waits
                                        // for it (NavEngine's stop first); the banner shows the stop. -1 otherwise
    val stopCuedAtM: Double = -1.0,    // the mark of the stop whose approach has been said ([StopAhead]),
                                       // so it is said once; a new route starts a fresh NavState
    val chainedStep: Int = -1,         // the step already said as the "then ..." of the turn before it
    val chainedBands: Set<Int> = setOf(0, 1), // the approach bands of [chainedStep] that "then" said
                                       // (NavEngine.chainedNext): its own approach is not said again
    val stillFixes: Int = 0,           // fixes in a row under the moving speed
    val endOffLine: Boolean = false,   // last seen in the destination zone off the route's line or driving
                                       // against it: the arrival's side, read from the line, may be wrong
    val endOffFixes: Int = 0,          // fixes in a row in the destination zone more than 20 m off the line
    val backToRoute: BackToRoute? = null, // off the route with no signal and no way back planned
                                          // (NavSession): where the route is, for the banner
    val toTrackM: Double = -1.0,       // a GPX track ride (TrackRide) away from its line: meters to it (its
                                       // start until the rider has joined it); -1 otherwise
    val continuedStep: Int = -1,       // the step whose approach began with "Continue on I 80 for 9 miles"
    val startContinue: Boolean = false, // a drive started from a standstill, or a route a reroute just gave, whose first road may still get
                                        // its "Continue on X for N" ([NavEngine.START_CONTINUE_M])
    val farHeldM: Double = 0.0,        // the largest far band of the approach to step [farHeldStep] (NavEngine.FAR_HOLD_M):
    val farHeldStep: Int = -1,         // a drive's far band does not shrink while the car slows for traffic
    val earlySaidStep: Int = -1,       // the exit whose two-mile line ("In 2 miles, take exit 4") was said (NavEngine.earlyLine)
    val earlyKeptStep: Int = -1,       // the exit a swapped-in route keeps the two-mile line for: the route it
                                       // replaced reached it by a stretch long enough (NavEngine.carrySaid)
    val aheadStep: Int = -1,           // while the step at [stepIndex] says nothing (NavEngine.quiet), the
    val aheadSpoken: Set<Int> = emptySet(), // next step that does, and its band slots said meanwhile
                                       // (NavEngine.update looks past the quiet step); -1 otherwise
    val joinPending: Boolean = false,  // a drive that has not reached its route's line since it started (a parking
                                       // lot): no off-route hits until it does or has gone another way ([StartJoin]).
                                       // The session sets it on a drive's first route; the first fix on the line clears it
    val joinFixes: Int = 0,            // fixes seen while [joinPending]
    val joinOffM: Double = -1.0,       // the nearest to the line they came, meters; -1 before the first
    val joinStartM: Double = -1.0,     // the first of them from the route's first point, meters
    val joinJudged: Boolean = false,   // one of them was accurate enough to say whether the car started on the line
    val joinOnStreet: Int = 0,         // of them in a row on the line at the heading term's speed
    val joinWrong: Int = 0,            // of them in a row inside the off-route corridor going against the line
    val passHits: Int = 0,             // fixes in a row whose match went far ahead to a pass going the car's way
                                       // (NavEngine.projectAlong, against-pass rule); it is taken on the second
)

/**
 * The next stop on a drive with stops, as [NavEngine.update] needs it to say the stop is coming
 * the way it says the destination is: [atM] is its mark along the route, [side] "left" or "right"
 * when its pin sits clearly to one side of the road there ([NavEngine.stopSide]), null for
 * "ahead". [lotTurn] is the index of the maneuver that turns into the stop's parking lot, read
 * from the map's own road data ([ParkingLotTurn], [NavEngine.lotTurnsBefore]), so that turn can
 * be said as "into the parking lot"; -1 when none does or the map has not answered yet.
 * [holdsNext]: a step [holdGapM] or more past the stop says nothing until the stop is reached
 * (NavEngine's stop first; dials `stopFirst` and `stopFirstGapM`).
 */
data class StopAhead(
    val atM: Double, val label: String, val side: String? = null, val lotTurn: Int = -1,
    val holdsNext: Boolean = false, val holdGapM: Double = NavEngine.STOP_FIRST_GAP_M,
)

/** Side-effects the engine asks the UI layer to perform. */
sealed interface NavEvent {
    data class Speak(val text: String, val interrupt: Boolean = false) : NavEvent
    /** Haptic cue for a turn. [approaching] = a light "get ready" tick at the
     *  pre-turn prompt; otherwise the firm at-the-turn buzz (direction-coded). */
    data class Haptic(val type: ManeuverType, val approaching: Boolean = false) : NavEvent
    data object RerouteNeeded : NavEvent
    data object Arrived : NavEvent
}
