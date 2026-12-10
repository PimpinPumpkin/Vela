package app.vela.car

import app.vela.core.model.LatLng
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CarViewBoxTest {
    // A view of downtown Davis, about 1 km a side.
    private val box = CarViewBox(38.540, -121.750, 38.550, -121.735)

    @Test
    fun keepsOnlyTheStretchOnTheSnapshot() {
        // A line north up the middle of the view, from 2 km south to 2 km north.
        val poly = (0..8).map { LatLng(38.527 + it * 0.005, -121.742) }
        val keep = box.keep(poly, poly.indices, poly.first(), poly.last())
        // 38.527, .532, .537 | .542, .547 | .552, ...: the points inside, and the one either side
        // that their segments run to.
        assertArrayEquals(booleanArrayOf(false, false, true, true, true, true, false, false, false), keep)
    }

    @Test
    fun aLongSegmentAcrossTheViewIsKept() {
        // Freeway vertices far apart: both ends off the view, the line between crosses it.
        val poly = listOf(LatLng(38.53, -121.80), LatLng(38.56, -121.70), LatLng(38.60, -121.60))
        val keep = box.keep(poly, poly.indices, poly.first(), poly.last())
        assertArrayEquals(booleanArrayOf(true, true, false), keep)
    }

    @Test
    fun theGivenEndsReplaceTheLinesOwn() {
        // The driven part ends at the arrow, which is on the view though the line's next vertex is not.
        val poly = listOf(LatLng(38.50, -121.742), LatLng(38.51, -121.742), LatLng(38.60, -121.742))
        val keep = box.keep(poly, 0..1, poly[0], LatLng(38.545, -121.742))
        assertArrayEquals(booleanArrayOf(true, true), keep)
        assertArrayEquals(booleanArrayOf(false, false), box.keep(poly, 0..1, poly[0], poly[1]))
    }

    @Test
    fun aGlyphOffTheViewIsSkipped() {
        assertTrue(box.contains(LatLng(38.545, -121.74)))
        assertFalse(box.contains(LatLng(38.56, -121.74)))
        assertFalse(box.contains(LatLng(38.545, -121.73)))
    }

    @Test
    fun theBoxIsTheCornersWithAMargin() {
        val b = CarViewBox.around(
            listOf(LatLng(38.54, -121.75), LatLng(38.54, -121.74), LatLng(38.55, -121.75), LatLng(38.55, -121.74)),
        )
        assertNotNull(b)
        b!!
        assertEquals(38.54 - 0.0025, b.south, 1e-9)
        assertEquals(38.55 + 0.0025, b.north, 1e-9)
        assertEquals(-121.75 - 0.0025, b.west, 1e-9)
        assertEquals(-121.74 + 0.0025, b.east, 1e-9)
    }

    @Test
    fun noGroundAtACornerDrawsEverything() {
        assertNull(CarViewBox.around(listOf(LatLng(38.54, -121.75), null, LatLng(38.55, -121.75), LatLng(38.55, -121.74))))
        assertNull(CarViewBox.around(listOf(LatLng(38.54, -121.75), LatLng(Double.NaN, 0.0), LatLng(38.55, -121.75), LatLng(38.55, -121.74))))
        // Across the antimeridian the box would cover the world the wrong way round.
        assertNull(CarViewBox.around(listOf(LatLng(0.0, 179.9), LatLng(0.0, -179.9), LatLng(0.1, 179.9), LatLng(0.1, -179.9))))
    }

    @Test
    fun theNoRoutePlateCamerasAreReadForTheViewGrownByHalf() {
        val view = CarViewBox(38.54, -121.75, 38.55, -121.74)
        val p = view.padded()
        assertEquals(38.535, p.south, 1e-9)
        assertEquals(38.555, p.north, 1e-9)
        assertEquals(-121.755, p.west, 1e-9)
        assertEquals(-121.735, p.east, 1e-9)
        // The same view, and one moved a little, keep the cameras read.
        assertTrue(p.serves(view))
        assertTrue(p.serves(CarViewBox(38.543, -121.75, 38.553, -121.74)))
        // Moved so its center leaves the middle half: read again.
        assertFalse(p.serves(CarViewBox(38.546, -121.75, 38.556, -121.74)))
        // Zoomed out past the box, the center unmoved: read again.
        assertFalse(p.serves(CarViewBox(38.53, -121.76, 38.56, -121.73)))
    }
}
