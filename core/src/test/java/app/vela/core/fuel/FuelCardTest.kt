package app.vela.core.fuel

import app.vela.core.model.LatLng
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FuelCardTest {
    private val now = 10L * 24 * 3_600_000
    private val hour = 3_600_000L

    private fun grade(name: String, price: Double, postedAgoMs: Long? = null, currency: String = "USD") =
        FuelGrade(name, price, FuelUnit.PER_GALLON, currency, price, "dollars_per_gallon", postedAgoMs?.let { now - it })

    private fun station(vararg g: FuelGrade) = FuelStation("1", "Maple Fuel", null, null, LatLng(38.54, -121.74), "US", g.toList())

    @Test fun amountWritesTheDollarSignAndTwoDecimals() {
        assertEquals("$1.30", FuelCard.amount("CA$1.30"))
        assertEquals("$1.30", FuelCard.amount("$1.299"))
        assertEquals("$5.50", FuelCard.amount("$5.5"))
        assertEquals("$4.60", FuelCard.amount("US$4.599"))
        assertEquals("$5.34", FuelCard.amount(" $5.34 "))
        assertEquals("Diesel gas", FuelCard.amount("Diesel gas"))
    }

    @Test fun gasBuddyGradesRoundLikeGoogle() {
        assertEquals("$1.30", FuelCard.amount(grade("Regular", 1.299, currency = "CAD")))
        assertEquals("$3.60", FuelCard.amount(grade("Regular", 3.599)))
        assertEquals("$1.77", FuelCard.amount(grade("Diesel", 1.769, currency = "CAD")))
    }

    @Test fun leadKeepsTheGradeAfterTheSlash() {
        assertEquals("$1.30/Regular", FuelCard.lead("CA$1.30/Regular"))
        assertEquals("$5.34/Regular", FuelCard.lead("$5.34/Regular"))
        assertEquals("$2.27", FuelCard.lead("CA$2.27"))
        assertNull(FuelCard.lead(" "))
    }

    /** A saved Google reply (Davis): the place node's slot 88 holds ONE price string, in the list reply
     *  and in the single-place reply alike, so Google's side of the card is one grade and the other three come from GasBuddy. */
    @Test fun googleReplyCarriesOneGrade() {
        val slot = Json.parseToJsonElement(fuelFixture("google_slot88_davis.json")).jsonArray
        val google = FuelCard.pricesOf(slot[0].jsonPrimitive.content)
        assertEquals(listOf(FuelPrice("Regular", "$5.34")), google)
        val cells = FuelCard.cells(
            google,
            station(grade("Regular", 5.299), grade("Midgrade", 5.499), grade("Premium", 5.699), grade("Diesel", 5.999)),
            now,
        )
        assertEquals(listOf("Regular", "Midgrade", "Premium", "Diesel"), cells.map { it.grade })
        assertEquals(listOf("$5.34", "$5.50", "$5.70", "$6.00"), cells.map { it.price })
    }

    @Test fun googleValueWinsForEveryGradeItGives() {
        val cells = FuelCard.cells(
            listOf(FuelPrice("Regular", "CA$1.30"), FuelPrice("Diesel", "CA$2.27")),
            station(grade("Regular", 1.299, currency = "CAD"), grade("Diesel", 1.769, currency = "CAD"), grade("Premium", 1.549, currency = "CAD")),
            now,
        )
        assertEquals(listOf("Regular" to "$1.30", "Premium" to "$1.55", "Diesel" to "$2.27"), cells.map { it.grade to it.price })
    }

    @Test fun gasBuddyOnlyStarsGradesOlderThanADay() {
        val cells = FuelCard.cells(
            emptyList(),
            station(grade("Regular", 3.5, 23 * hour), grade("Diesel", 3.9, 25 * hour), grade("Premium", 4.1)),
            now,
        )
        assertEquals(listOf("Regular" to false, "Premium" to false, "Diesel" to true), cells.map { it.grade to it.stale })
    }

    @Test fun googleGradesAreNeverStarred() {
        assertFalse(FuelCard.cells(listOf(FuelPrice("Regular", "$1.30")), null, now).single().stale)
    }

    @Test fun aBareGoogleAmountKeepsGasBuddysRegularOut() {
        val cells = FuelCard.cells(listOf(FuelPrice(null, "$3.49")), station(grade("Regular", 3.6), grade("Diesel", 4.0)), now)
        assertEquals(listOf(null to "$3.49", "Diesel" to "$4.00"), cells.map { it.grade to it.price })
    }

    @Test fun cardHoldsFourColumnsInGoogleOrder() {
        val cells = FuelCard.cells(
            listOf(FuelPrice("Diesel", "$4.00")),
            station(grade("E85", 2.0), grade("Premium", 4.4), grade("Midgrade", 4.1), grade("Regular", 3.7), grade("UNL88", 3.5)),
            now,
        )
        assertEquals(4, cells.size)
        assertEquals(listOf("Regular", "Midgrade", "Premium", "Diesel"), cells.map { it.grade })
        assertTrue(cells.none { it.price.isBlank() })
    }

    @Test fun nothingAtAllIsAnEmptyCard() {
        assertTrue(FuelCard.cells(emptyList(), null, now).isEmpty())
        assertTrue(FuelCard.cells(listOf(FuelPrice("Regular", " ")), station(), now).isEmpty())
    }
}
