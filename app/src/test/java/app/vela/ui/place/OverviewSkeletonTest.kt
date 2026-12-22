package app.vela.ui.place

import app.vela.core.data.PinTitle
import app.vela.core.model.LatLng
import app.vela.core.model.Place
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What stands in for a section while a tap is looked up, and what a dropped pin is titled (OverviewSkeleton.kt). */
class OverviewSkeletonTest {
    private val at = LatLng(38.5449, -121.7405)
    private val bare = Place(id = "poi:1", name = "Coffee House", location = at)
    private fun pin(name: String, address: String? = null) = Place(id = "pin:1", name = name, location = at, address = address)

    @Test fun `only a section with nothing in hand is a placeholder`() {
        assertTrue(detailsSkeletonShown(bare, resolving = true))
        assertTrue(bodySkeletonShown(bare, resolving = true))
        assertFalse(detailsSkeletonShown(bare.copy(category = "Cafe"), resolving = true))
        assertFalse(bodySkeletonShown(bare.copy(address = "123 F St, Davis, CA"), resolving = true))
        assertFalse(bodySkeletonShown(bare.copy(phone = "530-555-0100"), resolving = true))
    }

    @Test fun `nothing is a placeholder once the lookup ended`() {
        assertFalse(detailsSkeletonShown(bare, resolving = false))
        assertFalse(bodySkeletonShown(bare, resolving = false))
    }

    @Test fun `a pin with no house at its point is titled with its coordinates`() {
        val dms = PinTitle.formatDms(at)
        assertEquals(dms, pinSheetTitle(pin("Dropped pin"), "Dropped pin"))
        assertEquals(dms, pinSheetTitle(pin("Covell Blvd", "Covell Blvd, Davis, CA 95616"), "Dropped pin"))
    }

    @Test fun `a house, a name of your own and any other place keep their name`() {
        assertEquals("123 F St", pinSheetTitle(pin("123 F St", "123 F St, Davis, CA 95616"), "Dropped pin"))
        assertEquals("Trailhead", pinSheetTitle(pin("Trailhead", "Covell Blvd, Davis, CA 95616"), "Dropped pin"))
        assertEquals("Coffee House", pinSheetTitle(bare, "Dropped pin"))
    }

    @Test fun `pins and house numbers hold no room for a rating or photos`() {
        assertTrue(isPointPlace(pin("Dropped pin")))
        assertTrue(isPointPlace(bare.copy(id = "addr:123@1,2")))
        assertFalse(isPointPlace(bare))
    }
}
