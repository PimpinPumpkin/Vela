package app.vela.core.weather

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** REVIEW-A1-1: business/venue categories that merely sit near the word beach must not match. */
class SeaPolicyFixTest {

    @Test fun beachBusinessesDoNotApply() {
        for (c in listOf("Beach club", "Beach volleyball court", "Beach cleaning service", "Nudist club")) {
            assertFalse(c, SeaPolicy.appliesTo(c))
        }
    }

    @Test fun beachFormsStillApply() {
        for (c in listOf("Beach", "Nudist beach", "Naturist beach", "Bay beach", "Swimming area")) {
            assertTrue(c, SeaPolicy.appliesTo(c))
        }
    }
}
