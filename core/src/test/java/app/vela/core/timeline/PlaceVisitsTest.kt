package app.vela.core.timeline

import app.vela.core.data.PlaceActivity
import app.vela.core.data.PlaceActivityStore
import app.vela.core.data.RecentQuery
import app.vela.core.model.SavedPlace
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** "Your visits and history" matching (Davis fixture): which visits, activity and searches belong to one place. */
class PlaceVisitsTest {
    private val min = 60_000L
    private val lat = 38.5449
    private val lng = -121.7405

    private fun visit(id: String, startMin: Long, endMin: Long, vLat: Double = lat, vLng: Double = lng, ref: String? = null, deleted: Boolean = false) =
        StoredVisit(id, "2026-11-20", startMin * min, endMin * min, vLat, vLng, ref, null, null, null, null, deleted)

    @Test fun `a visit tied to the place id matches however far its center is`() {
        val far = visit("a", 0, 30, vLat = 38.60, ref = "ChIJdavis")
        assertEquals(listOf("a"), PlaceVisits.forPlace(listOf(far), listOf("ChIJdavis", null), lat, lng).map { it.id })
    }

    @Test fun `a visit with another ref and a far center does not match`() {
        val other = visit("b", 0, 30, vLat = 38.60, ref = "ChIJother")
        assertTrue(PlaceVisits.forPlace(listOf(other), listOf("ChIJdavis"), lat, lng).isEmpty())
    }

    @Test fun `an unmatched visit within 60 m matches and one past it does not`() {
        val near = visit("near", 0, 30, vLat = lat + 0.0004) // about 44 m
        val past = visit("past", 40, 70, vLat = lat + 0.0006) // about 67 m
        assertEquals(listOf("near"), PlaceVisits.forPlace(listOf(near, past), listOf("ChIJdavis"), lat, lng).map { it.id })
    }

    @Test fun `deleted visits are left out and the rest come newest first`() {
        val list = listOf(visit("old", 0, 30), visit("gone", 100, 130, deleted = true), visit("new", 200, 260))
        assertEquals(listOf("new", "old"), PlaceVisits.forPlace(list, emptyList(), lat, lng).map { it.id })
    }

    @Test fun `an edited start time decides the order`() {
        val a = visit("a", 0, 30).copy(startOverride = 500 * min, endOverride = 530 * min)
        val b = visit("b", 100, 130)
        assertEquals(listOf("a", "b"), PlaceVisits.forPlace(listOf(b, a), emptyList(), lat, lng).map { it.id })
    }

    @Test fun `minutes rounds to the nearest minute and never goes negative`() {
        assertEquals(46L, PlaceVisits.minutes(visit("a", 0, 46)))
        assertEquals(0L, PlaceVisits.minutes(visit("b", 10, 10)))
        val short = visit("c", 0, 0).copy(endMs = 29_000L)
        assertEquals(0L, PlaceVisits.minutes(short))
        val backwards = visit("d", 10, 5)
        assertEquals(0L, PlaceVisits.minutes(backwards))
    }

    @Test fun `distance is meters and symmetric`() {
        val d = PlaceVisits.distanceM(lat, lng, lat + 0.001, lng)
        assertTrue(d in 105.0..117.0)
        assertEquals(d, PlaceVisits.distanceM(lat + 0.001, lng, lat, lng), 1e-6)
    }

    private fun act(id: String, name: String, kind: String, at: Long, aLat: Double = lat, aLng: Double = lng) =
        PlaceActivity(SavedPlace(id, name, aLat, aLng), kind, at)

    @Test fun `activity matches by place id or by the same name close by`() {
        val byId = act("ChIJdavis", "Davis Food Co-op", PlaceActivityStore.KIND_VIEWED, 3)
        val byName = act("g:77", "davis food co-op", PlaceActivityStore.KIND_DIRECTIONS, 2, aLat = lat + 0.0003)
        val sameNameFar = act("g:78", "Davis Food Co-op", PlaceActivityStore.KIND_VIEWED, 1, aLat = 38.70)
        val other = act("g:79", "Central Park", PlaceActivityStore.KIND_VIEWED, 0)
        val got = PlaceVisits.activityFor(listOf(byId, byName, sameNameFar, other), listOf("ChIJdavis", "g:1"), "Davis Food Co-op", lat, lng)
        assertEquals(listOf(3L, 2L), got.map { it.at })
    }

    @Test fun `searches match the name only, not a shorter general query`() {
        val all = listOf(
            RecentQuery("Davis Food Co-op", 5), RecentQuery("davis food coop", 4), RecentQuery("davis", 3),
            RecentQuery("dav", 2), RecentQuery("central park", 1),
        )
        assertEquals(listOf("Davis Food Co-op", "davis food coop"), PlaceVisits.queriesFor(all, "Davis Food Co-op").map { it.query })
    }

    @Test fun `a blank place name matches no search`() {
        assertTrue(PlaceVisits.queriesFor(listOf(RecentQuery("", 1), RecentQuery("x", 2)), "").isEmpty())
    }
}
