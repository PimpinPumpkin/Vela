package app.vela.core.placedata

import app.vela.core.model.DayBusyness
import app.vela.core.model.HourBusyness
import app.vela.core.model.PopularTimes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Popular times are kept 7 days (memory and disk), "none" 1 day, a failure never. */
class PopularTimesCacheTest {
    @get:Rule val tmp = TemporaryFolder()

    private val week = PopularTimes((1..7).map { DayBusyness(it, listOf(HourBusyness(9, 20 * it % 100), HourBusyness(18, 80))) })
    private val fid = "0x809ad0f4:0x1b2c3d4e5f"
    private var clock = 1_000_000L

    private fun cache(dir: java.io.File = tmp.newFolder()) = PopularTimesCache(dir, { clock })

    @Test fun missIsNull() {
        assertNull(cache().get(fid))
    }

    @Test fun keptWeekComesBackWithin7Days() {
        val c = cache()
        c.put(fid, week)
        clock += 6L * 24 * 3_600_000
        assertEquals(week, c.get(fid)?.times)
    }

    @Test fun weekExpiresAfter7Days() {
        val c = cache()
        c.put(fid, week)
        clock += PopularTimesCache.TTL_MS + 1
        assertNull(c.get(fid))
    }

    @Test fun noneIsKeptADayThenAsksAgain() {
        val c = cache()
        c.put(fid, null)
        clock += 23L * 3_600_000
        val hit = c.get(fid)
        assertNotNull(hit)
        assertNull(hit!!.times)
        clock += 2L * 3_600_000
        assertNull(c.get(fid))
    }

    @Test fun survivesAProcessRestartThroughTheDisk() {
        val dir = tmp.newFolder()
        cache(dir).put(fid, week)
        clock += 3_600_000
        assertEquals(week, cache(dir).get(fid)?.times)
    }

    @Test fun anUnreadableFileIsAMiss() {
        val dir = tmp.newFolder()
        java.io.File(dir, PopularTimesCache.key(fid) + ".json").writeText("{not json")
        assertNull(cache(dir).get(fid))
    }

    @Test fun featureIdBecomesASafeFileName() {
        assertTrue(PopularTimesCache.key("0x1:0x2/../x").none { it == '/' || it == ':' || it == '.' })
    }

    @Test fun aBlankIdIsNeverStored() {
        val c = cache()
        c.put("", week)
        assertNull(c.get(""))
    }

    @Test fun clearRemovesMemoryAndDiskEntries() {
        val dir = tmp.newFolder()
        val c = cache(dir)
        c.put(fid, week)
        assertNotNull(c.get(fid))
        c.clear()
        assertNull(c.get(fid))
        assertNull(cache(dir).get(fid))
    }
}
