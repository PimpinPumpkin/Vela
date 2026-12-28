package app.vela.ui.map

/**
 * What a tap on Start does with the route on screen (SPEC 4.13): it starts the drive, or it waits
 * for the route that is still being finished, or it says there is nothing to start. Never nothing.
 */
internal object StartTap {
    enum class Action {
        /** The route is finished: begin guidance now. */
        START,
        /** The plan is still running (no route yet, or only an early one): start once it is in. */
        WAIT_FOR_ROUTE,
        /** No route and none coming. */
        NO_ROUTE,
    }

    /** [stepsHeld]: the provisional route has its steps (`DriveFirst.ready`), so the drive begins on it and the rest of the plan is laid over it. */
    fun decide(hasRoute: Boolean, provisional: Boolean, planning: Boolean, stepsHeld: Boolean = false): Action = when {
        !hasRoute -> if (planning) Action.WAIT_FOR_ROUTE else Action.NO_ROUTE
        provisional && planning && !stepsHeld -> Action.WAIT_FOR_ROUTE
        else -> Action.START
    }
}
