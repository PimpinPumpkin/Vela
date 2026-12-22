package app.vela.core.data

import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NearbyParkingTest {
    private val dest = LatLng(38.5799, -121.4944)

    private fun north(m: Double) = LatLng(dest.lat + m / 111_195.0, dest.lng)
    private fun lot(name: String?, m: Double, kind: ParkingKind = ParkingKind.LOT, fee: Boolean? = null, capacity: Int? = null) =
        ParkingLot(name, north(m), m, NearbyParking.walkMinutes(m), kind, capacity, fee)

    @Test
    fun `leaves out closed, customer, park-and-ride, street-side and nameless surface parking`() {
        fun parse(vararg tags: Pair<String, String>) = NearbyParking.parseLot(dest, tags.toMap(), dest)
        assertNull(parse("access" to "private", "name" to "Office Garage"))
        assertNull(parse("access" to "no"))
        assertNull(parse("access" to "customers", "name" to "Plaza Lot"))
        assertNull(parse("name" to "Plaza customer parking"))
        assertNull(parse("access" to "yes", "park_ride" to "yes", "fee" to "yes", "name" to "Station Lot"))
        assertNull(parse("fee" to "yes", "name" to "Light rail Park & Ride"))
        assertNull(parse("parking" to "surface", "fee" to "no"))
        assertNull(parse("parking" to "street_side", "name" to "K Street"))
    }

    @Test
    fun `reads what the map says about a garage`() {
        val g = NearbyParking.parseLot(
            north(200.0),
            mapOf("name" to "Capitol Garage", "parking" to "multi-storey", "capacity" to "350", "fee" to "yes"),
            dest,
        )!!
        assertEquals("Capitol Garage", g.name)
        assertEquals(ParkingKind.GARAGE, g.kind)
        assertEquals(350, g.capacity)
        assertEquals(true, g.fee)
        assertEquals(3, g.walkMinutes)
        // A garage with no name stays, and so does a paid lot; the name of who runs it stands in.
        assertNull(NearbyParking.parseLot(dest, mapOf("parking" to "underground"), dest)!!.name)
        assertEquals("City of Sacramento", NearbyParking.parseLot(dest, mapOf("operator" to "City of Sacramento"), dest)!!.name)
    }

    @Test
    fun `lists only where there is parking for visitors`() {
        assertEquals(1, NearbyParking.rank(listOf(lot("Downtown Lot", 160.0, fee = true))).size)
        assertEquals(1, NearbyParking.rank(listOf(lot(null, 160.0, ParkingKind.GARAGE))).size)
        assertEquals(2, NearbyParking.rank(listOf(lot("Lot A", 100.0), lot("Lot B", 300.0))).size)
        assertTrue(NearbyParking.rank(listOf(lot("Plaza Lot", 160.0, fee = false))).isEmpty())
        assertTrue(NearbyParking.rank(listOf(lot("Downtown Lot", 500.0, fee = true))).isEmpty())
        assertTrue(NearbyParking.rank(emptyList()).isEmpty())
    }

    @Test
    fun `puts a big garage with a name before a nearer nameless lot, and each car park once`() {
        val out = NearbyParking.rank(
            listOf(
                lot(null, 60.0, fee = true),
                lot("Capitol Garage", 200.0, ParkingKind.GARAGE, true, 350),
                lot("capitol garage", 290.0, ParkingKind.GARAGE, true),
                lot(null, 180.0, ParkingKind.GARAGE),
            ),
        )
        assertEquals(listOf("Capitol Garage", null), out.map { it.name })
        assertEquals(NearbyParking.MOST_LOTS, NearbyParking.rank((1..20).map { lot("Lot $it", 20.0 * it + 36.0 * it, fee = true) }).size)
    }

    @Test
    fun `the query asks around the point and the cache is by place`() {
        val q = NearbyParking.query(dest)
        assertTrue(q.contains("(around:550,38.5799,-121.4944)"))
        assertTrue(q.contains("street_side"))
        assertFalse(q.contains("\n"))
        assertEquals(NearbyParking.cacheKey(dest), NearbyParking.cacheKey(LatLng(38.57992, -121.49441)))
        assertNotEquals(NearbyParking.cacheKey(dest), NearbyParking.cacheKey(north(200.0)))
    }
}
