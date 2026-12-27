package app.vela.ui

import app.vela.core.model.AboutSection
import org.junit.Assert.assertEquals
import org.junit.Test

class ShowAccessibilityTest {
    @Test
    fun offLeavesOutWheelchairLinesAndTheirGroup() {
        val about = listOf(
            AboutSection("Accessibility", listOf("Wheelchair accessible entrance")),
            AboutSection("Amenities", listOf("Restroom", "Wheelchair-accessible restroom")),
            AboutSection("Ausstattung", listOf("Rollstuhlgerechter Eingang", "WLAN")),
        )
        assertEquals(listOf(AboutSection("Amenities", listOf("Restroom")), AboutSection("Ausstattung", listOf("WLAN"))), ShowAccessibility.without(about))
    }
}
