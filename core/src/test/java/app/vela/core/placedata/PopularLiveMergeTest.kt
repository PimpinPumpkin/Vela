package app.vela.core.placedata

import app.vela.core.model.DayBusyness
import app.vela.core.model.HourBusyness
import app.vela.core.model.LiveBusyness
import app.vela.core.model.PopularTimes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PopularLiveMergeTest {
    private val now = 10_000_000L
    private fun week(hour: Int = 6, pct: Int = 37, live: LiveBusyness? = null) =
        PopularTimes((1..7).map { DayBusyness(it, listOf(HourBusyness(hour, pct))) }, live = live)
    private val fresh = LiveBusyness(6, 61, "Busier than usual", now - 60_000L)
    private val stale = LiveBusyness(6, 61, "Busier than usual", now - 20 * 60_000L)

    @Test fun plainWeekTakesTheFreshLiveAndKeepsItsHours() {
        val shown = week(pct = 37)
        val other = week(pct = 99, live = fresh)
        val m = PopularLiveMerge.merge(shown, other, now)!!
        assertEquals(fresh, m.live)
        assertEquals(shown.days, m.days)
    }

    @Test fun noLiveInTheOtherWeekChangesNothing() {
        val shown = week()
        assertSame(shown, PopularLiveMerge.merge(shown, week(), now))
        assertSame(shown, PopularLiveMerge.merge(shown, null, now))
    }

    @Test fun staleLiveIsNeverTaken() {
        val shown = week()
        assertSame(shown, PopularLiveMerge.merge(shown, week(live = stale), now))
    }

    @Test fun aFreshLiveAlreadyShownIsKept() {
        val shown = week(live = fresh)
        val other = week(live = LiveBusyness(6, 10, "Not busy", now - 30_000L))
        assertSame(shown, PopularLiveMerge.merge(shown, other, now))
    }

    @Test fun noShownWeekTakesTheOtherWhole() {
        val other = week(live = fresh)
        assertSame(other, PopularLiveMerge.merge(null, other, now))
        assertNull(PopularLiveMerge.merge(null, null, now))
    }

    @Test fun askedOnlyForAnOpenPlaceWithAWeekAndNoFreshLive() {
        assertTrue(PopularLiveMerge.wanted(week(), true, now, null))
        assertTrue(PopularLiveMerge.wanted(week(live = stale), true, now, null))
        assertFalse(PopularLiveMerge.wanted(week(live = fresh), true, now, null))
        assertFalse(PopularLiveMerge.wanted(null, true, now, null))
        assertFalse(PopularLiveMerge.wanted(PopularTimes(emptyList()), true, now, null))
        assertFalse(PopularLiveMerge.wanted(week(), false, now, null))
        assertFalse(PopularLiveMerge.wanted(week(), null, now, null))
    }

    @Test fun duePlaceNeedsNoWeek() {
        assertTrue(PopularLiveMerge.due(true, now, null))
        assertFalse(PopularLiveMerge.due(null, now, null))
        assertFalse(PopularLiveMerge.due(true, now, now - 60_000L))
    }

    @Test fun askedOncePerFifteenMinutes() {
        assertFalse(PopularLiveMerge.wanted(week(), true, now, now - 14 * 60_000L))
        assertTrue(PopularLiveMerge.wanted(week(), true, now, now - 15 * 60_000L))
    }
}
