package app.vela.core.placedata

import app.vela.core.model.DayBusyness
import app.vela.core.model.HourBusyness
import app.vela.core.model.LiveBusyness
import app.vela.core.model.PopularTimes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** A week that carries a live bar is kept, but only answers while the live value is fresh. */
class PopularTimesLiveCacheTest {
    @get:Rule val tmp = TemporaryFolder()

    private val fid = "0x809ad0f4:0x1b2c3d4e5f"
    private var clock = 1_000_000L
    private val live = PopularTimes((1..7).map { DayBusyness(it, listOf(HourBusyness(6, 37))) }, live = LiveBusyness(6, 43, "Not too busy", 1_000_000L))

    @Test fun liveWeekAnswersWithinFifteenMinutesThenMisses() {
        val c = PopularTimesCache(tmp.newFolder(), { clock })
        c.put(fid, live)
        clock += 10 * 60_000L
        assertEquals(live, c.get(fid)?.times)
        clock += 6 * 60_000L
        assertNull(c.get(fid))
    }
}
