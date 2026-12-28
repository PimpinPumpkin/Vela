package app.vela.ui

import app.vela.ui.LiveVehicles.Fix
import app.vela.ui.LiveVehicles.RouteInfo
import app.vela.ui.LiveVehicles.TripInfo
import app.vela.ui.VehicleSchedule.INDEX_FAIL_RETRY_MS
import app.vela.ui.VehicleSchedule.INDEX_MAX_AGE_MS
import app.vela.ui.VehicleSchedule.INDEX_RETRY_MS
import app.vela.ui.VehicleSchedule.refreshWaitMs
import app.vela.ui.VehicleSchedule.scheduleStale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** When a feed's copy of the schedule counts as behind: by its trip ids, which a new period renumbers. */
class LiveVehicleScheduleRefreshTest {
    private fun fixes(n: Int, trip: (Int) -> String?, route: (Int) -> String? = { "43" }) =
        (0 until n).map { Fix("v$it", trip(it), route(it), 38.5, -121.7, 0L) }

    private val index = (0 until 100).associate { "t$it" to TripInfo("43", 3, "Downtown", null, "43") }
    private val routes = mapOf("43" to RouteInfo("43", 3, null, null))

    @Test fun routeMatchesDoNotHideAnOldCopy() {
        // Every route id is known and no trip id is: the copy is a period behind, on the mirror or off it.
        val live = fixes(20, { "new$it" })
        assertTrue(scheduleStale(live, index, routes, onMirror = true))
        assertTrue(scheduleStale(live, index, routes, onMirror = false))
    }

    @Test fun aFewUnknownTripsOnlySendTheMirrorToTheAgency() {
        val live = fixes(100, { if (it < 3) "added$it" else "t$it" })
        assertTrue(scheduleStale(live, index, routes, onMirror = true))
        assertFalse(scheduleStale(live, index, routes, onMirror = false))
        assertFalse(scheduleStale(fixes(100, { "t$it" }), index, routes, onMirror = true))
    }

    @Test fun aFeedWithoutTripIdsIsJudgedByItsRoutes() {
        assertFalse(scheduleStale(fixes(20, { null }), index, routes, onMirror = true))
        assertTrue(scheduleStale(fixes(20, { null }, { "9$it" }), index, routes, onMirror = false))
    }

    @Test fun fewVehiclesDecideNothing() {
        assertFalse(scheduleStale(fixes(4, { "new$it" }), index, routes, onMirror = true))
        assertFalse(scheduleStale(fixes(20, { null }, { null }), index, routes, onMirror = true))
    }

    @Test fun theNextFetchWaits() {
        assertEquals(INDEX_FAIL_RETRY_MS, refreshWaitMs(built = false, fromFirstAddress = false, stillStale = true))
        assertEquals(INDEX_RETRY_MS, refreshWaitMs(built = true, fromFirstAddress = true, stillStale = false))
        // The agency's own file does not fit either: another numbering, so not again for a week.
        assertEquals(INDEX_MAX_AGE_MS, refreshWaitMs(built = true, fromFirstAddress = true, stillStale = true))
        // The first address failed and the second answered: the first is asked again after a day.
        assertEquals(INDEX_RETRY_MS, refreshWaitMs(built = true, fromFirstAddress = false, stillStale = true))
    }
}
