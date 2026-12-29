package app.vela.ui.place

import app.vela.core.model.TravelMode
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Public transport collapses to its header and mode tabs with no full-width Start bar. */
class TransitCollapsedBarTest {

    @Test fun `transit mode has no collapsed Start button while drive walk and bike keep it`() {
        assertFalse(directionsHasCollapsedStart(TravelMode.TRANSIT))
        assertTrue(directionsHasCollapsedStart(TravelMode.DRIVE))
        assertTrue(directionsHasCollapsedStart(TravelMode.WALK))
        assertTrue(directionsHasCollapsedStart(TravelMode.BICYCLE))
    }
}
