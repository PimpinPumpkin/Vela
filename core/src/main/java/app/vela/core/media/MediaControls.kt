package app.vela.core.media

import android.media.session.PlaybackState

/**
 * The rules of the drive's media strip (SPEC 10.2, Drive chrome): which player it follows, which
 * buttons it shows and the speeds its speed button steps through. The strip reads the players'
 * media sessions, the same ones the phone's own media controls show.
 */
object MediaControls {

    /** One player's session as the strip sees it: its [PlaybackState] state and whether it names
     *  what is playing. */
    data class Session(val state: Int, val titled: Boolean)

    /** The buttons beside the title. Play and pause is always there: every media session takes it. */
    data class Buttons(val previous: Boolean, val next: Boolean, val speed: Boolean)

    /** The steps of the speed button, in order. A tap goes to the next one above the current
     *  speed, and from the last back to the first. */
    val SPEEDS = floatArrayOf(1f, 1.25f, 1.5f, 1.75f, 2f)

    /**
     * The session the strip follows, by index, in the order Android lists them (the one it ranks
     * first, first): the first one playing, else the first one that names a track and has not
     * failed. Null hides the strip.
     */
    fun pick(sessions: List<Session>): Int? {
        val playing = sessions.indexOfFirst { it.titled && isPlaying(it.state) }
        if (playing >= 0) return playing
        return sessions.indexOfFirst { it.titled && it.state != PlaybackState.STATE_NONE && it.state != PlaybackState.STATE_ERROR }
            .takeIf { it >= 0 }
    }

    /** True for the states in which the player is playing or about to: the strip shows Pause. */
    fun isPlaying(state: Int): Boolean = when (state) {
        PlaybackState.STATE_PLAYING,
        PlaybackState.STATE_BUFFERING,
        PlaybackState.STATE_CONNECTING,
        PlaybackState.STATE_FAST_FORWARDING,
        PlaybackState.STATE_REWINDING,
        PlaybackState.STATE_SKIPPING_TO_NEXT,
        PlaybackState.STATE_SKIPPING_TO_PREVIOUS,
        PlaybackState.STATE_SKIPPING_TO_QUEUE_ITEM -> true
        else -> false
    }

    /** The buttons for a session's [PlaybackState.getActions]: each one only when the player
     *  says it takes it. */
    fun buttons(actions: Long): Buttons = Buttons(
        previous = (actions and PlaybackState.ACTION_SKIP_TO_PREVIOUS) != 0L,
        next = (actions and PlaybackState.ACTION_SKIP_TO_NEXT) != 0L,
        speed = (actions and PlaybackState.ACTION_SET_PLAYBACK_SPEED) != 0L,
    )

    /** The speed after [current] on the speed button: the next step above it, or the first. A
     *  speed set in the player between two steps goes to the step above it. */
    fun nextSpeed(current: Float): Float = SPEEDS.firstOrNull { it > current + 0.01f } ?: SPEEDS[0]
}
