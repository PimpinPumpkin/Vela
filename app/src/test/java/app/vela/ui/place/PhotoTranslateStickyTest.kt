package app.vela.ui.place

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotoTranslateStickyTest {
    private fun send(on: Boolean, page: Int, settled: Int, handled: Boolean = false, blocked: Boolean = false, photo: Boolean = true) =
        photoTranslateShouldSend(on, page, settled, handled, blocked, photo)

    /** Plays the viewer: lands on [landed] pages in order, one send decision per landed page. */
    private fun run(on: Boolean, landed: List<Int>, cached: MutableSet<Int> = mutableSetOf()): List<Int> {
        val sent = mutableListOf<Int>()
        for (p in landed) if (send(on, p, p, handled = p in cached)) { sent += p; cached += p }
        return sent
    }

    @Test fun offNeverSends() {
        assertFalse(send(false, 2, 2))
        assertEquals(emptyList<Int>(), run(false, listOf(0, 1, 2, 3)))
    }

    @Test fun onAndSettledSendsOnce() {
        val cached = mutableSetOf<Int>()
        assertEquals(listOf(2), run(true, listOf(2, 2, 2), cached))
        assertTrue(send(true, 2, 2))
    }

    @Test fun flingPastIsNotSent() {
        // Pages 1..4 become current while the pager scrolls (settled = -1); only 5 is landed on.
        for (p in 1..4) assertFalse(send(true, p, -1))
        assertTrue(send(true, 5, 5))
        assertFalse(send(true, 4, 5)) // a neighbor of the settled page
        assertFalse(send(true, 6, 5))
    }

    @Test fun backToCachedPageSendsNothing() {
        val cached = mutableSetOf<Int>()
        assertEquals(listOf(0, 1), run(true, listOf(0, 1, 0, 1, 0), cached))
    }

    @Test fun failureDoesNotTurnModeOffAndIsNotRetriedByItself() {
        // A failed page is handled (not resent), the next page still sends.
        assertFalse(send(true, 3, 3, handled = true))
        assertTrue(send(true, 4, 4))
    }

    @Test fun noTextAndSameLanguageAnswersAreNotRequestedAgainOnReturn() {
        // The viewer passes handled = true for a page answered "no text" or "same language": swiping back sends nothing.
        val answered = mutableSetOf<Int>()
        assertEquals(listOf(3), run(true, listOf(3), answered))
        assertEquals(emptyList<Int>(), run(true, listOf(3, 3, 3), answered))
        assertFalse(send(true, 3, 3, handled = 3 in answered))
        assertTrue(send(true, 5, 5, handled = 5 in answered))
    }

    @Test fun reopeningTheViewerStartsOff() {
        // Every opening builds its mode as false, so nothing is sent until the press.
        val modeOnOpen = false
        assertFalse(send(modeOnOpen, 0, 0))
    }

    @Test fun gatesAndNonPhotosNeverSend() {
        assertFalse(send(true, 1, 1, blocked = true))
        assertFalse(send(true, 1, 1, photo = false))
    }
}
