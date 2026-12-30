package app.vela.ui.map

import app.vela.core.model.LatLng
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Directions planned from a last known position ([PreviewStart]): Sacramento, with the phone in Davis. */
class PreviewStartTest {
    private val sacramento = LatLng(38.5718, -121.4795)
    private val davis = LatLng(38.5449, -121.7405)

    @Test fun `the first live fix elsewhere asks once`() {
        val p = PreviewStart()
        p.asked(sacramento, live = false)
        assertTrue(p.onFix(davis, 8.0))
        p.asked(davis, live = true) // the chooser's own ask, from the live fix
        assertFalse(p.onFix(sacramento, 8.0))
    }

    @Test fun `a fix near the start settles it`() {
        val p = PreviewStart()
        p.asked(davis, live = false)
        assertFalse(p.onFix(LatLng(38.5455, -121.7405), 8.0)) // 67 m
        assertFalse(p.onFix(sacramento, 8.0)) // driven there since: not the preview's business
    }

    @Test fun `routes from a live fix or a chosen start wait for nothing`() {
        val p = PreviewStart()
        p.asked(sacramento, live = false)
        p.asked(sacramento, live = true)
        assertFalse(p.onFix(davis, 8.0))
    }

    @Test fun `a start with no position at all takes the first fix`() {
        val p = PreviewStart()
        p.asked(null, live = false)
        assertTrue(p.onFix(davis, 8.0))
        assertFalse(p.onFix(sacramento, 8.0))
    }

    @Test fun `a coarse fix moves the start and a better one can move it again`() {
        val p = PreviewStart()
        p.asked(sacramento, live = false)
        val coarse = LatLng(38.5600, -121.7600) // 2.4 km from the car
        assertTrue(p.onFix(coarse, 1_500.0))
        p.asked(coarse, live = true)
        assertFalse("inside the coarse fix's own circle", p.onFix(LatLng(38.5650, -121.7600), 1_500.0))
        assertTrue(p.onFix(davis, 10.0))
        assertFalse(p.onFix(sacramento, 10.0))
    }
}
