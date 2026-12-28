package app.vela.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConstrainedNetworkTest {
    private fun constrained(sdk: Int, notConstrained: Boolean?, systemMarks: Boolean = true, satellite: Boolean = false) =
        ConstrainedNetwork.constrained(sdk, satellite, systemMarks, notConstrained)

    @Test fun `Android 14 that knows the capability name is not constrained by its absence`() {
        assertFalse(constrained(34, notConstrained = false))
        assertFalse(constrained(34, notConstrained = false, systemMarks = false))
    }

    @Test fun `Android 16 without the capability is constrained`() {
        assertTrue(constrained(36, notConstrained = false))
    }

    @Test fun `Android 16 with the capability is not constrained`() {
        assertFalse(constrained(36, notConstrained = true))
    }

    @Test fun `Android 16 that marks no network with it, or has no such name, is not constrained`() {
        assertFalse(constrained(36, notConstrained = false, systemMarks = false))
        assertFalse(constrained(36, notConstrained = null))
    }

    @Test fun `satellite is constrained whatever the capability says`() {
        assertTrue(constrained(35, notConstrained = null, systemMarks = false, satellite = true))
        assertTrue(constrained(36, notConstrained = true, satellite = true))
    }
}
