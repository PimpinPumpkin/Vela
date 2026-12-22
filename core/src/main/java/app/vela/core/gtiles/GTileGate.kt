package app.vela.core.gtiles

/** When asking for tiles stops by itself. What is on the map and on the phone stays. Times in ms. */
class GTileGate(@Volatile var closedUntil: Long = 0L) {
    private var fails = 0

    fun open(now: Long) = now >= closedUntil

    fun answered() { fails = 0 }

    fun reopen() { closedUntil = 0L; fails = 0 }

    /** No answer, or one that cannot be read: a short wait, and half an hour after the third in a row. */
    fun failed(now: Long) { if (++fails >= 3) { fails = 0; closedUntil = now + HOUR / 2 } else closedUntil = now + 15_000L * fails }

    /** Google said no (403, 429, its "sorry" page, a consent wall): nothing is asked for an hour, and nothing is tried another way. */
    fun refused(now: Long) { closedUntil = now + HOUR }

    /** The format number is retired (410) and the Maps page names no newer one. */
    fun retired(now: Long) { closedUntil = now + 6 * HOUR }

    companion object { const val HOUR = 3_600_000L }
}
