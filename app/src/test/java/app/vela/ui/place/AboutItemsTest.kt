package app.vela.ui.place

import app.vela.core.model.AboutSection
import org.junit.Assert.assertEquals
import org.junit.Test

class AboutItemsTest {
    @Test fun whatThePlaceHasComesFirstTwoToARow() {
        val rows = aboutRows(AboutSection("Service options", listOf("Dine-in"), listOf("Delivery", "Takeout")))
        assertEquals(listOf(listOf("Dine-in" to true, "Delivery" to false), listOf("Takeout" to false)), rows)
    }

    @Test fun aLongLabelGetsTheWholeWidth() {
        val rows = aboutRows(AboutSection("Services", listOf("Sunday: 7:30 AM, 9 AM, 11 AM, 5 PM and 7:30 PM", "Parking")))
        assertEquals(listOf(1, 1), rows.map { it.size })
    }

    @Test fun whatIsMissingIsNoHighlight() {
        assertEquals(listOf("Dine-in"), attributeHighlights(listOf(AboutSection("Service options", listOf("Dine-in"), listOf("Delivery")))))
    }
}
