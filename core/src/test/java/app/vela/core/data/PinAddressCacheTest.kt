package app.vela.core.data

import app.vela.core.model.LatLng
import app.vela.core.model.Place
import app.vela.core.model.distanceTo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The phone's earlier reverse-geocode answers (SPEC 3.1, Reverse geocoding): one per ~10 m
 *  cell, kept 30 days, capped with the oldest out, and on disk. */
class PinAddressCacheTest {
    private var now = 1_000_000_000_000L
    private val day = 24L * 60 * 60 * 1000

    private fun file(): File = kotlin.io.path.createTempDirectory("vela-pins").toFile().apply { deleteOnExit() }
        .let { File(it, PinAddressCache.FILE_NAME) }

    private fun cache(f: File = file(), max: Int = PinAddressCache.MAX_ENTRIES) = PinAddressCache(f, clock = { now }, maxEntries = max)

    private val at = LatLng(37.78801, -122.40101)
    private val house = LatLng(37.7882, -122.401)

    private fun pin(p: LatLng, name: String = "55 New Montgomery St") =
        Place(id = "pin:${p.lat},${p.lng}", name = name, location = p, address = "$name, San Francisco, CA 94105", addressAt = house)

    @Test fun aKeptAnswerComesBackAsAPinAtTheAskedPoint() {
        val c = cache()
        assertNull(c.get(at))
        c.put(at, pin(at))
        val got = c.get(at)!!
        assertEquals("pin:37.78801,-122.40101", got.id)
        assertEquals("55 New Montgomery St", got.name)
        assertEquals("55 New Montgomery St, San Francisco, CA 94105", got.address)
        assertEquals(at, got.location)
        assertEquals(house, got.addressAt)
    }

    @Test fun anAnswerIsKeptThirtyDaysAndNoLonger() {
        val c = cache()
        c.put(at, pin(at))
        now += 29 * day
        assertNotNull(c.get(at))
        now += 2 * day
        assertNull(c.get(at))
    }

    @Test fun pointsThreeMetersApartShareAnEntryAndThirtyMetersApartDoNot() {
        val near = LatLng(37.78803, -122.40103)
        val far = LatLng(37.78828, -122.40101)
        assertTrue(at.distanceTo(near) in 2.0..4.0)
        assertTrue(at.distanceTo(far) in 28.0..32.0)
        assertEquals(PinAddressCache.keyOf(at), PinAddressCache.keyOf(near))
        assertNotEquals(PinAddressCache.keyOf(at), PinAddressCache.keyOf(far))
        val c = cache()
        c.put(at, pin(at))
        val shared = c.get(near)!!
        assertEquals("55 New Montgomery St", shared.name)
        assertEquals(near, shared.location)
        assertEquals("pin:37.78803,-122.40103", shared.id)
        assertNull(c.get(far))
    }

    @Test fun theOldestGoPastTheCap() {
        val c = cache(max = 3)
        val points = (0 until 4).map { LatLng(37.788 + it * 0.001, -122.401) }
        points.forEachIndexed { i, p -> now += 1_000; c.put(p, pin(p, "$i Market St")) }
        assertNull(c.get(points[0]))
        assertEquals(listOf("1 Market St", "2 Market St", "3 Market St"), points.drop(1).map { c.get(it)!!.name })
        // A newer answer for a kept cell makes it the newest.
        now += 1_000
        c.put(points[1], pin(points[1], "1 Market St"))
        val p4 = LatLng(37.792, -122.401)
        c.put(p4, pin(p4, "4 Market St"))
        assertNull(c.get(points[2]))
        assertNotNull(c.get(points[1]))
    }

    @Test fun answersOutliveTheProcessAndClearForgetsThemOnDisk() {
        val f = file()
        cache(f).put(at, pin(at))
        assertTrue(f.isFile)
        assertFalse(f.readText().contains("pin:"))
        val again = cache(f)
        assertEquals("55 New Montgomery St", again.get(at)!!.name)
        again.clear()
        assertNull(again.get(at))
        assertFalse(f.exists())
        assertNull(cache(f).get(at))
    }

    @Test fun anExpiredAnswerOnDiskIsNotRead() {
        val f = file()
        cache(f).put(at, pin(at))
        now += 31 * day
        assertNull(cache(f).get(at))
    }

    @Test fun aBrokenFileReadsAsEmpty() {
        val f = file()
        f.writeText("{not json")
        val c = cache(f)
        assertNull(c.get(at))
        c.put(at, pin(at))
        assertEquals("55 New Montgomery St", cache(f).get(at)!!.name)
    }

    @Test fun answersFromManyThreadsAreAllKept() {
        val c = cache()
        val points = (0 until 40).map { LatLng(37.70 + it * 0.001, -122.45) }
        points.map { p -> Thread { c.put(p, pin(p)) } }.onEach { it.start() }.forEach { it.join() }
        assertTrue(points.all { c.get(it) != null })
    }
}
