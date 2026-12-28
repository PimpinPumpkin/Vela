package app.vela.ui.place

import app.vela.core.model.TransitLine
import app.vela.core.model.TransitMode
import app.vela.core.model.TransitStep
import app.vela.core.model.TransitStopTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TransitGoRulesTest {
    private val line = TransitLine("38R", TransitMode.BUS)
    private fun ride(stop: TransitStopTime? = null, delay: String? = null) =
        TransitStep(TransitMode.BUS, line = line, departText = "7:12 AM", boardStop = stop, delayText = delay)

    @Test fun remainingReadsHoursAndMinutes() {
        assertEquals("1 hr 15 min", goRemainingText(0, 75 * 60L))
        assertEquals("45 min", goRemainingText(0, 45 * 60L))
        assertEquals("2 hr", goRemainingText(100, 100 + 2 * 3600L))
        assertEquals("0 min", goRemainingText(500, 100))
        assertNull(goRemainingText(0, null))
    }

    @Test fun noLiveDataIsScheduled() {
        val s = goStatus(ride())!!
        assertEquals(GoState.SCHEDULED, s.state)
        assertEquals("7:12 AM", s.timeText)
    }

    @Test fun realtimeDelayDecidesTheState() {
        fun st(d: Int) = goStatus(ride(TransitStopTime("A", timeText = "7:39 AM", delayMin = d, realtime = true)))!!
        assertEquals(GoState.DELAYED, st(7).state)
        assertEquals(7, st(7).minutes)
        assertEquals(GoState.ON_TIME, st(0).state)
        assertEquals(GoState.EARLY, st(-2).state)
        assertEquals("7:39 AM", st(7).timeText)
    }

    @Test fun cancelledCallWins() {
        val s = goStatus(ride(TransitStopTime("A", canceled = true, delayMin = 3, realtime = true)))!!
        assertEquals(GoState.CANCELED, s.state)
    }

    @Test fun feedDelayTextIsReadWhenNoRealtimeFields() {
        assertEquals(GoState.DELAYED, goStatus(ride(delay = "3 min late"))!!.state)
        assertEquals(GoState.EARLY, goStatus(ride(delay = "2 min early"))!!.state)
        assertEquals(GoState.SCHEDULED, goStatus(ride(delay = "retard"))!!.state)
    }

    @Test fun walkHasNoStatusAndNextRideSkipsWalks() {
        val walk = TransitStep(TransitMode.WALK)
        assertNull(goStatus(walk))
        assertEquals(1, goNextRideIndex(listOf(walk, ride(), walk), 0))
        assertNull(goNextRideIndex(listOf(ride(), walk), 1))
    }
}

class TransitGoWalkRulesTest {
    @Test fun statedDistanceReadsFeetMilesAndMetric() {
        assertEquals(35.97, goStatedMeters("118 ft")!!, 0.05)
        assertEquals(482.8, goStatedMeters("0.3 mi")!!, 0.1)
        assertEquals(250.0, goStatedMeters("250 m")!!, 0.01)
        assertEquals(1200.0, goStatedMeters("1,2 km")!!, 0.01)
        assertNull(goStatedMeters("a short walk"))
        assertNull(goStatedMeters(null))
    }

    @Test fun aDetourIsRejectedAtOnePointFiveTimes() {
        assertEquals(true, goRouteAccepted(53.0, 36.0))
        assertEquals(false, goRouteAccepted(55.0, 36.0))
        assertEquals(true, goRouteAccepted(900.0, null))
    }

    @Test fun streetComesOffTheInstruction() {
        assertEquals("Market St", goStreetFromInstruction("Turn sharp right onto Market St"))
        assertEquals("Elm St", goStreetFromInstruction("Head north on Elm St"))
        assertNull(goStreetFromInstruction("Turn left"))
        assertNull(goStreetFromInstruction(null))
    }
}
