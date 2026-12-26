package app.vela.core.source

import app.vela.core.util.AtomicFiles
import java.io.File

/**
 * Which outside sites are left alone for now. A site that fails [FAILURES] times in a row is not asked for ten minutes, then an hour, then a
 * day, until it answers again; one that refuses for an hour at least, then a day. The record is kept in a file, so a restart does not start over.
 */
object SourceHealth {
    enum class Site {
        WANDERLOG, YANDEX, KAYAK, TRIPADVISOR, FRESHA, NAVER, KAKAO, TRIP, KOMOOT,
        AFFLUENCES, CRUNCH, MAGICLINE, FITX,
        JUSTEAT, FIRMY, CALOO, JALAN, OPENRICE, GREATSCHOOLS, CMS, ONTHESNOW, SAFARIBOOKINGS, MASSTIMES, BEACHSAFE, COMMONS,
        FUELIT, FUELFR, FUELAT, FUELHR, FUELSI, FUELMX, FUELCL, FUELDK, FUELWA, PETROLSPY,
        PARKWHIZ, SPOTHERO, PARKPARIS, PARKGENT, PARKBASEL, PARKBOLOGNA, PARKNANTES, PARKSTRASBOURG,
    }

    private data class State(val failures: Int = 0, val openUntilMs: Long = 0L, val pauses: Int = 0)

    private const val FAILURES = 3
    private val PAUSES = longArrayOf(10 * 60_000L, 60 * 60_000L, 24 * 60 * 60_000L)

    private val states = HashMap<Site, State>()
    private var file: File? = null

    /** Keeps the record in [f], and takes over what is in it. A damaged file counts as empty. */
    @Synchronized
    fun keepIn(f: File) {
        file = f
        for (line in runCatching { f.readLines() }.getOrDefault(emptyList())) runCatching {
            val (name, fails, until, pauses) = line.split(' ')
            val s = Site.valueOf(name)
            if (s !in states) states[s] = State(fails.toInt(), until.toLong(), pauses.toInt())
        }
    }

    private fun save() {
        val lines = states.entries.joinToString("\n") { (s, st) -> "${s.name} ${st.failures} ${st.openUntilMs} ${st.pauses}" }
        file?.let { runCatching { it.parentFile?.mkdirs(); AtomicFiles.writeText(it, lines) } }
    }

    /** A pause that ends later than the longest one could is a clock that was set back: not held to it. */
    @Synchronized
    fun canTry(site: Site, nowMs: Long): Boolean {
        val st = states[site] ?: return true
        return nowMs >= st.openUntilMs || st.openUntilMs - nowMs > PAUSES.last()
    }

    @Synchronized
    fun recordSuccess(site: Site) { if (states.remove(site) != null) save() }

    /** [hardBlock]: the site refused, which starts the next pause at once, of an hour at least. */
    @Synchronized
    fun recordFailure(site: Site, nowMs: Long, hardBlock: Boolean = false) {
        if (!canTry(site, nowMs)) return // asked before the pause began: one outage is not two
        val prev = states[site] ?: State()
        val n = prev.failures + 1
        val pause = if (hardBlock) maxOf(prev.pauses, 1) else prev.pauses
        states[site] = if (!hardBlock && n < FAILURES) State(n, 0L, prev.pauses)
        else State(0, nowMs + PAUSES[pause.coerceIn(0, PAUSES.size - 1)], pause + 1)
        save()
    }

    @Synchronized
    fun failuresOf(site: Site): Int = states[site]?.failures ?: 0

    @Synchronized
    internal fun reset() { states.clear(); file = null }
}
