package app.vela.ui.place

import app.vela.core.model.TransitItinerary
import app.vela.core.model.TransitLine
import app.vela.core.model.TransitMode
import app.vela.core.model.TransitStep
import app.vela.core.model.TransitStopTime
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TransitTripModelTest {
    private fun walk(min: String, dist: String? = null) = TransitStep(TransitMode.WALK, durationText = min, distanceText = dist)

    private fun ride(name: String, from: String, board: String, to: String, alight: String, stops: Int = 5) = TransitStep(
        TransitMode.BUS, durationText = "7 min", line = TransitLine(name, TransitMode.BUS, "#4285f4"),
        boardStop = TransitStopTime(from, timeText = board), alightStop = TransitStopTime(to, timeText = alight),
        numStops = stops, intermediateStops = List(stops - 1) { TransitStopTime("S$it", timeText = board) },
    )

    private fun trip(vararg steps: TransitStep) = TransitItinerary(
        departureText = "9:33 PM", arrivalText = "10:31 PM", durationText = "58 min", steps = steps.toList(),
    )

    @Test fun clockTextReadsEveryShapeTheFeedsUse() {
        assertEquals(21 * 60 + 40, clockMinutes("9:40 PM"))
        assertEquals(21 * 60 + 40, clockMinutes("9:40 p.m."))
        assertEquals(21 * 60 + 40, clockMinutes("21:40"))
        assertEquals(0, clockMinutes("12:00 AM"))
        assertEquals(12 * 60, clockMinutes("12:00 PM"))
        assertNull(clockMinutes("Scheduled"))
        assertNull(clockMinutes(null))
    }

    @Test fun clockFollowsThePhonesSetting() {
        assertEquals("21:40", formatClock(21 * 60 + 40, true))
        assertEquals("21:40", tripClock("9:40 PM", true))
        val twelve = formatClock(21 * 60 + 40, false, Locale.US)
        assertEquals(true, twelve.startsWith("9:40") && twelve.contains("PM"))
        assertEquals("soon", tripClock("soon", true))
        assertNull(tripClock(null, true))
    }

    @Test fun durationsUseOneShape() {
        assertEquals("55 min", tripDurationLabel("55 min"))
        assertEquals("1h 5m", tripDurationLabel("1 h 5 min"))
        assertEquals("3h 28m", tripDurationLabel("3 hr 28 min"))
        assertEquals("1h", tripDurationLabel("1 h"))
        assertEquals("soon", tripDurationLabel("soon"))
        assertNull(tripDurationLabel(null))
    }

    @Test fun aTripBecomesAWalkBoardRideAlightTimeline() {
        val t = trip(
            walk("7 min", "500 m"),
            ride("102", "Greenleaf", "9:40 PM", "Larkspur", "9:47 PM"),
            walk("2 min"),
            ride("201", "Larkspur Light Rail", "9:59 PM", "Ironwood", "10:12 PM"),
        )
        val rows = tripRows(t, "Your location", "Hospital")
        assertEquals(
            listOf(
                TripRowKind.ORIGIN, TripRowKind.WALK, TripRowKind.BOARD, TripRowKind.RIDE, TripRowKind.ALIGHT,
                TripRowKind.WALK, TripRowKind.BOARD, TripRowKind.RIDE, TripRowKind.ALIGHT, TripRowKind.DEST,
            ),
            rows.map { it.kind },
        )
        assertEquals("Your location", rows.first().title)
        assertEquals("9:33 PM", rows.first().time)
        assertEquals("Greenleaf", rows[2].title)
        assertEquals("9:40 PM", rows[2].time)
        assertEquals("Hospital", rows.last().title)
        assertEquals("10:31 PM", rows.last().time)
    }

    @Test fun waitIsTheGapAfterTheWalkWhenBothClocksAreKnown() {
        val t = trip(
            walk("7 min"),
            ride("102", "A", "9:40 PM", "B", "9:47 PM"),
            walk("2 min"),
            ride("201", "C", "9:59 PM", "D", "10:12 PM"),
        )
        val walks = tripRows(t, "o", "d").filter { it.kind == TripRowKind.WALK }
        // Leaves 9:33, walks 7 min, bus at 9:40: no wait worth a line. Off at 9:47, walks 2, train at 9:59: 10 min.
        assertNull(walks[0].waitMin)
        assertEquals(10, walks[1].waitMin)
    }

    @Test fun waitCrossesMidnightAndSkipsWhatItCannotRead() {
        val t = TransitItinerary(
            departureText = "11:50 PM",
            steps = listOf(walk("5 min"), ride("N1", "A", "12:10 AM", "B", "12:30 AM")),
        )
        assertEquals(15, tripRows(t, "o", "d")[1].waitMin)
        val unknown = trip(walk("5 min"), ride("N1", "A", "soon", "B", "later"))
        assertNull(tripRows(unknown, "o", "d")[1].waitMin)
    }

    @Test fun aStopTheFeedDoesNotNameFallsBackToTheLine() {
        val bare = TransitStep(TransitMode.BUS, line = TransitLine("9"), departText = "8:00 AM", arriveText = "8:20 AM")
        val rows = tripRows(TransitItinerary(steps = listOf(bare)), "o", "Home")
        assertEquals("9", rows[1].title)
        assertEquals("8:00 AM", rows[1].time)
        assertEquals("Home", rows[3].title)
        assertEquals("8:20 AM", rows[3].time)
    }

    @Test fun sharedTripNamesTheDestinationWindowAndChain() {
        val t = trip(walk("7 min"), ride("102", "A", "9:40 PM", "B", "9:47 PM"), ride("201", "C", "9:59 PM", "D", "10:12 PM"))
        val text = tripShareText(t, "Hospital", true)
        assertEquals("Hospital\n21:33 - 22:31, 58 min\n102 > 201", text)
    }

    @Test fun clockTextIgnoresFollowingWordsAndLongerNumbers() {
        assertEquals(9 * 60 + 40, clockMinutes("9:40 Platform 2"))
        assertEquals(12 * 60 + 15, clockMinutes("12:15 arrives"))
        assertEquals(21 * 60 + 40, clockMinutes("9:40 p. m."))
        assertNull(clockMinutes("123:45"))
    }

    @Test fun consecutiveWalksCountTheEarlierOnesInTheWait() {
        val t = TransitItinerary(departureText = "10:00", steps = listOf(walk("10 min"), walk("5 min"), ride("N1", "A", "10:17", "B", "10:30")))
        val walks = tripRows(t, "o", "d").filter { it.kind == TripRowKind.WALK }
        assertNull(walks[0].waitMin)
        assertEquals(2, walks[1].waitMin)
    }

    @Test fun anUnnamedMidTripStopKeepsTheLineNameNotTheDestination() {
        val bare = TransitStep(TransitMode.BUS, line = TransitLine("9"), departText = "8:00 AM", arriveText = "8:20 AM")
        val rows = tripRows(TransitItinerary(steps = listOf(bare, ride("201", "C", "8:30 AM", "D", "8:50 AM"))), "o", "Airport")
        assertEquals("9", rows[3].title)
        assertEquals("D", rows[6].title)
    }

    @Test fun alsoAtUsesBoardingClocksAndDropsBlanks() {
        val alt1 = trip(walk("8 min"), ride("10", "A", "9:48 PM", "B", "9:55 PM"))
        val alt2 = TransitItinerary(departureText = "")
        val alt3 = trip(ride("10", "A", "10:03 PM", "B", "10:10 PM"))
        assertEquals(listOf("21:48", "22:03"), alsoAtTimes(listOf(alt1, alt2, alt3), true))
        assertEquals(emptyList<String>(), alsoAtTimes(listOf(alt2), true))
    }

    @Test fun sharedTripSkipsBlankPartsAndPrefersTheStopsOwnClock() {
        val t = TransitItinerary(departureEpochSec = null, departureText = "", arrivalText = "10:30", durationText = "20 min")
        assertEquals("Central Station\n10:30, 20 min", tripShareText(t, "Central Station", true))
        val withBoth = TransitItinerary(departureEpochSec = 1764345600L, departureText = "9:00 AM", durationText = "5 min")
        assertEquals("X\n09:00, 5 min", tripShareText(withBoth, "X", true))
    }
}
