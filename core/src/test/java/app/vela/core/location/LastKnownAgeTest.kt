package app.vela.core.location

import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Pins the rule that keeps a days-old fix from another city out of "your location". */
class LastKnownAgeTest {
    private val oldCity = LatLng(35.5604, -97.6478)
    private val here = LatLng(39.74, -104.99)
    private val max = LastKnownAge.FRESH_MS

    @Test fun threeDayOldFixIsNotFresh() {
        assertNull(LastKnownAge.freshest(listOf(LastKnownAge.Candidate(oldCity, 3 * 86_400_000L)), max))
    }

    @Test fun recentFixIsFresh() {
        assertEquals(here, LastKnownAge.freshest(listOf(LastKnownAge.Candidate(here, 30_000L)), max))
    }

    @Test fun youngestFreshWins() {
        val c = listOf(LastKnownAge.Candidate(oldCity, 200_000L), LastKnownAge.Candidate(here, 10_000L))
        assertEquals(here, LastKnownAge.freshest(c, max))
    }

    @Test fun staleCandidateNeverBeatsAFreshOne() {
        val c = listOf(LastKnownAge.Candidate(oldCity, 2 * 86_400_000L), LastKnownAge.Candidate(here, 60_000L))
        assertEquals(here, LastKnownAge.freshest(c, max))
    }

    @Test fun unknownOrFutureAgeIsNotFresh() {
        assertNull(LastKnownAge.freshest(listOf(LastKnownAge.Candidate(oldCity, null)), max))
        assertNull(LastKnownAge.freshest(listOf(LastKnownAge.Candidate(oldCity, -5_000L)), max))
    }

    @Test fun boundaryIsInclusive() {
        assertEquals(oldCity, LastKnownAge.freshest(listOf(LastKnownAge.Candidate(oldCity, max)), max))
        assertNull(LastKnownAge.freshest(listOf(LastKnownAge.Candidate(oldCity, max + 1)), max))
    }
}
