package app.vela.core.area

import app.vela.core.model.LatLng
import app.vela.core.model.Place
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AreaContextTest {
    @Test fun addressTailDropsStreetAndZip() {
        assertEquals("Pittsburgh, PA, USA", AreaContext.fromAddress("1 Main St, Pittsburgh, PA 15212, USA"))
        assertEquals("Richmond, VA, USA", AreaContext.fromAddress("Richmond, VA 23220, USA"))
        assertEquals("Wellington, New Zealand", AreaContext.fromAddress("12 Some Rd, Wellington 6011, New Zealand"))
        assertEquals("Wellington, New Zealand", AreaContext.fromAddress("Wellington, Wellington, New Zealand"))
        assertNull(AreaContext.fromAddress("Paris"))
        assertNull(AreaContext.fromAddress(null))
    }

    @Test fun answerFarFromTheTapIsDropped() {
        val tap = LatLng(40.455, -80.03)
        assertTrue(AreaContext.verified(AreaKind.NEIGHBORHOOD, tap, LatLng(40.44, -80.0)))
        assertFalse(AreaContext.verified(AreaKind.NEIGHBORHOOD, tap, LatLng(53.48, -2.24)))
        assertFalse(AreaContext.verified(AreaKind.CITY, tap, LatLng(39.0, -77.0)))
        assertTrue(AreaContext.verified(AreaKind.CITY, tap, null))
    }

    private fun dest(label: String, desc: String) = TravelWhenToVisit.Destination(label, label.substringBefore(','), desc, "/m/x")

    @Test fun sameNamedCityOfAnotherStateIsNotPicked() {
        val w = TravelWhenToVisit.whereIs("Manchester", "Pittsburgh, PA, USA", LatLng(40.455, -80.03))
        val nh = dest("Manchester, New Hampshire, United States", "City in New Hampshire, United States")
        val uk = dest("Manchester, United Kingdom", "City in England")
        assertNull(TravelWhenToVisit.pick(listOf(uk, nh), w))
        val pa = dest("Manchester, Pennsylvania, United States", "Borough in Pennsylvania")
        assertEquals(pa, TravelWhenToVisit.pick(listOf(nh, pa), w))
    }

    @Test fun regionUnknownKeepsTheOldFirstPick() {
        val w = TravelWhenToVisit.whereIs("Paris", null, LatLng(33.66, -95.55))
        val tx = dest("Paris, Texas, United States", "City in Texas")
        assertEquals(tx, TravelWhenToVisit.pick(listOf(tx), w))
    }

    @Test fun qualifiedNameChain() {
        assertEquals("Manchester, Pittsburgh, Pennsylvania, United States",
            TravelWhenToVisit.qualifiedName("Manchester", "Pittsburgh, PA, USA", LatLng(40.455, -80.03)))
        assertEquals("Brooklyn, Wellington, New Zealand",
            TravelWhenToVisit.qualifiedName("Brooklyn", "Wellington, New Zealand", LatLng(-41.3, 174.76)))
    }
}
