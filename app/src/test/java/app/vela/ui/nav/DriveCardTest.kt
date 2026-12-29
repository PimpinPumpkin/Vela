package app.vela.ui.nav

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class DriveCardTest {
    @Test fun theButtonFillsContinuouslyAcrossTheCardDuration() {
        assertEquals(0f, cardFill(0L, 6_000L), 0.001f)
        assertEquals(0.5f, cardFill(2_820L, 6_000L), 0.002f)
        assertEquals(1f, cardFill(5_640L, 6_000L), 0.001f)
        assertEquals(1f, cardFill(6_000L, 6_000L), 0.001f)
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
