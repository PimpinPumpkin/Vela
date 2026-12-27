package app.vela.core.media

import android.media.session.PlaybackState
import app.vela.core.media.MediaControls.Session
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The media strip's rules ([MediaControls]): which player it follows and what it offers. */
class MediaControlsTest {

    private val playing = Session(PlaybackState.STATE_PLAYING, titled = true)
    private val paused = Session(PlaybackState.STATE_PAUSED, titled = true)
    private val stopped = Session(PlaybackState.STATE_STOPPED, titled = true)

    @Test
    fun aPlayingSessionWinsOverOneAndroidRanksHigher() {
        assertEquals(1, MediaControls.pick(listOf(paused, playing)))
    }

    @Test
    fun withNothingPlayingTheFirstTitledSessionStays() {
        // A paused player keeps the strip, so a tap resumes it, as the phone's own controls do.
        assertEquals(0, MediaControls.pick(listOf(paused, stopped)))
        assertEquals(0, MediaControls.pick(listOf(stopped)))
    }

    @Test
    fun aSessionWithNoTrackOrAFailedOneIsNotShown() {
        assertNull(MediaControls.pick(listOf(Session(PlaybackState.STATE_PLAYING, titled = false))))
        assertNull(MediaControls.pick(listOf(Session(PlaybackState.STATE_ERROR, titled = true))))
        assertNull(MediaControls.pick(listOf(Session(PlaybackState.STATE_NONE, titled = true))))
        assertNull(MediaControls.pick(emptyList()))
        assertEquals(1, MediaControls.pick(listOf(Session(PlaybackState.STATE_ERROR, titled = true), paused)))
    }

    @Test
    fun bufferingAndSkippingCountAsPlaying() {
        // Between two tracks the button keeps showing Pause instead of flicking to Play.
        assertTrue(MediaControls.isPlaying(PlaybackState.STATE_BUFFERING))
        assertTrue(MediaControls.isPlaying(PlaybackState.STATE_SKIPPING_TO_NEXT))
        assertFalse(MediaControls.isPlaying(PlaybackState.STATE_PAUSED))
        assertFalse(MediaControls.isPlaying(PlaybackState.STATE_STOPPED))
    }

    @Test
    fun eachButtonNeedsItsAction() {
        val all = MediaControls.buttons(
            PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_SKIP_TO_PREVIOUS or
                PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SET_PLAYBACK_SPEED,
        )
        assertEquals(MediaControls.Buttons(previous = true, next = true, speed = true), all)
        // A player that takes no speed change, the usual music app: no speed button.
        val music = MediaControls.buttons(
            PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_SKIP_TO_PREVIOUS or PlaybackState.ACTION_SKIP_TO_NEXT,
        )
        assertEquals(MediaControls.Buttons(previous = true, next = true, speed = false), music)
        assertEquals(MediaControls.Buttons(previous = false, next = false, speed = false), MediaControls.buttons(0L))
    }

    @Test
    fun theSpeedButtonStepsUpAndWrapsToNormal() {
        assertEquals(1.25f, MediaControls.nextSpeed(1f), 0f)
        assertEquals(1.5f, MediaControls.nextSpeed(1.25f), 0f)
        assertEquals(2f, MediaControls.nextSpeed(1.75f), 0f)
        assertEquals(1f, MediaControls.nextSpeed(2f), 0f)
        // A speed set in the player itself goes to the step above it.
        assertEquals(1.75f, MediaControls.nextSpeed(1.65f), 0f)
        assertEquals(1f, MediaControls.nextSpeed(3f), 0f)
        assertEquals(1f, MediaControls.nextSpeed(0.8f), 0f)
    }
}
