package app.vela.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TransitLayerSettledTest {
    @Test fun `an answer counts for its own place only`() {
        TransitLayer.settle(doubleArrayOf(38.5, -121.8, 38.6, -121.7))
        TransitLayer.moved(38.54, -121.74)
        assertTrue("still there", TransitLayer.settled.value)
        TransitLayer.moved(51.53, -0.12)
        assertFalse("a jump away", TransitLayer.settled.value)
        TransitLayer.moved(38.54, -121.74)
        assertFalse("back, not answered again yet", TransitLayer.settled.value)
        TransitLayer.settle(null)
        TransitLayer.moved(1.0, 1.0)
        assertTrue("not asked at all, so nothing to wait for", TransitLayer.settled.value)
    }
}
