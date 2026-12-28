package app.vela.ui.place

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FootFlatTest {
    @Test fun smallRiseAndFallIsMostlyFlat() {
        assertTrue(mostlyFlat(3.0, 14.0))
        assertTrue(mostlyFlat(0.0, 0.0))
    }

    @Test fun aRealClimbOrDropIsNot() {
        assertFalse(mostlyFlat(15.0, 0.0))
        assertFalse(mostlyFlat(2.0, 87.0))
    }
}
