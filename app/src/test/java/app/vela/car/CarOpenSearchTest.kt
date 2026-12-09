package app.vela.car

import app.vela.car.screen.CarOpenSearch
import app.vela.core.model.LatLng
import app.vela.core.model.Place
import app.vela.core.model.destinationPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CarOpenSearchTest {
    private val car = LatLng(38.5449, -121.7405) // downtown Davis
    private fun place(id: String, name: String, at: LatLng) = Place(id = id, name = name, location = at)
    private fun away(m: Double) = car.destinationPoint(m, 90.0)

    @Test fun nothingOfItsOwnAsksTheOpenSearch() {
        assertFalse(CarOpenSearch.answersAlone("coffee", car, emptyList()))
    }

    @Test fun aKindOfPlaceIsAnsweredByVelasOwnPlacesWhereverTheyAre() {
        assertTrue(CarOpenSearch.answersAlone("coffee", car, listOf(place("a", "Cafe", away(50_000.0)))))
    }

    @Test fun aNameIsAnsweredAloneOnlyNearTheCar() {
        assertTrue(CarOpenSearch.answersAlone("Temple Coffee Roasters", car, listOf(place("a", "Temple Coffee Roasters", away(800.0)))))
        assertFalse(CarOpenSearch.answersAlone("Temple Coffee Roasters", car, listOf(place("a", "Temple Coffee Roasters", away(4_000.0)))))
        assertFalse(CarOpenSearch.answersAlone("Temple Coffee Roasters", null, listOf(place("a", "Temple Coffee Roasters", away(800.0)))))
    }

    @Test fun anAddressAlwaysAsksTheOpenSearch() {
        assertFalse(CarOpenSearch.answersAlone("1451 W Covell Blvd, Davis, CA 95616", car, listOf(place("a", "1451 W Covell Blvd", away(100.0)))))
    }

    @Test fun anOpenRowThatIsOneOfVelasOwnIsDropped() {
        val own = listOf(place("a", "Temple Coffee", away(0.0)))
        val open = listOf(place("b", "temple coffee", away(60.0)), place("c", "Temple Coffee", away(500.0)), place("d", "Philz Coffee", away(30.0)))
        assertEquals(listOf("a", "c", "d"), CarOpenSearch.merge(own, open).map { it.id })
    }
}
