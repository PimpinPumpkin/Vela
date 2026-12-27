package app.vela.core.data.google.parse

import app.vela.core.model.LiveBusyness
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Google's live bar: the current hour of today carries `[percent, "label"]` as a seventh slot. */
class LiveBusynessParseTest {
    private fun fixture() = checkNotNull(javaClass.classLoader!!.getResourceAsStream("google/popular_live_hk_airport.txt")) { "missing fixture" }
        .readBytes().toString(Charsets.UTF_8)

    @Test fun `live hour read off a real Search page (Hong Kong airport, Tuesday 6 am)`() {
        val pt = checkNotNull(SearchPopularTimesParser.parse(fixture(), nowMs = 1_000L))
        assertEquals(LiveBusyness(hour = 6, occupancy = 43, label = "Not too busy", atMs = 1_000L), pt.live)
        // The typical bars are unchanged by the live slot.
        assertEquals(37, pt.days.first { it.dayOfWeek == 2 }.hours.first { it.hour == 6 }.occupancy)
        assertEquals(7, pt.days.size)
    }

    @Test fun `a reply without live data has none`() {
        fun day(dow: Int) = "[$dow,[[[6,[10,null,\"6a\",\"Usually not busy\",null,\"6 AM\"]],[7,[20,null,\"6a\",\"Usually not busy\",null,\"7 AM\"]]]]]"
        val page = "x" + (1..7).joinToString(",", "[", "]") { day(it) }
        assertNull(checkNotNull(SearchPopularTimesParser.parse(page)).live)
    }

    @Test fun `a live slot with no label or an out of range percent is ignored`() {
        fun day(dow: Int, extra: String) = "[$dow,[[[6,[10,null,\"6a\",\"Usually not busy\",null,\"6 AM\"$extra]]]]]"
        val noLabel = "x" + (1..7).joinToString(",", "[", "]") { day(it, if (it == 3) ",[50]" else "") }
        assertNull(checkNotNull(SearchPopularTimesParser.parse(noLabel)).live)
        val bad = "x" + (1..7).joinToString(",", "[", "]") { day(it, if (it == 3) ",[150,\"Busy\"]" else "") }
        assertNull(checkNotNull(SearchPopularTimesParser.parse(bad)).live)
    }

    @Test fun `live value is fresh for 15 minutes only`() {
        val l = LiveBusyness(6, 43, "Not too busy", atMs = 1_000_000L)
        assertTrue(l.isFresh(1_000_000L + 14 * 60_000L))
        assertFalse(l.isFresh(1_000_000L + 16 * 60_000L))
        assertFalse(l.isFresh(1_000_000L - 1))
        assertNotNull(l)
    }

    @Test fun `hours after midnight (24 to 27) are kept as 0 to 3 and can carry the live bar`() {
        fun day(dow: Int, extra: String) = "[$dow,[[[22,[60,null,\"9p\",\"Usually a little busy\",null,\"10 PM\"]],[24,[30,null,\"12a\",\"Usually not too busy\",null,\"12 AM\"]],[25,[20,null,\"12a\",\"Usually not busy\",null,\"1 AM\"$extra]]]]]"
        val page = "x" + (1..7).joinToString(",", "[", "]") { day(it, if (it == 1) ",[35,\"Busier than usual\"]" else "") }
        val pt = checkNotNull(SearchPopularTimesParser.parse(page, nowMs = 5L))
        assertEquals(listOf(22, 0, 1), pt.days[0].hours.map { it.hour })
        assertEquals(LiveBusyness(1, 35, "Busier than usual", 5L), pt.live)
    }
}
