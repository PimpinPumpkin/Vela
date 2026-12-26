package app.vela.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveVehicleFollowKeepTest {
    private val degM = 6_371_000.0 * Math.PI / 180.0
    private fun dist(aLat: Double, aLng: Double, bLat: Double, bLng: Double) =
        Math.hypot((bLat - aLat) * degM, (bLng - aLng) * degM)

    private class C(val id: String, val line: String, val lat: Double, val lng: Double)

    private fun rebind(list: List<C>, picked: String, line: String, lat: Double, lng: Double) = FollowKeep.rebind(
        list.size, picked, lat, lng, { list[it].id }, { list[it].line == line }, { list[it].lat }, { list[it].lng }, ::dist,
    )

    @Test fun `the same line under a new id within the bound is the picked vehicle`() {
        val list = listOf(C("a", "10", 0.0, 0.0), C("b", "10", 0.0, 200.0 / degM), C("c", "22", 0.0, 50.0 / degM))
        // Last seen 10 m east of "a": "a" is the nearest vehicle of line 10 ("c" is nearer but runs line 22).
        assertEquals(0, rebind(list, "old", "10", 0.0, 10.0 / degM))
        // Last seen 190 m east: "b" is the nearest of line 10.
        assertEquals(1, rebind(list, "old", "10", 0.0, 190.0 / degM))
    }

    @Test fun `another line or a vehicle farther than the bound never rebinds`() {
        val list = listOf(C("c", "22", 0.0, 10.0 / degM), C("far", "10", 0.0, 900.0 / degM))
        assertEquals(-1, rebind(list, "old", "10", 0.0, 0.0))
    }

    @Test fun `the picked id itself is never its own rebind`() {
        val list = listOf(C("same", "10", 0.0, 0.0))
        assertEquals(-1, rebind(list, "same", "10", 0.0, 0.0))
    }

    @Test fun `a missing pick is held through the grace window and dropped after it`() {
        val lost = 1_000_000L
        assertEquals(FollowKeep.Lost.FOUND, FollowKeep.lostAction(true, 0L, lost))
        assertEquals(FollowKeep.Lost.HOLD, FollowKeep.lostAction(false, 0L, lost)) // first frame it is missing
        assertEquals(FollowKeep.Lost.HOLD, FollowKeep.lostAction(false, lost, lost + FollowKeep.GRACE_MS - 1))
        assertEquals(FollowKeep.Lost.DROP, FollowKeep.lostAction(false, lost, lost + FollowKeep.GRACE_MS))
        assertTrue(FollowKeep.withinGrace(lost, lost + 30_000L))
        assertEquals(90L, FollowKeep.graceLeftS(lost, lost + 30_000L))
    }

    @Test fun `grace spans two missed polls of the slowest feed`() {
        assertTrue(FollowKeep.GRACE_MS >= 2 * 60_000L)
    }

    @Test fun `the picked vehicle is never evicted by a window cap`() {
        assertFalse(FollowKeep.evictable("bus-7", "bus-7"))
        assertTrue(FollowKeep.evictable("bus-8", "bus-7"))
        assertTrue(FollowKeep.evictable("bus-8", null))
    }

    @Test fun `only a gesture counts as a user pan`() {
        val gesture = 1; val api = 2; val dev = 3
        assertTrue(FollowKeep.isUserPan(gesture, gesture))
        assertFalse(FollowKeep.isUserPan(api, gesture))
        assertFalse(FollowKeep.isUserPan(dev, gesture))
    }

    @Test fun `a carried pick survives a quick loop restart only`() {
        assertTrue(FollowKeep.carryValid(100_000L, 100_000L + 2_000L))
        assertFalse(FollowKeep.carryValid(100_000L, 100_000L + FollowKeep.CARRY_MS + 1))
        assertFalse(FollowKeep.carryValid(0L, 5_000L)) // nothing carried
    }
}
