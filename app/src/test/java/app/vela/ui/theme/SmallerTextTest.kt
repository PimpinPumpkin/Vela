package app.vela.ui.theme

import org.junit.Assert.assertEquals
import org.junit.Test

class SmallerTextTest {
    @Test fun smallerTextIsMaterialsOwnSizeWithoutSpacing() {
        val small = velaTypography(smaller = true)
        assertEquals(16f, small.bodyLarge.fontSize.value, 0f)
        assertEquals(0f, small.bodyLarge.letterSpacing.value, 0f)
        assertEquals(22f, small.titleLarge.fontSize.value, 0f)
        val large = velaTypography()
        assertEquals(16f * 1.12f, large.bodyLarge.fontSize.value, 0.01f)
        assertEquals(0.5f, large.bodyLarge.letterSpacing.value, 0f)
    }
}
