package app.vela.core.data.google

import app.vela.core.data.google.parse.SearchParser
import app.vela.core.model.LatLng
import app.vela.core.search.UnlocatedPlaces
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A business that hides its address (Place.locationHidden): Google's point for it is a stand-in. */
class UnlocatedPlacesTest {
    @After fun reset() = UnlocatedPlaces.clear()

    private val davis = LatLng(38.5449, -121.7405)

    /** A focused place node: [9] the point, [11] the name, [13] the category, [39] the address,
     *  [178] the phone, [7] the website, [243] the country. */
    private fun node(name: String, lat: Double, lng: Double, category: String, address: String? = null, phone: String? = null, website: String? = null, country: String? = null): String {
        val cells = MutableList(260) { "null" }
        cells[9] = "[null,null,$lat,$lng]"; cells[10] = "\"0x1:0x$name\"".replace(" ", ""); cells[11] = "\"$name\""; cells[13] = "[\"$category\"]"
        address?.let { cells[39] = "\"$it\"" }
        phone?.let { cells[178] = "[[\"$it\"]]" }
        website?.let { cells[7] = "[\"$it\"]" }
        country?.let { cells[243] = "\"$it\"" }
        return cells.joinToString(",", "[", "]")
    }
    private fun root(focus: String) = Json.parseToJsonElement("[[null,[[" + List(14) { "null" }.joinToString(",") + ",$focus]]]]")

    @Test fun `a business with no address and no country is set aside with no distance`() {
        // Google's stand-in point for it sat 600 km out at sea.
        val r = SearchParser.parse("acme upholstery", root(node("Acme Upholstery", 44.0, -129.0, "Auto upholsterer", phone = "(530) 555-0100", website = "http://example.com/")), davis)
        assertTrue(r.places.isEmpty())
        assertNull(r.focus)
        val p = r.unlocated.single()
        assertTrue(p.locationHidden)
        assertNull(p.distanceMeters)
        assertEquals("(530) 555-0100", p.phone)
    }

    @Test fun `an ocean, a lake and a business with an address keep their point`() {
        // An ocean has no address and no country, but no phone or website either.
        assertEquals(1, SearchParser.parse("pacific ocean", root(node("Pacific Ocean", 0.0, -160.0, "Ocean")), davis).places.size)
        // A lake has no address but a country.
        assertEquals(1, SearchParser.parse("lake tahoe", root(node("Lake Tahoe", 39.09, -120.04, "Lake", country = "US")), davis).places.size)
        // A business with its address, and one with its country only.
        val shop = SearchParser.parse("acme", root(node("Acme", 38.55, -121.74, "Grocery store", address = "620 G St, Davis, CA 95616", phone = "(530) 555-0101", country = "US")), davis)
        assertEquals(1, shop.places.size)
        assertFalse(shop.places[0].locationHidden)
        assertEquals(1, SearchParser.parse("acme", root(node("Acme", 38.55, -121.74, "Grocery store", phone = "(530) 555-0101", country = "US")), davis).places.size)
    }

    @Test fun `a later copy of the same place without the flag is still known`() {
        val p = SearchParser.parse("acme upholstery", root(node("Acme Upholstery", 44.0, -129.0, "Auto upholsterer", phone = "(530) 555-0100")), davis).unlocated.single()
        UnlocatedPlaces.note(p)
        // Its details come back as a new place with the same Google id and no flag.
        assertTrue(UnlocatedPlaces.has(p.copy(locationHidden = false)))
        assertTrue(UnlocatedPlaces.has(p.featureId))
        assertFalse(UnlocatedPlaces.has("0x9:0x9"))
    }
}
