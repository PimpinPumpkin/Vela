package app.vela.core

import app.vela.core.config.TuneOverride
import app.vela.core.data.google.parse.PopularTimesParser
import app.vela.core.data.google.parse.SearchParser
import app.vela.core.model.LatLng
import app.vela.core.model.Place
import app.vela.core.model.destinationPoint
import app.vela.core.search.AddressBusinesses
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The businesses an address card lists "At this place" (SPEC 3.2). Fixture: 1451 W Covell Blvd,
 * Davis, where Google lists a supermarket and ten more businesses on the address.
 */
class AddressBusinessesTest {
    @After fun noOverride() {
        TuneOverride.reader = null
    }

    private val at = LatLng(38.5620909, -121.7664716)
    private val addressFid = "0x80852835284766b1:0x30060f0147440079"

    /** The autocomplete's address row: the street line as its name, the town as its address. */
    private val address = Place(id = "g:addr", name = "1451 W Covell Blvd", location = at, address = "Davis, CA 95616", featureId = addressFid)

    private fun biz(name: String, meters: Double, address: String? = null, fid: String? = "0x1:0x$name".lowercase().filter { it.isLetterOrDigit() || it == ':' }) =
        Place(id = "g:$name", name = name, location = at.destinationPoint(meters, 90.0), category = "Store", address = address, featureId = fid)

    @Test fun aBusinessCarryingTheAddressCountsAcrossItsLot() {
        val store = biz("Safeway", 180.0, "1451 W Covell Blvd, Davis, CA 95616")
        assertEquals(listOf(store), AddressBusinesses.inResults(address, listOf(store)))
        // The same address in another town does not.
        val far = biz("Safeway", 5_000.0, "1451 W Covell Blvd, Davis, CA 95616")
        assertEquals(emptyList<Place>(), AddressBusinesses.inResults(address, listOf(far)))
    }

    @Test fun anotherHouseNumberNeverCountsHoweverClose() {
        val neighbor = biz("Pizza", 15.0, "1441 W Covell Blvd, Davis, CA 95616")
        assertEquals(emptyList<Place>(), AddressBusinesses.inResults(address, listOf(neighbor)))
    }

    @Test fun aBusinessWithNoAddressCountsWithinSixtyMeters() {
        val near = biz("Bakery", 40.0)
        val past = biz("Florist", 90.0)
        assertEquals(listOf(near), AddressBusinesses.inResults(address, listOf(near, past)))
    }

    @Test fun neverTheAddressRowItselfNorAnotherAddress() {
        val same = address.copy(id = "g:other-copy")
        val otherHouse = Place(id = "g:place", name = "1451 Covell Place", location = at.destinationPoint(20.0, 0.0), address = "Davis, CA 95616")
        assertEquals(emptyList<Place>(), AddressBusinesses.inResults(address, listOf(address, same, otherHouse)))
    }

    @Test fun onlyForAHouseAddress() {
        val town = Place(id = "g:town", name = "Davis", location = at, address = "California")
        val store = biz("Safeway", 10.0)
        assertNull(AddressBusinesses.inResults(town, listOf(store)))
        assertNull(AddressBusinesses.inResults(store, listOf(biz("Bakery", 10.0))))
        // Google's own address node: the street line is the first part of its address.
        val node = Place(id = "g:node", name = "W Covell", location = at, address = "1451 W Covell Blvd, Davis, CA 95616")
        assertEquals(listOf(store), AddressBusinesses.inResults(node, listOf(store)))
    }

    @Test fun replyListBelongsToTheAddressAskedAbout() {
        val node = Place(id = "g:node", name = "1451 W Covell Blvd", location = at, address = "1451 W Covell Blvd, Davis, CA 95616", featureId = addressFid)
        val listed = listOf(biz("Safeway", 5.0), biz("Bakery", 8.0), address.copy(id = "g:self"))
        val got = AddressBusinesses.fromReply(addressFid, at, node, listed)
        assertEquals(listOf("Safeway", "Bakery"), got.map { it.name })
        assertEquals("1451 W Covell Blvd, Davis, CA 95616", got[0].address) // the node's address
        // Another address's reply, far away and under another id: nothing.
        val elsewhere = node.copy(featureId = "0x9:0x9", location = at.destinationPoint(500.0, 0.0))
        assertEquals(emptyList<Place>(), AddressBusinesses.fromReply(addressFid, at, elsewhere, listed))
        // No id to compare: the point decides.
        assertEquals(2, AddressBusinesses.fromReply(null, at, node.copy(featureId = null), listed).size)
        // A business's own reply is no address.
        assertEquals(emptyList<Place>(), AddressBusinesses.fromReply(addressFid, at, node.copy(category = "Grocery store"), listed))
    }

    @Test fun mergeKeepsGooglesOrderAndDropsRepeats() {
        val a = biz("Safeway", 5.0)
        val b = biz("Bakery", 8.0)
        val fromRows = a.copy(id = "g:row", address = "1451 W Covell Blvd")
        val extra = biz("Deli", 9.0)
        assertEquals(listOf("Safeway", "Bakery", "Deli"), AddressBusinesses.merge(listOf(a, b), listOf(fromRows, extra)).map { it.name })
        val many = (1..9).map { biz("Shop$it", it.toDouble()) }
        assertEquals(AddressBusinesses.MAX, AddressBusinesses.merge(many, emptyList()).size)
    }

    // ---- The reply ----

    private fun arr(size: Int, vararg at: Pair<Int, String>): String {
        val m = at.toMap()
        return (0 until size).joinToString(",", "[", "]") { m[it] ?: "null" }
    }

    private fun node(name: String, lat: Double, lng: Double, fid: String, category: String? = null, address: String? = null) = arr(
        40,
        9 to "[null,null,$lat,$lng]",
        10 to "\"$fid\"",
        11 to "\"$name\"",
        13 to (category?.let { "[\"$it\"]" } ?: "null"),
        39 to (address?.let { "\"$it\"" } ?: "null"),
    )

    /** An address reply as Google sends it: the address node at `single`, and at its `[68]` one
     *  list of business nodes. */
    private fun addressReply(list68: String): String {
        val single = arr(
            69,
            9 to "[null,null,${at.lat},${at.lng}]",
            10 to "\"$addressFid\"",
            11 to "\"1451 W Covell Blvd\"",
            39 to "\"1451 W Covell Blvd, Davis, CA 95616\"",
            68 to list68,
        )
        val z = arr(15, 14 to single)
        val x = arr(2, 1 to "[$z]")
        return "[$x]"
    }

    private val store = node("Safeway", 38.5620225, -121.7664783, "0xa:0x1", "Grocery store")
    private val bakery = node("Safeway Bakery", 38.5620909, -121.7664716, "0xa:0x2", "Bakery")
    private val locker = node("Amazon Locker", 38.562081, -121.766726, "0xa:0x3", "Shipping and mailing service")

    @Test fun readsEveryBusinessGoogleListsAtTheAddress() {
        val root = Json.parseToJsonElement(addressReply("[[$store,$bakery,$locker]]"))
        val here = SearchParser.atThisPlace(root)!!
        assertEquals("1451 W Covell Blvd", here.address!!.name)
        assertEquals(listOf("Safeway", "Safeway Bakery", "Amazon Locker"), here.places.map { it.name })
        // Enter still opens on the first, as before.
        assertEquals(listOf("Safeway"), SearchParser.parse("1451 W Covell Blvd, Davis, CA 95616", root).places.map { it.name })
        // One node per entry with other data beside it reads the same.
        val other = Json.parseToJsonElement(addressReply("[[$store,\"x\",7],[$bakery]]"))
        assertEquals(listOf("Safeway", "Safeway Bakery"), SearchParser.atThisPlace(other)!!.places.map { it.name })
        assertNull(SearchParser.atThisPlace(Json.parseToJsonElement(addressReply("[]"))))
    }

    @Test fun theDetailsReplyCarriesTheListForItsOwnAddressOnly() {
        val body = ")]}'\n" + addressReply("[[$store,$bakery]]")
        val d = PopularTimesParser.parse(body, addressFid, at = at)!!
        assertEquals(listOf("Safeway", "Safeway Bakery"), d.atThisPlace.map { it.name })
        assertTrue(d.atThisPlace.all { it.address == "1451 W Covell Blvd, Davis, CA 95616" })
        // Asked about another place, far off: the list is not its.
        assertNull(PopularTimesParser.parse(body, "0xb:0xb", at = at.destinationPoint(800.0, 0.0)))
        // The dial off: no list.
        TuneOverride.reader = { key -> if (key == "addressBusinesses") 0.0 else null }
        assertNull(PopularTimesParser.parse(body, addressFid, at = at))
    }
}
