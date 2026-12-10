package app.vela.core.voice

import java.util.concurrent.atomic.AtomicInteger

/**
 * Starts a line now, or after the focus lead when audio focus was just requested
 * (`VoiceGuide.FOCUS_LEAD_MS`), and drops a waiting line when the voice is stopped before its
 * lead is over. A stop or a mute cuts the line being spoken and drops the queue; a line still
 * waiting out its lead is part of that queue, so a prompt asked just before the mute button is
 * pressed does not speak after it. [post] runs a block after a delay (the voice's main-thread
 * handler).
 *
 * Lines keep the order they were asked in. A line asked while another waits out its lead waits
 * behind it, though focus is held by then: started at once, "In 500 feet, turn left" played
 * before the "You've reached" asked just ahead of it, and an interrupting line asked second cut
 * off the line asked first. An interrupting line still cuts what is playing when its turn comes.
 */
class FocusLead(private val post: (delayMs: Long, block: () -> Unit) -> Unit) {
    private val stops = AtomicInteger()
    private val lock = Any()
    // The lines waiting out a lead, in the order asked; empty when nothing waits.
    private val waiting = ArrayList<() -> Unit>()

    /** Drop every line still waiting for its lead. */
    fun stop() {
        synchronized(lock) {
            stops.incrementAndGet()
            waiting.clear()
        }
    }

    /** Run [go] at once when focus was already held ([fresh] false) and no line is waiting, else
     *  after [leadMs] (behind the lines already waiting) unless [stop] was called in between. */
    fun run(fresh: Boolean, leadMs: Long, go: () -> Unit) {
        val mark = synchronized(lock) {
            if (waiting.isNotEmpty()) {
                waiting += go
                return
            }
            if (!fresh) null else stops.get().also { waiting += go }
        }
        if (mark == null) {
            go()
            return
        }
        post(leadMs) {
            val due = synchronized(lock) {
                if (stops.get() != mark) return@post
                waiting.toList().also { waiting.clear() }
            }
            due.forEach { it() }
        }
    }
}
