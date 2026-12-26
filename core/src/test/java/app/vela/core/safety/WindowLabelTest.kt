package app.vela.core.safety

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate

/** A 12 month window is labeled with 12 months, never 13 ("Oct 2025 to Oct 2026"). */
class WindowLabelTest {
    @Test fun `the label spans twelve calendar months ending with the window's month`() {
        assertEquals("Nov 2025 to Oct 2026", SafetyWindow(LocalDate.of(2026, 10, 15)).periodLabel())
        assertEquals("Jan 2026 to Dec 2026", SafetyWindow(LocalDate.of(2026, 12, 1)).periodLabel())
    }

    @Test fun `a source running a month behind shifts both ends`() {
        assertEquals("Oct 2025 to Sep 2026", SafetyWindow(LocalDate.of(2026, 10, 15)).periodLabel(1))
    }
}
