package app.vela.ui.nav

import app.vela.core.nav.TurnCard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CurrentShieldTest {
    @Test fun `the live card shows the road being driven`() {
        assertEquals("I 80", TurnCard.currentShield("I 80", false, emptyList(), false))
    }

    @Test fun `a swiped-ahead step shows no shield for where the car is`() {
        assertNull(TurnCard.currentShield("I 80", false, emptyList(), true))
    }

    @Test fun `rerouting and a step showing the same route leave it off`() {
        assertNull(TurnCard.currentShield("I 80", true, emptyList(), false))
        assertNull(TurnCard.currentShield("I 80", false, listOf(Sign(isExit = false, label = "I 80")), false))
    }
}
