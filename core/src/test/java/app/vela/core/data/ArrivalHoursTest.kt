package app.vela.core.data

import app.vela.core.data.ArrivalHours.Finding
import app.vela.core.data.ArrivalHours.Kind
import app.vela.core.model.LatLng
import app.vela.core.model.Place
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDateTime

class ArrivalHoursTest {
    private val names = listOf("Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday")
    private fun every(spec: String) = names.map { "$it: $spec" }

    private fun place(hours: List<String> = emptyList(), status: String? = null, openNow: Boolean? = null) =
        Place(id = "p", name = "Cafe", location = LatLng(38.5449, -121.7405), hours = hours, statusText = status, openNow = openNow)

    // 2024-01-01 is a Monday.
    private fun mon(h: Int, m: Int = 0) = LocalDateTime.of(2024, 1, 1, h, m)

    private fun check(p: Place, now: LocalDateTime, etaMin: Int = 20) = ArrivalHours.check(p, now, etaMin * 60.0)

    @Test fun openWellPastArrivalSaysNothing() {
        assertNull(check(place(every("9 AM–9 PM")), mon(12)))
    }

    @Test fun closedAllDayIsClosedToday() {
        val hours = listOf("Monday: Closed · New Year's Day") + every("9 AM–5 PM").drop(1)
        assertEquals(Finding(Kind.CLOSED_TODAY, 620), check(place(hours, "Closed ⋅ Opens 9 AM Tue", false), mon(10)))
    }

    @Test fun closingBeforeAndSoonAfterArrival() {
        val p = place(every("9 AM–9 PM"), "Open ⋅ Closes 9 PM", true)
        assertEquals(Finding(Kind.CLOSES_BEFORE_ARRIVAL, 1270, 1260), check(p, mon(20, 50)))
        assertEquals(Finding(Kind.CLOSES_SOON, 1230, 1260), check(p, mon(20, 10)))
        assertNull(check(p, mon(19, 30)))
    }

    @Test fun closedNowButOpenOnArrivalSaysNothing() {
        assertNull(check(place(every("9 AM–5 PM"), "Closed ⋅ Opens 9 AM", false), mon(8, 30), etaMin = 40))
        assertEquals(Finding(Kind.CLOSED_NOW, 530), check(place(every("9 AM–5 PM"), "Closed ⋅ Opens 9 AM", false), mon(8, 30)))
    }

    @Test fun closedForTheEveningIsClosedNowNotToday() {
        assertEquals(Finding(Kind.CLOSED_NOW, 1340), check(place(every("9 AM–5 PM")), mon(22)))
    }

    @Test fun hoursPastMidnight() {
        val bar = place(every("6 PM–2 AM"))
        assertNull(check(bar, mon(0, 30)))
        assertEquals(Finding(Kind.CLOSES_SOON, 70, 120), check(bar, mon(0, 50)))
        assertNull(check(bar, mon(23, 50)))
        assertEquals(Finding(Kind.CLOSES_BEFORE_ARRIVAL, 130, 120), check(bar, mon(1, 50)))
    }

    @Test fun roundTheClockNeverClosesAtMidnight() {
        assertNull(check(place(every("Open 24 hours"), "Open 24 hours", true), mon(23, 30), etaMin = 50))
    }

    @Test fun aClosureTheWeekDoesNotShow() {
        assertEquals(Finding(Kind.CLOSED_NOW, 740), check(place(every("9 AM–5 PM"), "Closed", false), mon(12)))
    }

    @Test fun aStatusReadBeforeOpeningIsNotAClosure() {
        assertNull(check(place(every("9 AM–5 PM"), "Closed ⋅ Opens 9 AM", false), mon(9, 5)))
    }

    @Test fun hoursInAnotherLanguageFallBackToTheStatus() {
        val de = every("09:00–21:00").map { it.replace("Monday", "Montag") }
        assertEquals(Finding(Kind.CLOSES_SOON, 1230, 1260), check(place(de, "Geöffnet ⋅ Schließt um 21:00", true), mon(20, 10)))
        assertNull(check(place(de, "Geschlossen ⋅ Öffnet um 09:00", false), mon(8, 50)))
        assertEquals(Finding(Kind.CLOSED_NOW, 560), check(place(de, "Geschlossen ⋅ Öffnet um 09:00 Di", false), mon(9)))
    }

    @Test fun unknownHoursSayNothing() {
        assertNull(check(place(), mon(3)))
        assertNull(check(place(listOf("Tuesday: 9 AM–5 PM")), mon(3)))
    }

    @Test fun closureNotesBeatHours() {
        val open = place(every("Open 24 hours"))
        assertEquals(Kind.PERMANENTLY_CLOSED, check(open.copy(permanentlyClosed = true), mon(12))?.kind)
        assertEquals(Kind.TEMPORARILY_CLOSED, check(open.copy(temporarilyClosed = true), mon(12))?.kind)
    }
}
