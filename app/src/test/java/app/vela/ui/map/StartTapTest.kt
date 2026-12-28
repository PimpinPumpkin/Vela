package app.vela.ui.map

import app.vela.ui.map.StartTap.Action
import org.junit.Assert.assertEquals
import org.junit.Test

class StartTapTest {
    @Test fun aFinalRouteStartsAtOnce() {
        assertEquals(Action.START, StartTap.decide(hasRoute = true, provisional = false, planning = false))
        assertEquals(Action.START, StartTap.decide(hasRoute = true, provisional = false, planning = true))
    }

    @Test fun aProvisionalLineWhilePlanningWaitsForTheFinalRoute() {
        assertEquals(Action.WAIT_FOR_ROUTE, StartTap.decide(hasRoute = true, provisional = true, planning = true))
    }

    @Test fun aPickedProvisionalAlternateWithNoFetchIsNamedAndStarted() {
        assertEquals(Action.START, StartTap.decide(hasRoute = true, provisional = true, planning = false))
    }

    @Test fun noRouteYetWaitsWhenAFetchRunsAndSaysSoOtherwise() {
        assertEquals(Action.WAIT_FOR_ROUTE, StartTap.decide(hasRoute = false, provisional = false, planning = true))
        assertEquals(Action.NO_ROUTE, StartTap.decide(hasRoute = false, provisional = false, planning = false))
    }

    @Test fun aProvisionalRouteWithItsStepsStartsAtOnce() {
        assertEquals(Action.START, StartTap.decide(hasRoute = true, provisional = true, planning = true, stepsHeld = true))
    }
}
