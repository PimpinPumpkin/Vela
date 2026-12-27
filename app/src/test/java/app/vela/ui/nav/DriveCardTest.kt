package app.vela.ui.nav

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class DriveCardTest {
    @Test fun theButtonFillsOverTheFirstSixTenths() {
        assertEquals(0f, cardFill(0L, 6_000L), 0.001f)
        assertEquals(0.5f, cardFill(1_800L, 6_000L), 0.001f)
        assertEquals(1f, cardFill(3_600L, 6_000L), 0.001f)
        assertEquals(1f, cardFill(5_900L, 6_000L), 0.001f)
    }

    @Test fun aCardThatLeftDoesNotTakeTheNextOneWithIt() {
        val first = DriveCard("a", CLOSED_CARD_MS) {}
        val second = DriveCard("b", CLOSED_CARD_MS) {}
        DriveCards.show(first)
        DriveCards.show(second)
        DriveCards.dismiss(first)
        assertSame(second, DriveCards.shown.value)
        DriveCards.clear()
        assertNull(DriveCards.shown.value)
    }
}
