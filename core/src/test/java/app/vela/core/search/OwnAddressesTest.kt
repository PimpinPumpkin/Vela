package app.vela.core.search

import app.vela.core.data.OfflineAddressStore
import app.vela.core.model.LatLng
import app.vela.core.model.Place
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The phone's own addresses beside an online answer (SPEC 5.6). */
class OwnAddressesTest {
    private val davis = LatLng(38.5449, -121.7405)
    private val dover = LatLng(39.158, -75.524)
    private fun row(name: String, at: LatLng = davis, id: String = "addr:$name$at", address: String? = null) = Place(id = id, name = name, location = at, address = address)
    private val station = row("16th St. Mission", LatLng(37.765, -122.4197), "g:1", "2000 Mission St, San Francisco, CA 94110")

    @Test fun `a station's name never brings a street, near or far`() {
        val streets = listOf(row("West 16th Street", dover), row("12 16th Street"))
        for (q in listOf("16th St Mission BART station San Francisco", "16th St Mission station"))
            assertEquals(OwnAddresses.Rows(emptyList(), emptyList()), OwnAddresses.around(q, streets, listOf(station), davis))
    }

    @Test fun `a house number leads`() {
        val house = row("1451 West Covell Boulevard")
        val shop = row("Covell Cleaners", id = "g:2", address = "1451 W Covell Ct, Woodland, CA")
        assertEquals(listOf(house), OwnAddresses.around("1451 W Covell Blvd", listOf(house), listOf(shop), davis).lead)
    }

    @Test fun `a far house stays only when it is exact and nothing answered is the address`() {
        val far = row("123 Main Street", dover)
        val guess = row("123 Main Street", dover, id = OfflineAddressStore.APPROX_PREFIX + "1")
        val answered = row("123 Main St", id = "g:3", address = "123 Main St, Woodland, CA")
        assertEquals(listOf(far), OwnAddresses.around("123 Main St", listOf(far, guess), emptyList(), davis).lead)
        assertEquals(emptyList<Place>(), OwnAddresses.around("123 Main St", listOf(far, guess), listOf(answered), davis).lead)
    }

    @Test fun `a street typed whole is listed after the answer, unless the answer is it`() {
        val house = row("12 5th Street")
        val shop = row("Fifth Street Books", id = "g:4")
        assertEquals(OwnAddresses.Rows(emptyList(), listOf(house)), OwnAddresses.around("5th St", listOf(house), listOf(shop), davis))
        assertEquals(OwnAddresses.Rows(emptyList(), emptyList()), OwnAddresses.around("5th St", listOf(house), listOf(row("5th St", id = "g:5")), davis))
    }

    @Test fun `offline, a place with every typed word leads a street`() {
        val stop = row("16th Street / Mission", id = "poi:1")
        assertFalse(OfflineAddressStore.leads("16th St Mission", listOf(stop)))
        assertTrue(OfflineAddressStore.leads("16th St", listOf(row("Mission Bakery", id = "poi:2"))))
        assertTrue(OfflineAddressStore.leads("12 16th St", listOf(row("12 16th Street Cafe", id = "poi:3"))))
    }
}
