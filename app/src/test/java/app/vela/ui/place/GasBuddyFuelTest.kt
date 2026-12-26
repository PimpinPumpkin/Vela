package app.vela.ui.place

import app.vela.core.fuel.FuelGrade
import app.vela.core.fuel.FuelStation
import app.vela.core.fuel.FuelUnit
import app.vela.core.model.LatLng
import app.vela.core.model.Place
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class GasBuddyFuelTest {
    private fun grade(name: String, price: Double, posted: Long? = null) =
        FuelGrade(name, price, FuelUnit.PER_GALLON, "USD", price, "dollars_per_gallon", posted)

    private val here = LatLng(38.5449, -121.7405)
    private val station = FuelStation(
        "1", "Maple Fuel", "Maple Fuel", "100 Main St, Davis, CA 95616", here, "US",
        listOf(grade("Diesel", 4.999, 1_000), grade("Premium", 4.39, 5_000), grade("Regular", 3.599, 3_000), grade("Midgrade", 3.9)),
    )
    private fun place(name: String = "Maple Fuel", category: String? = "Gas station", fuelPrice: String? = null) =
        Place("p", name, here, category, address = "100 Main St, Davis, CA 95616", fuelPrice = fuelPrice)

    @Test fun priceTextRoundsToTwoDecimalsLikeGoogle() {
        assertEquals("$3.60", GasBuddyFuel.priceText(grade("Regular", 3.599)))
        assertEquals("$4.39", GasBuddyFuel.priceText(grade("Premium", 4.39)))
    }

    @Test fun cellsListEveryGradeUsualFourFirst() {
        assertEquals(listOf("Regular", "Midgrade", "Premium", "Diesel"), GasBuddyFuel.cells(station).map { it.grade })
        assertEquals("$3.60", GasBuddyFuel.cells(station).first().price)
    }

    @Test fun newestPostedIsTheLatestReport() {
        assertEquals(5_000L, GasBuddyFuel.newestPosted(station))
        assertNull(GasBuddyFuel.newestPosted(station.copy(grades = listOf(grade("Regular", 3.5)))))
    }

    @Test fun withStationWritesItAsGoogleDoes() {
        val p = GasBuddyFuel.withStation(place(), station)
        assertEquals("$3.60/Regular", p.fuelPrice)
    }

    @Test fun gasStationsAreNotEvChargers() {
        assertTrue(GasBuddyFuel.isGasStation(place("Maple Fuel", "Gas station")))
        assertFalse(GasBuddyFuel.isGasStation(place("Volt", "EV charging station")))
        assertFalse(GasBuddyFuel.isGasStation(place("Cafe", "Coffee shop")))
    }

    @Test fun gasListNeedsHalfFuelPlaces() {
        assertTrue(GasBuddyFuel.isGasList(listOf(place(), place(), place("Cafe", "Coffee shop"))))
        assertFalse(GasBuddyFuel.isGasList(listOf(place(), place("Cafe", "Coffee shop"), place("Bar", "Bar"))))
        assertFalse(GasBuddyFuel.isGasList(emptyList()))
    }

    @Test fun pricedFillsOnlyMatchedGasPlacesWithoutAPrice() {
        val cafe = place("Cafe", "Coffee shop")
        val own = place(fuelPrice = "$9.99/Regular")
        val far = place("Elsewhere Fuel")
        val out = GasBuddyFuel.priced(listOf(place(), cafe, own, far), listOf(station))
        assertEquals("$3.60/Regular", out[0].fuelPrice)
        assertNull(out[1].fuelPrice)
        assertEquals("$9.99/Regular", out[2].fuelPrice)
        assertNull(out[3].fuelPrice)
    }

    @Test fun pricedReturnsTheSameListWhenNothingMatched() {
        val list = listOf(place("Elsewhere Fuel"))
        assertSame(list, GasBuddyFuel.priced(list, listOf(station)))
    }

    @Test fun gatesNeedToggleOnlineAndNoLowData() {
        GasBuddyFuel.on.value = true
        assertTrue(GasBuddyFuel.allowed(offline = false, lowData = false))
        assertFalse(GasBuddyFuel.allowed(offline = true, lowData = false))
        assertFalse(GasBuddyFuel.allowed(offline = false, lowData = true))
        GasBuddyFuel.on.value = false
        assertFalse(GasBuddyFuel.allowed(offline = false, lowData = false))
        GasBuddyFuel.on.value = true
    }
}
