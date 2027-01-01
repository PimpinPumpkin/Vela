package app.vela.ui.place

import org.junit.Assert.assertEquals
import org.junit.Test

/** Where the directions sheet settles ([directionsDetent]): its bar, the transit tab's resting
 *  height, the full height. */
class DirectionsDetentTest {
    private val transit = listOf(0f, 270f, 530f)
    private val drive = listOf(0f, 530f, 530f)

    @Test fun `a flick goes to the next height its way`() {
        assertEquals(530f, directionsDetent(270f, 300f, 1, transit))
        assertEquals(270f, directionsDetent(40f, 60f, 1, transit))
        assertEquals(270f, directionsDetent(530f, 400f, -1, transit))
        assertEquals(0f, directionsDetent(270f, 200f, -1, transit))
    }

    @Test fun `a slow release goes to the nearest`() {
        assertEquals(270f, directionsDetent(300f, 310f, 0, transit))
        assertEquals(530f, directionsDetent(420f, 430f, 0, transit))
        assertEquals(0f, directionsDetent(100f, 90f, 0, transit))
    }

    @Test fun `a sheet that rests open has two heights`() {
        assertEquals(530f, directionsDetent(100f, 120f, 1, drive))
        assertEquals(0f, directionsDetent(500f, 480f, -1, drive))
        assertEquals(530f, directionsDetent(300f, 290f, 0, drive))
    }

    private fun assertEquals(want: Float, got: Float) = assertEquals(want, got, 0.01f)
}
