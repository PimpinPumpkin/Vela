package app.vela.ui.place

import app.vela.ui.Units
import org.junit.Assert.assertEquals
import org.junit.Test

/** Google's temperature pair text on the "When to visit" card . */
class AreaWhenVisitUiTest {
    @Test fun pairsReadLikeGoogle() {
        Units.imperial.value = false
        assertEquals("4\u00b0 / -0\u00b0", areaTempPair(4.2, -0.3))
        assertEquals("3\u00b0 / -2\u00b0", areaTempPair(3.0, -2.0))
        assertEquals("10\u00b0 / 4\u00b0", areaTempPair(10.0, 4.0))
        assertEquals("1\u00b0 / 0\u00b0", areaTempPair(1.0, 0.2))
    }
}
