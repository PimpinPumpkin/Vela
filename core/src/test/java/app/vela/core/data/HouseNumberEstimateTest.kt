package app.vela.core.data

import app.vela.core.data.OfflineAddressStore.AddrRow
import app.vela.core.data.OfflineAddressStore.StreetPt
import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The reverse answer of the address packs (`OfflineAddressStore.pickReverse`) on synthetic rows
 * in Davis: W Covell Blvd runs east to west through the origin, odd numbers on the north side,
 * even on the south, sampled every 120 m like a pack's centerline. Positions are meters east (x)
 * and north (y) of the origin.
 */
class HouseNumberEstimateTest {
    private val origin = LatLng(38.55, -121.75)
    private val mPerDeg = 6_371_000.0 * Math.PI / 180.0

    private fun m(x: Double, y: Double) = LatLng(
        origin.lat + y / mPerDeg,
        origin.lng + x / (mPerDeg * Math.cos(Math.toRadians(origin.lat))),
    )

    private fun house(n: String?, x: Double, y: Double, street: String? = COVELL, city: String? = "Davis"): AddrRow {
        val p = m(x, y)
        return AddrRow(n, street, city, p.lat, p.lng)
    }

    /** A centerline sampled every 120 m from ([x0], [y0]) to ([x1], [y1]), both ends kept. */
    private fun line(street: String, x0: Double, y0: Double, x1: Double, y1: Double): List<StreetPt> {
        val len = Math.hypot(x1 - x0, y1 - y0)
        val steps = Math.ceil(len / 120.0).toInt()
        return (0..steps).map { i ->
            val t = i.toDouble() / steps
            val p = m(x0 + t * (x1 - x0), y0 + t * (y1 - y0))
            StreetPt(street, p.lat, p.lng)
        }
    }

    private val covell = line(COVELL, -360.0, 0.0, 360.0, 0.0)

    /** Two houses a side, at [west] and [east] meters along the street, 22 m off the centerline. */
    private fun block(west: Double, east: Double) = listOf(
        house("1401", west, 22.0), house("1499", east, 22.0),
        house("1400", west, -22.0), house("1498", east, -22.0),
    )

    private fun ask(x: Double, y: Double, houses: List<AddrRow>, streets: List<StreetPt> = covell, estimate: Boolean = true) =
        OfflineAddressStore.pickReverse(m(x, y), houses, { streets }, estimate)

    @Test fun `a point mid-block between two mapped houses gets an estimated number`() {
        val hit = ask(20.0, 15.0, block(-100.0, 100.0))!!
        // 1401 + 0.6 x 98 = 1459.8, the north side's odd number nearest it.
        assertEquals("1459 W Covell Blvd", hit.street)
        assertEquals("1459 W Covell Blvd, Davis", hit.address)
        assertTrue(hit.estimate)
        assertFalse(hit.house)
        assertNull(hit.at)
    }

    @Test fun `each side keeps its own parity`() {
        assertEquals("1459 W Covell Blvd", ask(20.0, 15.0, block(-100.0, 100.0))!!.street)
        assertEquals("1458 W Covell Blvd", ask(20.0, -15.0, block(-100.0, 100.0))!!.street)
        // Only the south side mapped, all even: the north side takes the odd numbers.
        val south = listOf(house("1400", -100.0, -22.0), house("1498", 100.0, -22.0))
        assertEquals("1459 W Covell Blvd", ask(20.0, 15.0, south)!!.street)
        assertEquals("1458 W Covell Blvd", ask(20.0, -15.0, south)!!.street)
    }

    @Test fun `neighbors too far apart give no estimate`() {
        // 320 m apart: the street's name alone.
        val far = ask(0.0, 15.0, block(-160.0, 160.0))!!
        assertFalse(far.estimate)
        assertEquals("W Covell Blvd", far.street)
        // 280 m apart still blends.
        assertTrue(ask(0.0, 15.0, block(-140.0, 140.0))!!.estimate)
    }

    @Test fun `one neighbor gives no estimate`() {
        val west = listOf(
            house("1351", -200.0, 22.0), house("1401", -100.0, 22.0),
            house("1350", -200.0, -22.0), house("1400", -100.0, -22.0),
        )
        val hit = ask(20.0, 15.0, west)!!
        assertFalse(hit.estimate)
        assertEquals("W Covell Blvd", hit.street)
    }

    @Test fun `houses around a corner are never blended with another street's`() {
        // W Covell Blvd ends at Elm Way, which runs north to south 40 m east of the point. Covell's
        // houses are all west of the point, Elm Way's all east of it.
        val streets = line(COVELL, -360.0, 0.0, 60.0, 0.0) + line(ELM, 60.0, -360.0, 60.0, 360.0)
        val houses = listOf(
            house("1401", -200.0, 22.0), house("1451", -100.0, 22.0),
            house("1400", -200.0, -22.0), house("1450", -100.0, -22.0),
            house("501", 82.0, -100.0, ELM), house("599", 82.0, 100.0, ELM),
            house("500", 38.0, -150.0, ELM), house("598", 38.0, 150.0, ELM),
        )
        val hit = ask(20.0, 15.0, houses, streets)!!
        assertFalse(hit.estimate)
        assertEquals("W Covell Blvd", hit.street)
    }

    @Test fun `no estimate across an intersection`() {
        val houses = block(-130.0, 130.0)
        // 1401 + 170 / 260 x 98 = 1465.1.
        assertEquals("1465 W Covell Blvd", ask(40.0, 15.0, houses)!!.street)
        // Test Ave crosses between the two neighbors: each is on its own block.
        val crossed = ask(40.0, 15.0, houses, covell + line(TEST_AVE, 0.0, -360.0, 0.0, 360.0))!!
        assertFalse(crossed.estimate)
        // A cross street that ends at the far side of the street meets it all the same.
        val tee = ask(40.0, 15.0, houses, covell + line(TEST_AVE, 0.0, -10.0, 0.0, -360.0))!!
        assertFalse(tee.estimate)
    }

    @Test fun `numbers that run back past a neighbor are not blended`() {
        val houses = listOf(
            house("1301", -220.0, 22.0), house("1499", -100.0, 22.0), house("1401", 100.0, 22.0),
        )
        assertFalse(ask(20.0, 15.0, houses)!!.estimate)
    }

    @Test fun `a point far off the street or nearer another street gets no estimate`() {
        // 60 m north of the centerline.
        assertFalse(ask(20.0, 60.0, block(-100.0, 100.0))!!.estimate)
        // An alley named Elm Way 8 m north of the point, running beside the boulevard.
        val alley = covell + line(ELM, -360.0, 23.0, 360.0, 23.0)
        assertFalse(ask(20.0, 15.0, block(-100.0, 100.0), alley)!!.estimate)
    }

    @Test fun `a mapped house within 60 m wins exactly as before`() {
        val houses = block(-100.0, 100.0) + house("1455", 40.0, 22.0)
        for (estimate in listOf(true, false)) {
            val hit = ask(20.0, 15.0, houses, estimate = estimate)!!
            assertEquals("1455 W Covell Blvd", hit.street)
            assertEquals("1455 W Covell Blvd, Davis", hit.address)
            assertTrue(hit.house)
            assertFalse(hit.estimate)
            assertEquals(m(40.0, 22.0), hit.at)
        }
        // The street is not read when a house answers.
        var read = false
        OfflineAddressStore.pickReverse(m(20.0, 15.0), houses, { read = true; covell }, true)
        assertFalse(read)
    }

    @Test fun `the street lookup without estimates is unchanged`() {
        // A business's address (reverseGeocode) is never estimated.
        val hit = ask(20.0, 15.0, block(-100.0, 100.0), estimate = false)!!
        assertEquals("W Covell Blvd", hit.street)
        assertFalse(hit.estimate)
        // A row without a number within 60 m still answers as before; a dropped pin tries the
        // estimate first.
        val bare = block(-100.0, 100.0) + house(null, 30.0, 22.0)
        assertEquals("W Covell Blvd, Davis", ask(20.0, 15.0, bare, estimate = false)!!.address)
        assertEquals("1459 W Covell Blvd", ask(20.0, 15.0, bare)!!.street)
    }

    @Test fun `rounding keeps strictly between the neighbors and on the side's parity`() {
        assertEquals(1459, HouseNumberEstimate.round(1459.8, 1, 1402, 1498))
        assertEquals(1458, HouseNumberEstimate.round(1458.8, 0, 1401, 1497))
        assertEquals(1460, HouseNumberEstimate.round(1459.8, null, 1402, 1498))
        // 101 and 103: no odd number between them.
        assertNull(HouseNumberEstimate.round(102.0, 1, 102, 102))
        assertEquals(103, HouseNumberEstimate.round(101.2, 1, 102, 104))
        assertNull(HouseNumberEstimate.round(10.0, null, 11, 10))
    }

    @Test fun `only plain house numbers are blended`() {
        assertEquals(1451, HouseNumberEstimate.number("1451"))
        assertEquals(1451, HouseNumberEstimate.number("1451A"))
        assertEquals(1451, HouseNumberEstimate.number(" 1451 B "))
        assertNull(HouseNumberEstimate.number("1451-1453"))
        assertNull(HouseNumberEstimate.number("A12"))
        assertNull(HouseNumberEstimate.number(null))
    }

    private companion object {
        const val COVELL = "W Covell Blvd"
        const val ELM = "Elm Way"
        const val TEST_AVE = "Test Ave"
    }
}
