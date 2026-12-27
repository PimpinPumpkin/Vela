package app.vela.core.search

import app.vela.core.model.LatLng
import app.vela.core.model.Place
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which recent places give way to a nearer branch while typing. */
class FarHistoryTest {
    private val davis = LatLng(38.5449, -121.7405)
    private fun p(name: String, address: String?, lat: Double, lng: Double) = Place(id = "$name$lat", name = name, location = LatLng(lat, lng), address = address)
    private val near = p("Starbucks", "1649 Research Blvd, Davis, CA 95618", 38.5443, -121.7290)
    private val farOne = p("Starbucks", "1430 Alhambra Blvd, Sacramento, CA 95816", 38.5716, -121.4668)

    @Test fun aFarBranchGivesWayToANearOne() = assertTrue(FarHistory.goesBelow(farOne, listOf(near), davis))

    @Test fun theBranchNearYouStays() = assertFalse(FarHistory.goesBelow(near, listOf(near), davis))

    @Test fun withNoBranchNearItStays() {
        assertFalse(FarHistory.goesBelow(farOne, emptyList(), davis))
        assertFalse(FarHistory.goesBelow(farOne, listOf(p("Peet's Coffee", "231 E St, Davis, CA", 38.5430, -121.7410)), davis))
        assertFalse(FarHistory.goesBelow(farOne, listOf(p("Starbucks", "1 K St, Sacramento, CA", 38.5800, -121.4900)), davis))
    }

    @Test fun aTownWithABusinesssNameStays() {
        val town = p("Paris", "France", 48.8566, 2.3522)
        assertFalse(FarHistory.goesBelow(town, listOf(p("Paris", "300 G St, Davis, CA", 38.5450, -121.7390)), davis))
    }

    @Test fun offAndWithNoPositionNothingMoves() {
        assertFalse(FarHistory.goesBelow(farOne, listOf(near), null))
        assertFalse(FarHistory.goesBelow(farOne, listOf(near), davis, 0.0))
    }
}
