package app.vela.ui.place

import app.vela.core.model.LatLng
import app.vela.core.model.Place
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GuideAwardsTest {
    private val paris = LatLng(48.853573, 2.38069)

    @Test fun `restaurants are eligible, shops, pins and museums are not`() {
        assertTrue(GuideAwards.eligible(Place("g1", "Septime", paris, category = "French restaurant")))
        assertFalse(GuideAwards.eligible(Place("pin:1", "Dropped pin", paris, category = "French restaurant")))
        assertFalse(GuideAwards.eligible(Place("g2", "Monoprix", paris, category = "Supermarket")))
        assertFalse(GuideAwards.eligible(Place("g3", "Louvre", paris, category = "Art museum")))
    }
}
