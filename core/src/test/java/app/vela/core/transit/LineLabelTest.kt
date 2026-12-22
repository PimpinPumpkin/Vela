package app.vela.core.transit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LineLabelTest {
    @Test fun aSixDigitNumberIsAnIdentifier() {
        assertTrue(LineLabel.isIdLike("164151"))
        assertTrue(LineLabel.isIdLike("6215791"))
        assertFalse(LineLabel.isIdLike("7016")) // a four digit route number is a route
        assertFalse(LineLabel.isIdLike("11-1"))
        assertFalse(LineLabel.isIdLike("JY"))
    }

    @Test fun theShortNameStandsUnlessItIsAnIdentifier() {
        assertEquals("JY", LineLabel.of("JY", "Yamanote Line"))
        assertEquals("717", LineLabel.of("717"))
        assertEquals("Yamanote", LineLabel.of("6215791", "Yamanote Line"))
        assertEquals("Chuo", LineLabel.of("164151", "Chuo Line"))
    }

    @Test fun noLongNameMeansNoText() {
        assertEquals("", LineLabel.of("6215791"))
        assertEquals("", LineLabel.of("", "6215791"))
        assertEquals("", LineLabel.of("  "))
    }

    @Test fun longNamesShorten() {
        assertEquals("Yamanote", LineLabel.shorten("Yamanote Line"))
        assertEquals("STLC", LineLabel.shorten("Saikyo Takasaki Local Commuter"))
        assertEquals("Tokaidoo", LineLabel.shorten("Tokaidooooooo"))
    }
}
