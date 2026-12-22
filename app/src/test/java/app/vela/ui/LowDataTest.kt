package app.vela.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LowDataTest {
    @Test fun `the switch or a constrained link turns low data mode on`() {
        assertFalse(LowData.active(constrained = false, chosen = false))
        assertTrue(LowData.active(constrained = true, chosen = false))
        assertTrue(LowData.active(constrained = false, chosen = true))
        assertTrue(LowData.active(constrained = true, chosen = true))
    }

    @Test fun `the switch is off until the user turns it on`() {
        assertFalse(LowData.on.value)
    }
}
