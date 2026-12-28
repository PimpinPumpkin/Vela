package app.vela.core.timeline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.LocalDate
import java.time.ZoneId

/** Still-proof anchors: the 5th CSV column, the gap bridge and the point merge (Davis fixture). */
class TimelineStillTest {
    @get:Rule val tmp = TemporaryFolder()

    private val min = 60_000L
    private val hour = 60 * min
    private fun pt(minute: Long, lat: Double, lng: Double, still: Boolean = false) =
        TimelinePoint(minute * min, lat, lng, 10.0, still)

    @Test fun `two still anchors bridge an eight hour gap into one visit`() {
        val segs = TimelineSegmenter.segment(listOf(pt(0, 38.5449, -121.7405, true), pt(8L * 60, 38.5450, -121.7406, true)))
        assertEquals(1, segs.size)
        val v = segs.single() as TimelineSegment.Visit
        assertEquals(0L, v.startMs)
        assertEquals(8 * hour, v.endMs)
    }

    @Test fun `the same two fixes without the still flag stay two lone points`() {
        val segs = TimelineSegmenter.segment(listOf(pt(0, 38.5449, -121.7405), pt(8L * 60, 38.5450, -121.7406)))
        assertTrue(segs.none { it is TimelineSegment.Visit })
    }

    @Test fun `still anchors farther apart than a visit radius are not bridged`() {
        val segs = TimelineSegmenter.segment(listOf(pt(0, 38.5449, -121.7405, true), pt(8L * 60, 38.5600, -121.7405, true)))
        assertTrue(segs.none { it is TimelineSegment.Visit })
    }

    @Test fun `plain fixes between the two anchors do not break the bridge`() {
        // The recorder keeps sampling for a minute or two after the arrival anchor's time, before it confirms the stay.
        val segs = TimelineSegmenter.segment(listOf(
            pt(0, 38.5449, -121.7405, true), pt(1, 38.5449, -121.7405), pt(2, 38.54491, -121.74051),
            pt(8L * 60, 38.5450, -121.7406, true),
        ))
        assertEquals(1, segs.size)
        assertEquals(8 * hour, segs.single().endMs)
    }

    @Test fun `one still anchor and an ordinary fix do not bridge`() {
        val segs = TimelineSegmenter.segment(listOf(pt(0, 38.5449, -121.7405, true), pt(8L * 60, 38.5450, -121.7406, false)))
        assertTrue(segs.none { it is TimelineSegment.Visit })
    }

    @Test fun `a day of stay, drive, stay reads as visit, drive, visit with the stay bridged`() {
        val day = buildList {
            add(pt(0, 38.5600, -121.7600, true))              // arrival anchor at home
            add(pt(7L * 60, 38.5600, -121.7600, true))         // departure anchor, seven hours later
            for (k in 1..9) add(pt(7L * 60 + k, 38.5600 - k * 0.0045, -121.7600 + k * 0.0050)) // drive
            add(pt(7L * 60 + 12, 38.5195, -121.7150, true))    // arrival anchor across town
            add(pt(9L * 60, 38.5195, -121.7150, true))         // departure anchor
        }
        val segs = TimelineSegmenter.segment(day)
        assertEquals(listOf("Visit", "Move", "Visit"), segs.map { it::class.simpleName })
        assertEquals(7 * hour, segs[0].endMs - segs[0].startMs)
        assertEquals(TimelineSegment.Mode.DRIVING, (segs[1] as TimelineSegment.Move).mode)
    }

    @Test fun `an anchor is stored in a fifth column and read back still`() {
        val store = TimelineStore(tmp.root) { ZoneId.of("UTC") }
        store.append(TimelinePoint(1_000, 38.5449, -121.7405, 8.0, still = true))
        store.append(TimelinePoint(2_000, 38.5459, -121.7445, 12.0))
        val line = File(tmp.root, "1970-01-01.csv").readLines()
        assertEquals(5, line[0].split(',').size)
        assertEquals(4, line[1].split(',').size)
        val back = store.points(LocalDate.of(1970, 1, 1))
        assertTrue(back[0].still)
        assertFalse(back[1].still)
        assertEquals(8.0, back[0].acc, 1e-6)
    }

    @Test fun `an old four column file still reads and a malformed fifth column is not still`() {
        File(tmp.root, "1970-01-01.csv").writeText("1000,38.544900,-121.740500,8.0\n2000,38.545000,-121.740600,-1.0,0\n3000,38.545100,-121.740700,9.0,x\n")
        val back = TimelineStore(tmp.root) { ZoneId.of("UTC") }.points(LocalDate.of(1970, 1, 1))
        assertEquals(3, back.size)
        assertTrue(back.none { it.still })
        assertTrue(back[1].acc.isNaN())
    }

    @Test fun `removePoints keeps a still column intact on the lines it keeps`() {
        val store = TimelineStore(tmp.root) { ZoneId.of("UTC") }
        store.append(TimelinePoint(1_000, 38.5449, -121.7405, 8.0, still = true))
        store.append(TimelinePoint(5_000, 38.5459, -121.7445, 12.0))
        store.removePoints(LocalDate.of(1970, 1, 1), 4_000, 6_000)
        val back = store.points(LocalDate.of(1970, 1, 1))
        assertEquals(1, back.size)
        assertTrue(back.single().still)
    }

    @Test fun `mergePoints orders by time, drops a repeat and keeps the still flag`() {
        val a = listOf(TimelinePoint(10_000, 38.5449, -121.7405, 20.0), TimelinePoint(60_000, 38.5500, -121.7500, 5.0))
        val b = listOf(TimelinePoint(10_500, 38.54491, -121.74051, 6.0, still = true), TimelinePoint(30_000, 38.5470, -121.7430, 9.0))
        val m = mergePoints(a, b)
        assertEquals(listOf(10_500L, 30_000L, 60_000L), m.map { it.t })
        assertTrue(m[0].still)
        assertEquals(6.0, m[0].acc, 1e-6)
        assertFalse(m[1].still)
    }

    @Test fun `mergePoints keeps two nearby fixes that are not the same one`() {
        val a = listOf(TimelinePoint(10_000, 38.5449, -121.7405, 8.0))
        val b = listOf(TimelinePoint(10_500, 38.5459, -121.7405, 8.0)) // 110 m apart
        assertEquals(2, mergePoints(a, b).size)
        assertEquals(2, mergePoints(a, listOf(TimelinePoint(40_000, 38.5449, -121.7405, 8.0))).size)
    }
}
