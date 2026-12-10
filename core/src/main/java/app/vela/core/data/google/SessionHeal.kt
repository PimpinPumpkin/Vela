package app.vela.core.data.google

import app.vela.core.config.Calibration
import app.vela.core.config.CalibrationStore
import java.util.concurrent.atomic.AtomicInteger

/**
 * A new Google session when Google answers a request the session serves with HTTP 400 (SPEC 3.6,
 * Sessions). Google can answer every request of one session with 400 while a new session on the
 * same phone and network is answered, and nothing else ends that session before the user starts a
 * new one by hand. The request that got the 400 starts a new session the way Settings > Privacy >
 * "Start a new session now" does ([startNew]) and is asked once more. At most one new session per
 * [gapMs]; a 400 on the second ask, or within the gap, is a failed reply as before.
 */
object SessionHeal {
    /** Minutes between two new sessions started after a 400. */
    const val GAP_MIN = 10.0

    /** Switch `sessionHeal400`, on. Off, a 400 is a failed reply and nothing is asked again. */
    fun on(c: Calibration = CalibrationStore.latest): Boolean = c.tune("sessionHeal400", 1.0) >= 0.5

    /** Dial `sessionHealGapMin`, 1 to 1440. */
    fun gapMs(c: Calibration = CalibrationStore.latest): Long =
        (c.tune("sessionHealGapMin", GAP_MIN).coerceIn(1.0, 1440.0) * 60_000).toLong()

    /** Starts a new session the way the Settings button does: the app points it at
     *  `SessionRotation.startNewNow`. Null empties only the app's cookie jar (the caller's). */
    @Volatile var startNew: (() -> Unit)? = null

    /** Which session is current. It changes with every new session, by hand or after a 400, and
     *  `GoogleSession.ensure` opens the start page again for each. */
    private val epoch = AtomicInteger()

    fun epoch(): Int = epoch.get()

    /** A new session began (the Settings button and [after400]). */
    fun began() {
        epoch.incrementAndGet()
    }

    /** New sessions started after a 400 in this process. */
    val count = AtomicInteger()

    /** When the last one was started, on [now]'s clock; null for none. */
    @Volatile private var healedAt: Long? = null

    /** Monotonic milliseconds. */
    fun now(): Long = System.nanoTime() / 1_000_000

    enum class Step {
        /** A failed reply, as before. */
        NONE,
        /** A new session began after this request went out: ask once more on it. */
        AGAIN,
        /** This 400 started a new session ([renew] ran): ask once more. */
        RENEWED,
    }

    /**
     * A request sent while [epoch] was [sentOn] got HTTP 400. [renew] empties the caller's jar when
     * there is no [startNew]; it runs under this object's lock, so a request that got its 400 at
     * the same moment waits and then asks on the new session instead of reading as drift.
     */
    @Synchronized
    fun after400(sentOn: Int, renew: () -> Unit, at: Long = now(), c: Calibration = CalibrationStore.latest): Step {
        if (!on(c)) return Step.NONE
        if (epoch.get() != sentOn) return Step.AGAIN
        val last = healedAt
        if (last != null && at - last < gapMs(c)) return Step.NONE
        healedAt = at
        runCatching { startNew?.invoke() ?: renew() }
        began()
        count.incrementAndGet()
        return Step.RENEWED
    }

    /** Forgets the last new session and the count (tests). */
    fun clear() {
        healedAt = null
        count.set(0)
    }
}
