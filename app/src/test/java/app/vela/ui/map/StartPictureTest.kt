package app.vela.ui.map

import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which start opens with the picture of the last one, and where the picture lies. */
class StartPictureTest {
    private val davis = LatLng(38.5449, -121.7405)
    private fun shot(at: LatLng = davis, key: String = "dark", zoom: Double = 15.5) = StartPicture.Shot(key, at, zoom, 360f, 802f, 0L, null)

    @Test fun `the picture lies on its ground`() {
        val zoom = 15.5
        val density = 1.75f
        val east = LatLng(davis.lat, davis.lng + 360.0 / (512.0 * Math.pow(2.0, zoom) * density)) // one pixel
        val s = StartPicture.shift(davis, east, zoom, density)
        assertEquals(1f, s[0], 0.05f)
        assertEquals(0f, s[1], 0.05f)
        assertTrue("north is up", StartPicture.shift(davis, LatLng(davis.lat + 0.001, davis.lng), zoom, density)[1] < 0)
    }

    @Test fun `only the same view in the same look opens with it`() {
        fun fits(s: StartPicture.Shot, at: LatLng = davis, zoom: Double = 15.5) = StartPicture.fits(s, "dark", at, zoom, 1.75f, 720)
        assertTrue(fits(shot()))
        assertTrue("a fix a few meters off", fits(shot(), LatLng(38.5450, -121.7404)))
        assertFalse("another town", fits(shot(), LatLng(38.5816, -121.4944)))
        assertFalse("a street further", fits(shot(), LatLng(38.5469, -121.7405)))
        assertFalse("by day", fits(shot(key = "light")))
        assertFalse("another zoom", fits(shot(zoom = 15.0)))
    }

    @Test fun `what keeps a view from being copied is named`() {
        fun why(plain: Boolean = true, zoomOff: Double = 0.0, bearing: Double = 0.0) = StartPicture.whyNot(plain, true, false, zoomOff, 0.0, bearing)
        assertEquals(null, why())
        assertEquals("a hair off north is north", null, why(bearing = 359.999999))
        assertEquals("turned", why(bearing = 4.0))
        assertEquals("not the plain map", why(plain = false))
        assertEquals("not at the opening zoom", why(zoomOff = -1.0))
        assertEquals("the start did not open on the user", why(zoomOff = Double.NaN))
    }

    /** A switch whose holder a worker makes while the screen composes cannot be read in that composition's snapshot. */
    @Test fun `a switch made meanwhile on another thread can be read for the picture`() {
        val screen = androidx.compose.runtime.snapshots.Snapshot.takeMutableSnapshot()
        try {
            var made: androidx.compose.runtime.State<Boolean>? = null
            Thread { made = androidx.compose.runtime.mutableStateOf(true) }.apply { start(); join() }
            screen.enter {
                assertTrue("the fault itself", runCatching { made!!.value }.exceptionOrNull() is IllegalStateException)
                assertTrue(androidx.compose.runtime.snapshots.Snapshot.global { made!!.value })
            }
        } finally {
            screen.dispose()
        }
    }
}
