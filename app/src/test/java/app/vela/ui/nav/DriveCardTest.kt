package app.vela.ui.nav

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class DriveCardTest {
    @Test fun theButtonFillsContinuouslyAcrossTheCardDuration() {
        assertEquals(0f, cardFill(0L, 6_000L), 0.001f)
        assertEquals(0.5f, cardFill(2_820L, 6_000L), 0.002f)
        assertEquals(1f, cardFill(5_640L, 6_000L), 0.001f)
        assertEquals(1f, cardFill(6_000L, 6_000L), 0.001f)
    }

    @Test fun aSecondCardWaitsForTheFirst() {
        DriveCards.clear()
        val first = DriveCard("", ROUTE_CARD_MS)
        val second = DriveCard("b", CLOSED_CARD_MS)
        DriveCards.show(first)
        DriveCards.show(second)
        assertSame(first, DriveCards.shown.value)
        DriveCards.dismiss(first)
        assertNull(DriveCards.shown.value) // the bar is back in between
        DriveCards.advance()
        assertSame(second, DriveCards.shown.value)
        DriveCards.dismiss(first) // the card that left does not take the next one with it
        assertSame(second, DriveCards.shown.value)
        DriveCards.clear()
        assertNull(DriveCards.shown.value)
        assertNull(DriveCards.next.value)
    }

    @Test fun onlyTheFastestRouteOpensWithACard() {
        assertTrue(startsOnFastest(listOf(600.0, 700.0), 0))
        assertTrue(startsOnFastest(listOf(600.0), 0))
        assertFalse(startsOnFastest(listOf(600.0, 700.0), 1))
        assertFalse(startsOnFastest(listOf(600.0, 600.0), 1))
        assertFalse(startsOnFastest(listOf(600.0), -1))
        assertFalse(startsOnFastest(emptyList(), -1))
    }
}
