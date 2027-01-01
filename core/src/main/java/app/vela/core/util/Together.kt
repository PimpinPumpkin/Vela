package app.vela.core.util

import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Lets things that were asked for together arrive together. A map tile that is ready first waits
 * for the others of its level that are still being made, at most [longestMs] after the first one was
 * ready, so a level's roads come in over the whole screen and not one square at a time.
 *
 * [onGo] runs once for each party that has something to show, before anyone in it is let go, with the
 * party's level, its members and the time it began ([System.nanoTime]). It must be quick.
 */
class Together<K>(private val longestMs: () -> Long, private val onGo: (level: Int, members: List<K>, beganNs: Long) -> Unit = { _, _, _ -> }) {
    private class Party<K> {
        val beganNs = System.nanoTime()
        val members = ArrayList<K>()
        var making = 0
        var untilNs = 0L
        var gone = false
    }

    private val lock = ReentrantLock()
    private val changed = lock.newCondition()
    private val open = HashMap<Int, Party<K>>()

    /** Runs [make] and returns what it made once the party of [level] goes. A failure returns at
     *  once and is waited for by nobody. */
    fun <T> make(level: Int, who: K, make: () -> T): T {
        val party = lock.withLock { open.getOrPut(level) { Party() }.also { it.making++ } }
        val made = runCatching(make)
        lock.withLock {
            party.making--
            if (made.isSuccess) {
                party.members += who
                if (party.untilNs == 0L) party.untilNs = System.nanoTime() + longestMs().coerceAtLeast(0) * 1_000_000
            }
            if (party.making == 0) go(level, party)
            while (made.isSuccess && !party.gone) {
                val left = party.untilNs - System.nanoTime()
                if (left <= 0) go(level, party) else changed.awaitNanos(left)
            }
        }
        return made.getOrThrow()
    }

    /** With [lock] held. Who asks from here on is in the next party. */
    private fun go(level: Int, party: Party<K>) {
        if (party.gone) return
        party.gone = true
        if (open[level] === party) open.remove(level)
        if (party.members.isNotEmpty()) onGo(level, party.members.toList(), party.beganNs)
        changed.signalAll()
    }
}
