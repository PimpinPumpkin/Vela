package app.vela.core

import app.vela.core.model.LatLng
import app.vela.core.timeline.TimelineGpx
import app.vela.core.timeline.TimelinePoint
import app.vela.core.timeline.TimelineSegment
import app.vela.core.timeline.TimelineSegmenter
import app.vela.core.timeline.TimelineStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.LocalDate
import java.time.ZoneId

/** The offline timeline: a day's fixes into visits and moves, its files, its GPX and GeoJSON (Davis fixture). */
class TimelineTest {
    @get:Rule val tmp = TemporaryFolder()

    private val min = 60_000L
    private fun pt(minute: Int, lat: Double, lng: Double) = TimelinePoint(minute * min, lat, lng, 10.0)

    // A stay in Davis, a drive across town, a stay there.
    private val day = buildList {
        for (m in 0..20 step 2) add(pt(m, 38.5600 + (m % 3) * 0.00005, -121.7600))     // 20 min home
        for (k in 1..9) add(pt(20 + k, 38.5600 - k * 0.0045, -121.7600 + k * 0.0050))  // ~6 km in 10 min
        for (m in 30..60 step 5) add(pt(m, 38.5195, -121.7150 + (m % 2) * 0.00004))    // 30 min across town
    }

    @Test fun `a day reads as visit, drive, visit`() {
        val segs = TimelineSegmenter.segment(day)
        assertEquals(listOf("Visit", "Move", "Visit"), segs.map { it::class.simpleName })
        val move = segs[1] as TimelineSegment.Move
        assertEquals(TimelineSegment.Mode.DRIVING, move.mode)
        assertTrue(move.distanceM in 5500.0..7500.0)
        assertEquals(29 * min, segs[2].startMs) // the last drive fix is already there
    }

    @Test fun `a quiet stay with a fix only on arrival and on leaving is still a visit`() {
        // A recorder with a distance filter writes nothing while the phone sits still.
        val segs = TimelineSegmenter.segment(listOf(pt(0, 38.5440, -121.7420), pt(45, 38.5444, -121.7420), pt(50, 38.5500, -121.7300)))
        assertTrue(segs.first() is TimelineSegment.Visit)
        assertEquals(45 * min, segs.first().endMs)
    }

    @Test fun `drift beside a stay is not a trip, and poor fixes are left out`() {
        val segs = TimelineSegmenter.segment(listOf(
            pt(0, 38.5440, -121.7420), pt(10, 38.5441, -121.7421),
            TimelinePoint(12 * min, 38.6000, -121.6000, 900.0), // a 900 m cell fix
            pt(20, 38.5442, -121.7420),
        ))
        assertEquals(1, segs.size)
        assertTrue(segs[0] is TimelineSegment.Visit)
    }

    @Test fun `a 20 minute gap inside a visit stays one visit`() {
        val pts = buildList {
            for (m in 0..10 step 2) add(pt(m, 38.5449, -121.7405))
            for (m in 30..40 step 2) add(pt(m, 38.5449, -121.7405))
        }
        val segs = TimelineSegmenter.segment(pts)
        assertEquals(1, segs.size)
        val visit = segs[0] as TimelineSegment.Visit
        assertEquals(0, visit.startMs)
        assertEquals(40 * min, visit.endMs)
    }

    @Test fun `a 90 minute gap at one place reads as two visits`() {
        val pts = buildList {
            for (m in 0..10 step 2) add(pt(m, 38.5449, -121.7405))
            for (m in 100..110 step 2) add(pt(m, 38.5449, -121.7405))
        }
        val segs = TimelineSegmenter.segment(pts)
        assertEquals(2, segs.size)
        assertTrue(segs.all { it is TimelineSegment.Visit })
        assertEquals(100 * min, segs[1].startMs)
    }

    @Test fun `a short gap inside a drive stays one trip`() {
        val pts = buildList {
            for (m in 0..5) add(pt(m, 38.5600 - m * 0.0054, -121.7600))
            for (m in 15..20) add(pt(m, 38.5600 - m * 0.0054, -121.7600))
        }
        val segs = TimelineSegmenter.segment(pts)
        assertEquals(1, segs.size)
        assertEquals(TimelineSegment.Mode.DRIVING, (segs[0] as TimelineSegment.Move).mode)
    }

    @Test fun `a long gap splits a drive into two trips`() {
        val pts = buildList {
            for (m in 0..5) add(pt(m, 38.5600 - m * 0.0054, -121.7600))
            for (m in 45..50) add(pt(m, 38.5600 - m * 0.0054, -121.7600))
        }
        val segs = TimelineSegmenter.segment(pts)
        assertEquals(2, segs.size)
        assertTrue(segs.all { it is TimelineSegment.Move })
        assertEquals(45 * min, segs[1].startMs)
    }

    @Test fun `speed profiles read walk bike and drive`() {
        val walk = (0..10).map { m -> pt(m, 38.5449 - m * 0.00072, -121.7405) } // ~80 m/min
        val bike = (0..10).map { m -> pt(m, 38.5449 - m * 0.0027, -121.7405) } // ~300 m/min
        val drive = (0..10).map { m -> pt(m, 38.5449 - m * 0.0054, -121.7405) } // ~600 m/min
        assertEquals(TimelineSegment.Mode.WALKING, (TimelineSegmenter.segment(walk).single() as TimelineSegment.Move).mode)
        assertEquals(TimelineSegment.Mode.CYCLING, (TimelineSegmenter.segment(bike).single() as TimelineSegment.Move).mode)
        assertEquals(TimelineSegment.Mode.DRIVING, (TimelineSegmenter.segment(drive).single() as TimelineSegment.Move).mode)
    }

    // A bus crawling up the avenue: 600 m cruise minutes with a 1 minute dwell every third minute.
    private fun busTrack(): List<TimelinePoint> = buildList {
        var m = 0
        var lat = 38.5400
        add(TimelinePoint(m * min, lat, -121.7400, 10.0))
        repeat(4) {
            m++; lat += 0.0054; add(TimelinePoint(m * min, lat, -121.7400, 10.0))
            m++; lat += 0.0054; add(TimelinePoint(m * min, lat, -121.7400, 10.0))
            m++; add(TimelinePoint(m * min, lat, -121.7400, 10.0)) // dwell: same spot, a minute later
        }
    }

    @Test fun `a bus like stop and go profile reads transit`() {
        val segs = TimelineSegmenter.segment(busTrack())
        assertEquals(1, segs.size)
        assertEquals(TimelineSegment.Mode.TRANSIT, (segs[0] as TimelineSegment.Move).mode)
    }

    @Test fun `transit stop data confirms or rejects a transit read`() {
        val pts = busTrack()
        val atDwells = listOf(0.0108, 0.0216, 0.0324, 0.0432).map { d -> LatLng(38.5400 + d, -121.7400) }
        assertEquals(TimelineSegment.Mode.TRANSIT, TimelineSegmenter.modeOf(pts, atDwells))
        assertEquals(TimelineSegment.Mode.DRIVING, TimelineSegmenter.modeOf(pts, listOf(LatLng(37.0, -122.0))))
    }

    @Test fun `days are stored one file each and read back`() {
        val store = TimelineStore(tmp.root) { ZoneId.of("UTC") }
        store.append(TimelinePoint(0, 38.5449, -121.7405, 8.0))
        store.append(TimelinePoint(86_400_000L + 5, 38.5459, -121.7445))
        assertEquals(listOf(LocalDate.of(1970, 1, 2), LocalDate.of(1970, 1, 1)), store.days())
        val back = store.points(LocalDate.of(1970, 1, 1)).single()
        assertEquals(38.5449, back.lat, 1e-6)
        assertEquals(8.0, back.acc, 1e-6)
        assertTrue(store.points(LocalDate.of(1970, 1, 2)).single().acc.isNaN())
        store.delete(LocalDate.of(1970, 1, 1))
        assertEquals(listOf(LocalDate.of(1970, 1, 2)), store.days())
    }

    @Test fun `gpx carries every point with its time`() {
        val gpx = TimelineGpx.of(listOf(TimelinePoint(0, 38.5449, -121.7405)), "A & B")
        assertTrue(gpx.contains("<trkpt lat=\"38.544900\" lon=\"-121.740500\"><time>1970-01-01T00:00:00Z</time>"))
        assertTrue(gpx.contains("<name>A &amp; B</name>"))
    }
}
