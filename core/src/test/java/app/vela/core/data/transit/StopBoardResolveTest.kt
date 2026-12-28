package app.vela.core.data.transit

import app.vela.core.model.LatLng
import app.vela.core.model.Place
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The icon-tap resolve rule: a Google listing counts as the open-feed stop
 * only for a transit kind within 80 m with a name overlap; the cache key and
 * the wire time-zone extraction. Davis / Sacramento fixtures only.
 */
class StopBoardResolveTest {

    // Memorial Union, Davis (unitrans hub area).
    private val davis = LatLng(38.5449, -121.7405)
    // Tower Bridge, Sacramento (for far-away negatives).
    private val sacramento = LatLng(38.5816, -121.4945)

    private fun listing(
        name: String,
        at: LatLng = davis,
        category: String? = "Bus stop",
        closed: Boolean = false,
        fid: String = "0x80859a30:0xdeadbeef",
    ) = Place(id = "g:$name", name = name, location = at, category = category, permanentlyClosed = closed, featureId = fid)

    // -- cache key -----------------------------------------------------------

    @Test
    fun `cache key trims but keeps ids distinct`() {
        assertEquals("abc-123", StopBoardResolve.cacheKey("  abc-123 "))
        assertFalse(StopBoardResolve.cacheKey("a") == StopBoardResolve.cacheKey("b"))
        assertEquals("", StopBoardResolve.cacheKey("   "))
    }

    // -- ref freshness -------------------------------------------------------

    @Test
    fun `refs live 30 days, not from the future`() {
        val now = 1_800_000_000_000L
        val day = 24L * 3600L * 1000L
        assertTrue(StopBoardResolve.refFresh(now, now))
        assertTrue(StopBoardResolve.refFresh(now - 29 * day, now))
        assertFalse(StopBoardResolve.refFresh(now - 31 * day, now))
        assertFalse(StopBoardResolve.refFresh(now + 1000L, now))
    }

    // -- kind gate -----------------------------------------------------------

    @Test
    fun `transit kinds pass, businesses and junctions do not`() {
        for (kind in listOf("Bus stop", "Transit station", "Train station", "Subway station", "Ferry terminal", "Light rail station")) {
            assertTrue(kind, StopBoardResolve.isTransitKind(kind))
        }
        for (kind in listOf(null, "", "Restaurant", "Gas station", "Fire station", "EV charging station", "Intersection", "Hotel")) {
            assertFalse(kind ?: "null", StopBoardResolve.isTransitKind(kind))
        }
    }

    // -- distance gate -------------------------------------------------------

    @Test
    fun `same spot accepts, 500 m rejects`() {
        assertTrue(StopBoardResolve.accept("Memorial Union", davis.lat, davis.lng, listing("Memorial Union")))
        assertFalse(StopBoardResolve.accept("Memorial Union", davis.lat, davis.lng, listing("Memorial Union", at = sacramento)))
    }

    @Test
    fun `79 m accepts, 81 m rejects`() {
        val near = LatLng(davis.lat + 79.0 / 111_320.0, davis.lng)
        val far = LatLng(davis.lat + 81.0 / 111_320.0, davis.lng)
        assertTrue(StopBoardResolve.accept("Memorial Union", davis.lat, davis.lng, listing("Memorial Union", at = near)))
        assertFalse(StopBoardResolve.accept("Memorial Union", davis.lat, davis.lng, listing("Memorial Union", at = far)))
    }

    // -- name overlap --------------------------------------------------------

    @Test
    fun `reordered cross streets overlap`() {
        assertTrue(StopBoardResolve.nameOverlaps("Covell Blvd & Anderson Rd", "Anderson Rd / Covell Blvd"))
    }

    @Test
    fun `unrelated names do not overlap`() {
        assertFalse(StopBoardResolve.nameOverlaps("E 5th St & B St", "Davis Farmers Market"))
        assertFalse(StopBoardResolve.nameOverlaps("Memorial Union", "Silo Depot"))
    }

    @Test
    fun `generic-only names never overlap`() {
        assertFalse(StopBoardResolve.nameOverlaps("Bus stop", "Bus Stop"))
        assertFalse(StopBoardResolve.nameOverlaps("Memorial Union", null))
        assertFalse(StopBoardResolve.nameOverlaps(null, "Memorial Union"))
        assertFalse(StopBoardResolve.nameOverlaps("", ""))
    }

    // -- accept together -----------------------------------------------------

    @Test
    fun `wrong kind or far listing rejected even with the same name`() {
        assertFalse(StopBoardResolve.accept("Memorial Union", davis.lat, davis.lng, listing("Memorial Union", category = "Gas station")))
        assertFalse(StopBoardResolve.accept("Memorial Union", davis.lat, davis.lng, listing("Memorial Union", at = sacramento)))
        assertFalse(StopBoardResolve.accept("Memorial Union", davis.lat, davis.lng, listing("Silo Depot")))
    }

    // -- pick ----------------------------------------------------------------

    @Test
    fun `pick takes the nearest accepting live listing`() {
        val farStop = listing("Memorial Union", at = LatLng(davis.lat + 50.0 / 111_320.0, davis.lng))
        val nearStop = listing("Memorial Union", at = LatLng(davis.lat + 10.0 / 111_320.0, davis.lng))
        val closed = listing("Memorial Union", closed = true)
        val shop = listing("Memorial Union", category = "Coffee shop")
        val got = StopBoardResolve.pick(listOf(farStop, shop, closed, nearStop), "Memorial Union", davis.lat, davis.lng)
        assertEquals(nearStop, got)
    }

    @Test
    fun `pick misses rather than taking a wrong stop`() {
        assertNull(StopBoardResolve.pick(emptyList(), "Memorial Union", davis.lat, davis.lng))
        assertNull(
            StopBoardResolve.pick(
                listOf(listing("Memorial Union", at = sacramento), listing("Silo Depot")),
                "Memorial Union", davis.lat, davis.lng,
            ),
        )
    }

    // -- constants -----------------------------------------------------------

    @Test
    fun `resolve window and radius are the specified bounds`() {
        assertEquals(150.0, StopBoardResolve.SEARCH_SPAN_M, 0.0)
        assertEquals(80.0, StopBoardResolve.ACCEPT_RADIUS_M, 0.0)
    }

    // -- wire zone -----------------------------------------------------------

    @Test
    fun `board zone is the first non-blank wire tz`() {
        fun t(tz: String?) = Transitous.StopTime(place = Transitous.StPlace(tz = tz))
        assertEquals("America/Los_Angeles", StopBoardResolve.boardZoneId(listOf(t(null), t(""), t("America/Los_Angeles"), t("Europe/London"))))
        assertNull(StopBoardResolve.boardZoneId(listOf(t(null), t("  "))))
        assertNull(StopBoardResolve.boardZoneId(emptyList()))
    }

    @Test
    fun `a board's wire zone is learned for the stop's own spot`() {
        app.vela.core.util.PlaceZones.clear()
        val t = Transitous.StopTime(place = Transitous.StPlace(tz = "America/Los_Angeles"))
        StopBoardResolve.learnBoardZone(listOf(t), 38.5816, -121.4945)
        assertEquals("America/Los_Angeles", app.vela.core.util.PlaceZones.zoneFor(null, 38.5817, -121.4946)?.id)
        app.vela.core.util.PlaceZones.clear()
    }
}
