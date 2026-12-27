package app.vela.ui.place

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StandInKeyTest {
    private val stored = "https://lh3.googleusercontent.com/p/davis-union=w600-h450-k-no"
    private val grid = "https://lh3.googleusercontent.com/p/davis-union=w520"
    private val strip = "https://lh3.googleusercontent.com/p/davis-union=w543"

    @Test
    fun whatThePlacePageDrewStandsForTheViewers() {
        assertEquals(grid, standInKey(stored, 543) { it == grid || it == strip })
        assertEquals(strip, standInKey(stored, 543) { it == strip })
        assertEquals(stored, standInKey(stored, 543) { it == stored })
    }

    @Test
    fun anotherPhotoDoesNotStandIn() {
        assertNull(standInKey(stored, 543) { false })
        assertNull(standInKey(stored, 543) { it == "https://lh3.googleusercontent.com/p/davis-arch=w520" })
    }
}
