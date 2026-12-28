package app.vela.core.data.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

class CameraScheduleTest {
    private class Sim(val captured: Int, val total: Int, val polls: Int, val maxLatencyMs: Long)

    /** Runs the scheduler against a source that publishes at [pubs]; the picture a poll gets is the newest published by then. */
    private fun simulate(pubs: List<Long>, refreshS: Int, withLm: Boolean, skewMs: Long = 0, skipFirst: Int = 4, endMs: Long = pubs.last(), seed: List<Long> = emptyList()): Sim {
        val tracker = PublishTracker()
        seed.forEach { tracker.observe(it, null) }
        var t = if (seed.isEmpty()) pubs.first() + 5_000 else seed.last()
        var seen = if (seed.isEmpty()) -1 else pubs.indexOfLast { it <= t }
        var captured = 0; var polls = 0; var maxLat = 0L; var total = 0
        while (t <= endMs) {
            polls++
            val idx = pubs.indexOfLast { it <= t }
            if (idx > seen) {
                val newOnes = idx - seen
                if (seen >= skipFirst) { total += newOnes; captured += 1; maxLat = maxOf(maxLat, t - pubs[idx]) }
                seen = idx
                tracker.observe(t, if (withLm) pubs[idx] + skewMs else null)
            }
            t = tracker.nextPollAt(t, refreshS)
        }
        return Sim(captured, total, polls, maxLat)
    }

    private fun steady(periodMs: Long, n: Int, phase: Long = 17_000, jitterMs: Long = 0, seed: Long = 1): List<Long> {
        val r = Random(seed)
        return (0 until n).map { phase + it * periodMs + if (jitterMs > 0) (r.nextInt((2 * jitterMs).toInt() + 1) - jitterMs) else 0 }
    }

    @Test
    fun `steady 60 s source is captured completely within seconds`() {
        val s = simulate(steady(60_000, 40), 60, withLm = true)
        assertEquals(s.total, s.captured)
        assertTrue("latency ${s.maxLatencyMs}", s.maxLatencyMs <= 8_000)
        assertTrue("polls ${s.polls}", s.polls <= 40 * 6)
    }

    @Test
    fun `30 s source is captured completely`() {
        val s = simulate(steady(30_000, 80), 30, withLm = true)
        assertEquals(s.total, s.captured)
        assertTrue("latency ${s.maxLatencyMs}", s.maxLatencyMs <= 8_000)
    }

    @Test
    fun `irregular source of 3 to 9 minutes loses no picture`() {
        val r = Random(7)
        var t = 20_000L
        val pubs = ArrayList<Long>()
        repeat(30) { pubs.add(t); t += (180 + r.nextInt(361)) * 1000L }
        val s = simulate(pubs, 30, withLm = true)
        assertEquals(s.total, s.captured)
        assertTrue("latency ${s.maxLatencyMs}", s.maxLatencyMs <= 46_000)
        assertTrue(!CameraSchedule.isLocked(listOf(CameraChange(0), CameraChange(180_000), CameraChange(720_000), CameraChange(1_000_000))))
    }

    @Test
    fun `a slow wrong lock cannot hide a faster source`() {
        // The device once polled every 98 s, saw a change each time and learned 98 s for a source that publishes every 60 s.
        val pubs = steady(60_000, 60, phase = 2_000)
        val s = simulate(pubs, 5, withLm = false, skipFirst = 8, seed = listOf(0L, 97_000L, 195_000L))
        assertTrue("${s.captured}/${s.total}", s.captured >= s.total * 0.95)
    }

    @Test
    fun `source without Last-Modified locks on arrival times`() {
        val s = simulate(steady(60_000, 40), 60, withLm = false)
        assertEquals(s.total, s.captured)
        assertTrue("latency ${s.maxLatencyMs}", s.maxLatencyMs <= 8_000)
    }

    @Test
    fun `clock skew and publish jitter still capture at least 98 percent`() {
        val s = simulate(steady(60_000, 40, jitterMs = 3_000), 60, withLm = true, skewMs = 37_000)
        assertTrue("${s.captured}/${s.total}", s.captured >= s.total * 0.98)
        val s2 = simulate(steady(60_000, 40, jitterMs = 3_000), 60, withLm = true, skewMs = -90_000)
        assertTrue("${s2.captured}/${s2.total}", s2.captured >= s2.total * 0.98)
    }

    @Test
    fun `unknown phase polls at no more than half the learned period and never beyond the period`() {
        val one = listOf(CameraChange(100_000, 100_000))
        assertEquals(15_000L, CameraSchedule.nextPollAt(one, 105_000, 30) - 105_000)
        val irregular = listOf(CameraChange(0, 0), CameraChange(60_000, 60_000), CameraChange(400_000, 400_000))
        assertEquals(30_000L, CameraSchedule.nextPollAt(irregular, 400_000, 30) - 400_000)
        val steady = (0 until 5).map { CameraChange(it * 60_000L + 3_000, it * 60_000L) }
        val now = steady.last().arrivalMs
        val next = CameraSchedule.nextPollAt(steady, now, 60)
        assertTrue(next - now <= 60_000)
        assertEquals(now + 30_000, next) // between windows it still samples at half the period
        assertEquals(now + 60_000 - 8_000, CameraSchedule.nextPollAt(steady, now + 30_000, 60)) // then the window opens 8 s early
    }

    @Test
    fun `retry is quick after a missed window and a stale phase relearns by steady polling`() {
        val steady = (0 until 5).map { CameraChange(it * 60_000L + 3_000, it * 60_000L) }
        val last = steady.last().arrivalMs
        // The window opened at last+52 s; a poll at last+60 s found nothing yet: retry within 4 s.
        assertEquals(4_000L, CameraSchedule.nextPollAt(steady, last + 60_000, 60) - (last + 60_000))
        // Ten minutes later (app was away): steady polling, never longer than the period.
        val d = CameraSchedule.nextPollAt(steady, last + 600_000, 60) - (last + 600_000)
        assertTrue(d in 10_000..30_000)
    }

    @Test
    fun `a gap across an off screen break is not a period`() {
        val t = PublishTracker()
        for (i in 0 until 4) t.observe(i * 60_000L + 3_000, i * 60_000L)
        t.markAway()
        t.observe(30 * 60_000L, 30 * 60_000L)
        assertEquals(60_000L, CameraSchedule.periodMs(t.changes))
        assertTrue(CameraSchedule.isLocked(t.changes))
    }

    @Test
    fun `frame file names round trip including hashes with the top bit set`() {
        for (h in listOf(0L, 1L, 0x7fffffffffffffffL, Long.MIN_VALUE, -1L, FrameLedger.hashOf(ByteArray(300) { it.toByte() }), -0x340d631b7bdddcdbL)) {
            val n = FrameFileName.format(1_700_000_000_123L, h)
            val p = FrameFileName.parse(n)
            assertNotNull(n, p)
            assertEquals(1_700_000_000_123L, p!!.first)
            assertEquals(h, p.second)
        }
        // The old signed parse would have rejected this one.
        assertNull("ffffffffffffffff".toLongOrNull(16))
        assertNotNull(FrameFileName.parse("5_ffffffffffffffff.jpg"))
        assertNull(FrameFileName.parse("junk.jpg"))
        assertNull(FrameFileName.parse("5_zz.jpg"))
        assertNull(FrameFileName.parse("5_ab.tmp"))
    }

    @Test
    fun `total cap evicts the oldest pictures of any camera first`() {
        val e = listOf(
            CameraStoreCap.Entry("a", "3.jpg", 3_000, 40), CameraStoreCap.Entry("b", "1.jpg", 1_000, 40),
            CameraStoreCap.Entry("a", "2.jpg", 2_000, 40), CameraStoreCap.Entry("b", "4.jpg", 4_000, 40),
        )
        assertTrue(CameraStoreCap.evict(e, 160).isEmpty())
        val gone = CameraStoreCap.evict(e, 100)
        assertEquals(listOf("1.jpg", "2.jpg"), gone.map { it.name })
    }
}
