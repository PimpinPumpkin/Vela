package app.vela.core.placedata

import app.vela.core.model.LatLng
import app.vela.core.model.LiveBusyness
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AmbientSubLabelTest {
    private val now = 5_000_000_000L
    private val min = 60_000L
    private val day = 24 * 3_600_000L
    private val davis = LatLng(38.5449, -121.7405)
    private val farAway = LatLng(38.5549, -121.7405) // about 1.1 km north
    private val text = "Recently viewed"
    private val noViewed = emptyList<AmbientSubLabel.Viewed>()
    private fun live(ageMs: Long, label: String = "Busier than usual") = LiveBusyness(14, 70, label, now - ageMs)
    private fun seen(live: LiveBusyness?, viewedAgoMs: Long, name: String = "Corner Cafe Davis") =
        AmbientSubLabel.Seen(name, davis, live, now - viewedAgoMs)
    private fun viewed(agoMs: Long, id: String? = "id-1", name: String = "Corner Cafe Davis", at: LatLng = davis) =
        AmbientSubLabel.Viewed(id, name, at, now - agoMs)
    private fun line(s: List<AmbientSubLabel.Seen>, v: List<AmbientSubLabel.Viewed>, name: String = "Corner Cafe Davis", at: LatLng = davis, id: String? = null) =
        AmbientSubLabel.lineFor(s, v, name, at, now, text, id)

    @Test fun recentlyViewedWithinTheWindowIsTheLine() {
        assertEquals(text, line(listOf(seen(null, 30_000L)), noViewed, name = "corner cafe davis"))
    }

    @Test fun justClosedExpiresAfterTheWindow() {
        assertNull(line(listOf(seen(null, AmbientSubLabel.VIEWED_WINDOW_MS + 1)), noViewed))
    }

    @Test fun freshBusynessBeatsRecentlyViewed() {
        assertEquals("Busier than usual", line(listOf(seen(live(5 * min), 10_000L)), listOf(viewed(day))))
    }

    @Test fun aThirtyOneMinuteOldReadingIsNotShown() {
        assertEquals(text, line(listOf(seen(live(31 * min), 10_000L)), noViewed))
        assertNull(line(listOf(seen(live(31 * min), 10 * min)), noViewed))
        // with the opened-places record the stale reading still falls back to Recently viewed, never to the old words
        assertEquals(text, line(listOf(seen(live(31 * min), 10 * min)), listOf(viewed(2 * day))))
    }

    @Test fun aTwentyNineMinuteOldReadingIsStillShown() {
        assertEquals("Busier than usual", line(listOf(seen(live(29 * min), 10 * min)), noViewed))
    }

    @Test fun anotherPlaceOrANameFarAwayGetsNothing() {
        val s = listOf(seen(live(min), 10_000L))
        assertNull(line(s, noViewed, name = "Other Shop Sacramento"))
        assertNull(line(s, noViewed, at = farAway))
        assertNull(line(emptyList(), noViewed))
    }

    @Test fun anOpenedPlaceKeepsTheLineForFourteenDays() {
        assertEquals(text, line(emptyList(), listOf(viewed(13 * day))))
        assertNull(line(emptyList(), listOf(viewed(15 * day))))
        assertEquals(text, line(emptyList(), listOf(viewed(AmbientSubLabel.VIEWED_LABEL_MAX_AGE_MS))))
    }

    @Test fun theIdDecidesWhenBothSidesHaveOne() {
        // same name and position, different ids: two places
        assertNull(line(emptyList(), listOf(viewed(day, id = "id-1")), id = "id-2"))
        assertEquals(text, line(emptyList(), listOf(viewed(day, id = "id-1")), id = "id-1"))
        // an id on one side only falls back to name and position
        assertEquals(text, line(emptyList(), listOf(viewed(day, id = "id-1")), id = null))
        assertNull(line(emptyList(), listOf(viewed(day, id = "id-1")), at = farAway))
    }

    @Test fun anEmptiedSetGivesNoLine() {
        val kept = AmbientSubLabel.newestViewed(listOf(viewed(day)), now)
        assertEquals(text, line(emptyList(), kept))
        val cleared = AmbientSubLabel.newestViewed(emptyList(), now)
        assertNull(line(emptyList(), cleared))
    }

    @Test fun newestViewedDropsOldEntriesAndCapsAtTwoHundred() {
        val all = (0 until 250).map { viewed(it * min, id = "p$it", name = "Shop $it San Francisco", at = LatLng(37.77 + it * 0.001, -122.41)) } +
            viewed(20 * day, id = "old", name = "Old Place Sacramento")
        val kept = AmbientSubLabel.newestViewed(all, now)
        assertEquals(AmbientSubLabel.VIEWED_CAP, kept.size)
        assertEquals("p0", kept.first().id)
        assertEquals("p199", kept.last().id)
    }

    @Test fun rememberReplacesTheSamePlaceDropsStaleAndCaps() {
        var list = emptyList<AmbientSubLabel.Seen>()
        list = AmbientSubLabel.remember(list, seen(null, 10_000L), now)
        list = AmbientSubLabel.remember(list, seen(live(min), 5_000L), now)
        assertEquals(1, list.size)
        assertEquals("Busier than usual", list[0].live?.label)
        for (i in 0 until 40) {
            list = AmbientSubLabel.remember(list, AmbientSubLabel.Seen("Shop $i San Francisco", LatLng(37.77 + i * 0.01, -122.41), null, now), now)
        }
        assertEquals(24, list.size)
        val gone = AmbientSubLabel.remember(emptyList(), seen(live(40 * min), 20 * min), now)
        assertEquals(0, gone.size)
    }
}
