package app.vela.ui.place

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AreaPhotoTileTest {
    @Test fun firstTileIsTallAndLeavesTheNextPhotoPeeking() {
        val (w, h) = areaPhotoTileDp(328f)   // a 360 dp wide screen with 16 dp margins
        assertEquals(0.81, (w / h).toDouble(), 0.01)
        assertTrue(w < 328f && w > 240f)     // about 256 dp, so the next tile starts inside the 328 dp row
    }
}
