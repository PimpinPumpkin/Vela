package app.vela.ui.place

import app.vela.ui.BingPhotos
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A photo goes to Bing only by a press on it. */
class PhotoTranslatePressTest {
    @After fun reset() { BingPhotos.on.value = true }

    private fun pressedThenSwiped(): PhotoTranslateState {
        val state = PhotoTranslateState(null)
        state.toggle(0, scrolling = false)
        state.settled(-1)
        state.settled(0)
        assertTrue(state.on)
        state.settled(-1)
        state.settled(1)
        return state
    }

    @Test fun withBingAnotherPhotoNeedsItsOwnPress() {
        BingPhotos.on.value = true
        val state = pressedThenSwiped()
        assertFalse(state.on)
        assertFalse(state.wants(1))
        state.toggle(1, scrolling = false)
        assertTrue(state.wants(1))
    }

    @Test fun onThePhoneAloneItStaysOn() {
        BingPhotos.on.value = false
        val state = pressedThenSwiped()
        assertTrue(state.on)
        assertTrue(state.wants(1))
    }
}
