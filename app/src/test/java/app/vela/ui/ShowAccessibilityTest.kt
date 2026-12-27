package app.vela.ui

import app.vela.core.model.AboutSection
import org.junit.Assert.assertEquals
import org.junit.Test

class ShowAccessibilityTest {
    @Test
    fun offLeavesOutWheelchairLinesAndAGroupOfNothingElse() {
        val about = listOf(
            AboutSection("Accessibility", listOf("Wheelchair accessible entrance")),
            AboutSection("Accessibility", listOf("Assisted listening devices", "Wheelchair accessible seating")),
            AboutSection("Amenities", listOf("Restroom", "Wheelchair-accessible restroom")),
            AboutSection("Ausstattung", listOf("Rollstuhlgerechter Eingang", "WLAN")),
        )
        val left = listOf(
            AboutSection("Accessibility", listOf("Assisted listening devices")),
            AboutSection("Amenities", listOf("Restroom")),
            AboutSection("Ausstattung", listOf("WLAN")),
        )
        assertEquals(left, ShowAccessibility.without(about))
    }
}
