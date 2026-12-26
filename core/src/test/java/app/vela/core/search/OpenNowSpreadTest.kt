package app.vela.core.search

import app.vela.core.model.LatLng
import app.vela.core.model.distanceTo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenNowSpreadTest {
    private val sacramento = LatLng(38.5816, -121.4944)

    /** A box [heightM] tall and [widthM] wide around [c]: south, west, north, east. */
    private fun box(c: LatLng, heightM: Double, widthM: Double): DoubleArray {
        val dLat = heightM / 2 / 111_320.0
        val dLng = widthM / 2 / (111_320.0 * Math.cos(Math.toRadians(c.lat)))
        return doubleArrayOf(c.lat - dLat, c.lng - dLng, c.lat + dLat, c.lng + dLng)
    }

    @Test fun `a zoomed out phone view gets the ring around the search point, nearest first`() {
        val cells = OpenNowSpread.cells(box(sacramento, 58_000.0, 26_000.0), sacramento, 10_000.0, 8)
        assertEquals(8, cells.size)
        val d = cells.map { it.center.distanceTo(sacramento) }
        // North, south, east and west one cell out, then the four corners.
        d.take(4).forEach { assertEquals(10_000.0, it, 150.0) }
        d.drop(4).forEach { assertEquals(14_142.0, it, 250.0) }
        assertEquals(d.sorted(), d)
        cells.forEach { assertEquals(10_000.0, it.spanM, 0.1) }
    }

    @Test fun `the cell shrinks to a third of the view, and a view one answer covers gets none`() {
        val cells = OpenNowSpread.cells(box(sacramento, 15_000.0, 7_000.0), sacramento, 10_000.0, 8)
        // 5 km cells: north and south fit, east and west fall outside a 7 km wide view.
        assertEquals(2, cells.size)
        cells.forEach { assertEquals(5_000.0, it.center.distanceTo(sacramento), 100.0) }
        assertTrue(OpenNowSpread.cells(box(sacramento, 3_000.0, 1_500.0), sacramento, 10_000.0, 8).isEmpty())
    }

    @Test fun `only cells inside the view, and none without a view or a count`() {
        val view = box(sacramento, 58_000.0, 26_000.0)
        val west = LatLng(sacramento.lat, view[1] - 0.05) // searched from just west of the view
        val cells = OpenNowSpread.cells(view, west, 10_000.0, 30)
        assertTrue(cells.isNotEmpty())
        cells.forEach { assertTrue(it.center.lat in view[0]..view[2] && it.center.lng in view[1]..view[3]) }
        assertTrue(OpenNowSpread.cells(null, sacramento, 10_000.0, 8).isEmpty())
        assertTrue(OpenNowSpread.cells(view, sacramento, 10_000.0, 0).isEmpty())
    }

    @Test fun `a framed view smaller than the area searched still spreads over the area searched`() {
        val framed = box(sacramento, 3_000.0, 1_400.0) // the camera framed a few nearby results
        assertTrue(OpenNowSpread.cells(framed, sacramento, 10_000.0, 8).isEmpty())
        val area = OpenNowSpread.area(framed, sacramento, 58_000.0)!!
        assertEquals(8, OpenNowSpread.cells(area, sacramento, 10_000.0, 8).size)
        // No window: the view alone; neither: nothing.
        assertEquals(framed.toList(), OpenNowSpread.area(framed, sacramento, null)!!.toList())
        assertEquals(null, OpenNowSpread.area(null, sacramento, null))
    }
}
