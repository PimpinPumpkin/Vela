package app.vela.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConstrainedNetworkPrefTest {
    @Test fun constrainedLinkActivatesLowDataOnlyWhenPreferenceIsOn() {
        assertTrue(ConstrainedNetwork.effective(constrained = true, followLink = true))
        assertFalse(ConstrainedNetwork.effective(constrained = true, followLink = false))
        assertFalse(ConstrainedNetwork.effective(constrained = false, followLink = true))
        assertFalse(ConstrainedNetwork.effective(constrained = false, followLink = false))
    }
}
