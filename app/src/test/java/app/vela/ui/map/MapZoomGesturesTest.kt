package app.vela.ui.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MapZoomGesturesTest {

    @Test
    fun `opticalCenter matches unpadded and padded viewport centers`() {
        val (cx0, cy0) = MapZoomGestures.opticalCenter(1080, 2400, intArrayOf(0, 0, 0, 0))
        assertEquals(540f, cx0, 0.01f)
        assertEquals(1200f, cy0, 0.01f)

        // Portrait bottom sheet covering 800 px at the bottom shifts optical center up by 400 px
        val (cx1, cy1) = MapZoomGestures.opticalCenter(1080, 2400, intArrayOf(0, 0, 0, 800))
        assertEquals(540f, cx1, 0.01f)
        assertEquals(800f, cy1, 0.01f)

        // Landscape left panel covering 600 px on the left shifts optical center right by 300 px
        val (cx2, cy2) = MapZoomGestures.opticalCenter(2400, 1080, intArrayOf(600, 0, 0, 0))
        assertEquals(1500f, cx2, 0.01f)
        assertEquals(540f, cy2, 0.01f)
    }

    @Test
    fun `settleZoom always nudges within bounds without colliding at maxZoom`() {
        val mid = MapZoomGestures.settleZoom(14.0, 0.0, 22.0)
        assertNotEquals(14.0, mid, 0.0)
        assertEquals(14.0 + MapZoomGestures.SETTLE_ZOOM, mid, 1e-12)

        val atMax = MapZoomGestures.settleZoom(22.0, 0.0, 22.0)
        assertNotEquals(22.0, atMax, 0.0)
        assertTrue(atMax in 0.0..22.0)
        assertEquals(22.0 - MapZoomGestures.SETTLE_ZOOM, atMax, 1e-12)
    }
}
