package app.vela.ui.map

import app.vela.core.model.LatLng
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Issue #1003: Back from a place opened out of a results list returns to the view the results
 *  had, and a result pin tapped with the zoom switch off moves the map only as far as it must. */
class ResultCameraTest {
    private val results = listOf("Davis pizza 1", "Davis pizza 2", "Davis pizza 3")
    private val wide = ResultCamera.View(38.55, -121.74, 13.2, 0.0, 0.0)
    private val close = ResultCamera.View(38.544, -121.74, 15.5, 0.0, 0.0)

    @Test fun `closing a place opened from the results returns the view they had`() {
        val cam = ResultCamera<String>()
        assertNull(cam.pass(placeOpen = false, pins = results) { close })
        assertNull("opening keeps the view, it does not move", cam.pass(true, results) { wide })
        assertNull(cam.pass(true, results) { close })
        assertEquals(wide, cam.pass(false, results) { close })
        assertNull("once", cam.pass(false, results) { close })
    }

    @Test fun `a map moved by hand while the place was open stays where it was put`() {
        val cam = ResultCamera<String>()
        cam.pass(false, results) { close }
        cam.pass(true, results) { wide }
        cam.movedByHand()
        assertNull(cam.pass(false, results) { close })
    }

    @Test fun `a hand move before the place opened does not count`() {
        val cam = ResultCamera<String>()
        cam.pass(false, results) { close }
        cam.movedByHand()
        cam.pass(true, results) { wide }
        assertEquals(wide, cam.pass(false, results) { close })
    }

    @Test fun `tapping from place to place keeps the view from before the first`() {
        val cam = ResultCamera<String>()
        cam.pass(false, results) { close }
        cam.pass(true, results) { wide }
        // The next pin opens over the first place: still open, nothing new is kept.
        cam.pass(true, results) { close }
        assertEquals(wide, cam.pass(false, results) { close })
    }

    @Test fun `a place opened on the bare map has nothing to return to`() {
        val cam = ResultCamera<String>()
        cam.pass(false, emptyList()) { wide }
        cam.pass(true, listOf("the place itself")) { wide }
        assertNull(cam.pass(false, emptyList()) { close })
    }

    @Test fun `a new search while the place was open is framed as its own`() {
        val cam = ResultCamera<String>()
        cam.pass(false, results) { close }
        cam.pass(true, results) { wide }
        assertNull(cam.pass(false, listOf("Sacramento coffee 1")) { close })
        assertNull("results cleared", ResultCamera<String>().also { c ->
            c.pass(false, results) { close }
            c.pass(true, results) { wide }
        }.pass(false, emptyList()) { close })
    }

    @Test fun `a fuel price that lands while the place is open leaves the results the same`() {
        val cam = ResultCamera<String> { a, b -> a.map { it.substringBefore('|') } == b.map { it.substringBefore('|') } }
        val before = listOf("Davis gas 1", "Davis gas 2")
        cam.pass(false, before) { close }
        cam.pass(true, before) { wide }
        assertEquals(wide, cam.pass(false, listOf("Davis gas 1|4.19", "Davis gas 2")) { close })
    }

    @Test fun `the rule`() {
        assertTrue(ResultCamera.restoresOnBack(kept = true, movedByHand = false, sameResults = true))
        assertFalse(ResultCamera.restoresOnBack(kept = true, movedByHand = true, sameResults = true))
        assertFalse(ResultCamera.restoresOnBack(kept = false, movedByHand = false, sameResults = true))
        assertFalse(ResultCamera.restoresOnBack(kept = true, movedByHand = false, sameResults = false))
    }

    @Test fun `a pin already clear of the sheet and the bar does not move`() {
        val box = floatArrayOf(88f, 400f, 992f, 1100f)
        assertArrayEquals(floatArrayOf(0f, 0f), ResultCamera.panToClear(500f, 700f, box), 0f)
        assertArrayEquals("on the edge is inside", floatArrayOf(0f, 0f), ResultCamera.panToClear(88f, 1100f, box), 0f)
    }

    @Test fun `a pin under the sheet comes up to its edge, and no farther`() {
        val box = floatArrayOf(88f, 400f, 992f, 1100f)
        assertArrayEquals(floatArrayOf(0f, -300f), ResultCamera.panToClear(500f, 1400f, box), 0f)
    }

    @Test fun `a pin at a screen edge or under the bar moves in by what it lacks`() {
        val box = floatArrayOf(88f, 400f, 992f, 1100f)
        assertArrayEquals(floatArrayOf(78f, 0f), ResultCamera.panToClear(10f, 700f, box), 0f)
        assertArrayEquals(floatArrayOf(-58f, 150f), ResultCamera.panToClear(1050f, 250f, box), 0f)
    }

    @Test fun `with no room on an axis the pin goes to its middle`() {
        assertArrayEquals(floatArrayOf(0f, -50f), ResultCamera.panToClear(500f, 350f, floatArrayOf(0f, 400f, 1000f, 200f)), 0f)
    }

    @Test fun `the box keeps clear of the sheet, the side panel and the search bar`() {
        // Portrait, 2.75x: a 2200 px map, the place sheet's 56%.
        val p = ResultCamera.clearBox(1080f, 2200f, 0, 1232, 66, 2.75f, landscape = false)
        assertEquals(88f, p[0], 0.01f)
        assertEquals(66f + 330f, p[1], 0.01f)
        assertEquals(1080f - 88f, p[2], 0.01f)
        assertEquals(2200f - 1232f - 66f, p[3], 0.01f)
        // Landscape: the panel on the left, no sheet under the map, no search bar over it.
        val l = ResultCamera.clearBox(2200f, 1080f, 1232, 0, 66, 2.75f, landscape = true)
        assertEquals(1232f + 88f, l[0], 0.01f)
        assertEquals(66f + 154f, l[1], 0.01f)
        assertEquals(1080f - 66f, l[3], 0.01f)
    }

    @Test fun `a tap matches the place it opened, once and only while fresh`() {
        val pin = LatLng(38.5449, -121.7405)
        val cam = ResultCamera<String>()
        val tap = ResultCamera.Tap(pin, LatLng(38.55, -121.74), 540f, 550f, atMs = 1_000)
        cam.tapped(tap)
        assertSame(tap, cam.takeTap(pin, 1_200))
        assertNull("taken", cam.takeTap(pin, 1_300))
        cam.tapped(tap)
        assertNull("another place", cam.takeTap(LatLng(38.5458, -121.7405), 1_200))
        assertNull("let go by the miss", cam.takeTap(pin, 1_200))
        cam.tapped(tap)
        assertNull("stale", cam.takeTap(pin, 1_000 + ResultCamera.TAP_MS + 1))
        cam.tapped(tap)
        assertNotNull(cam.takeTap(pin, 1_000 + ResultCamera.TAP_MS))
    }
}
