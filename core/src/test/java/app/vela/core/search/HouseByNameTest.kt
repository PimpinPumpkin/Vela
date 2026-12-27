package app.vela.core.search

import app.vela.core.model.LatLng
import app.vela.core.model.Place
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Google's answers over Belgrade, Sacramento and San Francisco (2026-12-27, issue #1210). */
class HouseByNameTest {
    private val belgrade = LatLng(44.8125, 20.4612)
    private val town = "Belgrade, Serbia"
    private fun p(name: String, address: String? = null, at: LatLng = belgrade, rating: Double? = null, phone: String? = null) =
        Place(id = "$name@$at", name = name, location = at, address = address, rating = rating, phone = phone)

    @Test fun `a street and a number are a house when no business is called that`() {
        assertTrue(HouseByName.asked("Nehruova 51", listOf(p("CITYLAB LABORATORIJA", rating = 4.2))))
        assertTrue(HouseByName.asked("Graben 21", listOf(p("Erste Bank - Graben", rating = 3.3))))
        assertTrue(HouseByName.asked("Kralja Petra I 17", listOf(p("Kralja Petra I 17", "Jakeš 74470, Bosnia and Herzegovina"))))
        assertFalse(HouseByName.asked("Motel 6", listOf(p("Motel 6 West Sacramento, CA", rating = 3.8, phone = "1"))))
        assertFalse(HouseByName.asked("Phillips 66", listOf(p("Phillips 66", phone = "1"))))
        assertFalse(HouseByName.asked("pier 39", listOf(p("PIER 39", rating = 4.6))))
        assertFalse(HouseByName.asked("Studio 54, New York", listOf(p("Studio 54", rating = 4.6))))
        // No number, a number first, and a street word are not this rule's.
        for (q in listOf("Nehruova", "51 Nehruova", "Hauptstraße 42", "starbucks")) assertFalse(q, HouseByName.asked(q, emptyList()))
    }

    @Test fun `the house's own row`() {
        assertTrue(HouseByName.matches("Nehruova 51", "Nehruova 51", town))
        assertTrue(HouseByName.matches("Нехруова 51", "Нехруова 51", town))
        assertTrue(HouseByName.matches("kneza milosa 12", "Kneza Miloša 12", town))
        assertTrue(HouseByName.matches("Nehruova 51, Beograd", "Nehruova 51", town))
        assertFalse(HouseByName.matches("Nehruova 51", "Nehruova 51a", town))
        assertFalse(HouseByName.matches("Kralja Petra I 17", "Kralja Petra 17", town))
        assertFalse(HouseByName.matches("Kralja Petra I 17", "Kralja Petra I Karađorđevića 17", "Nova Pazova, Serbia"))
        assertFalse(HouseByName.matches("Nehruova 51", "Daily Express doo", "Nehruova, Belgrade, Serbia"))
        assertFalse(HouseByName.matches("Graben 21", "Grabengasse 21", "Leopoldsdorf, Austria"))
    }

    @Test fun `Serbian in either alphabet`() {
        assertTrue(HouseByName.matches("Кнеза Милоша 12", "Kneza Miloša 12", "Beograd 11000, Serbia"))
        assertTrue(HouseByName.matches("Kneza Miloša 12", "Кнеза Милоша 12", town))
        assertFalse(HouseByName.matches("Кнеза Милоша 12", "Kneza Miloša 14", town))
    }

    @Test fun `far houses need a town, and one the results hold is not added again`() {
        val here = p("Нехруова 51", town)
        val far = p("Нехруова 51", "Vranje, Serbia", LatLng(42.55, 21.90))
        val abroad = p("Nehruova 51", "Elsewhere", LatLng(30.0, 20.0))
        val other = p("Daily Express doo", "Nehruova, Belgrade, Serbia")
        assertEquals(listOf(here, far), HouseByName.pick("Nehruova 51", listOf(here, other, far, abroad), emptyList(), belgrade))
        assertEquals(listOf(here, far, abroad), HouseByName.pick("Nehruova 51, Beograd", listOf(here, far, abroad), emptyList(), belgrade))
        assertEquals(listOf(far), HouseByName.pick("Nehruova 51", listOf(here, far), listOf(p("Nehruova 51", "Beograd 11000, Serbia")), belgrade))
    }
}
