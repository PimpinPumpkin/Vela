package app.vela.core.data.camera

/** One observed new picture: when the poll that found it finished, and the server's Last-Modified when it sent one (server clock). */
data class CameraChange(val arrivalMs: Long, val lastModifiedMs: Long? = null, val afterBreak: Boolean = false)

/**
 * When to ask a still camera for its next picture. The period comes from the gaps between ARRIVAL times of new
 * pictures (a server's Last-Modified is not trusted: some send the response time). Until the last three gaps agree
 * (within [LOCK_TOLERANCE_MS] or 15%), polling is steady at a third to a half of the shortest gap seen, which always
 * sees every publish once the interval is below the true period and so cannot lock onto a wrong, slower period.
 * Once the gaps agree the poll window opens [EARLY_MS] before the next expected arrival and retries every few
 * seconds, so each picture is found within seconds of its publish; between windows it still samples at half the
 * period (never skipping a whole period), so a faster source breaks the lock at once. Never waits longer than the
 * learned period. Pure: no clock, no Android.
 */
object CameraSchedule {
    const val MIN_GAP_MS = 2_000L
    const val RETRY_MIN_MS = 4_000L
    const val RETRY_MAX_MS = 15_000L
    const val EARLY_MS = 8_000L
    const val STEADY_MIN_MS = 10_000L
    const val STEADY_MAX_MS = 45_000L
    const val LOCK_TOLERANCE_MS = 10_000L
    const val KEEP = 8

    /** The gaps between consecutive arrivals, oldest first (empty with fewer than two changes); a gap across an off-screen break is dropped. */
    fun gaps(changes: List<CameraChange>): List<Long> {
        val c = changes.takeLast(KEEP)
        if (c.size < 2) return emptyList()
        return (1 until c.size).filter { !c[it].afterBreak }.map { c[it].arrivalMs - c[it - 1].arrivalMs }.filter { it > 0 }
    }

    private fun lastGaps(changes: List<CameraChange>) = gaps(changes).takeLast(3)

    /** True once the last three gaps agree, so the next arrival can be predicted. */
    fun isLocked(changes: List<CameraChange>): Boolean {
        val g = lastGaps(changes)
        if (g.size < 3) return false
        return g.max() - g.min() <= maxOf(LOCK_TOLERANCE_MS, g.average().toLong() * 15 / 100)
    }

    /** The learned publish period (mean of the last three gaps), or null while unknown. */
    fun periodMs(changes: List<CameraChange>): Long? {
        val g = lastGaps(changes)
        return if (g.isEmpty()) null else g.average().toLong()
    }

    /** The steady interval while the phase is unknown: a half of the shortest recent gap, else half the stated refresh. */
    fun steadyMs(changes: List<CameraChange>, refreshS: Int): Long {
        val g = gaps(changes)
        return if (g.isEmpty()) (refreshS * 500L).coerceIn(STEADY_MIN_MS, 30_000L)
        else (g.min() / 2).coerceIn(STEADY_MIN_MS, STEADY_MAX_MS)
    }

    /** The absolute time (ms) of the next poll, given that a poll has just finished at [nowMs]. */
    fun nextPollAt(changes: List<CameraChange>, nowMs: Long, refreshS: Int): Long {
        val steady = steadyMs(changes, refreshS)
        if (!isLocked(changes)) return nowMs + steady
        val period = periodMs(changes) ?: return nowMs + steady
        val last = changes.last().arrivalMs
        val early = minOf(EARLY_MS, period / 4)
        // Roll forward over missed beats (the app was away), but keep waiting for a late one for most of a period.
        var k = 1
        while (last + k * period + (period * 9 / 10) < nowMs && k < 10_000) k++
        if (k > 3) return nowMs + steady.coerceAtMost(period) // phase is stale: relearn by steady polling
        val open = last + k * period - early
        if (nowMs < open) return minOf(open, nowMs + (period / 2).coerceIn(STEADY_MIN_MS, STEADY_MAX_MS)).coerceAtLeast(nowMs + MIN_GAP_MS)
        val late = nowMs - open
        val retry = (late / 3).coerceIn(RETRY_MIN_MS, minOf(RETRY_MAX_MS, maxOf(RETRY_MIN_MS, period / 4)))
        return nowMs + minOf(retry, period)
    }
}

/** Keeps the changes a session has seen and answers [CameraSchedule.nextPollAt] for it. */
class PublishTracker {
    private val seen = ArrayList<CameraChange>()
    val changes: List<CameraChange> get() = seen

    private var broken = false

    /** The app went off screen: the next change's gap is not a period. */
    fun markAway() { broken = true }

    fun observe(arrivalMs: Long, lastModifiedMs: Long?) {
        seen.add(CameraChange(arrivalMs, lastModifiedMs, broken && seen.isNotEmpty()))
        broken = false
        while (seen.size > CameraSchedule.KEEP) seen.removeAt(0)
    }

    fun nextPollAt(nowMs: Long, refreshS: Int): Long = CameraSchedule.nextPollAt(seen, nowMs, refreshS)
}

/**
 * The total storage cap across every camera's cached pictures: when the sum passes [maxBytes], the oldest pictures
 * (by capture time) of any camera go first. Pure; the collector applies the answer to the files.
 */
object CameraStoreCap {
    const val TOTAL_MAX_BYTES = 100L * 1024 * 1024

    data class Entry(val owner: String, val name: String, val atMs: Long, val bytes: Long)

    fun evict(entries: List<Entry>, maxBytes: Long = TOTAL_MAX_BYTES): List<Entry> {
        var total = entries.sumOf { it.bytes }
        if (total <= maxBytes) return emptyList()
        val out = ArrayList<Entry>()
        for (e in entries.sortedBy { it.atMs }) {
            if (total <= maxBytes) break
            out.add(e); total -= e.bytes
        }
        return out
    }
}

/** The cache file name of a frame, `<capture ms>_<hash as unsigned hex>.jpg`, and its inverse. */
object FrameFileName {
    fun format(atMs: Long, hash: Long): String = "${atMs}_${java.lang.Long.toHexString(hash)}.jpg"

    /** The capture time and hash, or null for a name that is not a frame file. The hash must parse UNSIGNED: half of them have the top bit set. */
    fun parse(name: String): Pair<Long, Long>? {
        if (!name.endsWith(".jpg")) return null
        val parts = name.removeSuffix(".jpg").split('_')
        if (parts.size != 2) return null
        val at = parts[0].toLongOrNull() ?: return null
        val h = runCatching { java.lang.Long.parseUnsignedLong(parts[1], 16) }.getOrNull() ?: return null
        return at to h
    }
}
