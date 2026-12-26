package app.vela.core.data.camera

import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/**
 * Cameras whose operator answers only from inside its own country (SPEC 4.9c). The hosts come from the `region=<country>` rows of
 * `tools/cameras/host-rules.csv` (written to `region-hosts.tsv` by the build). For these hosts nothing here knows where the user is: the only
 * signal is a request to a listed host that fails by timeout or connection failure. A listed host that answers is shown normally.
 * A row marked `~geo` is the other rule, [shownIn].
 */
object CameraRegion {
    data class Entry(val host: String, val cc: String, val date: String)

    class Table(entries: List<Entry>) {
        private val byHost = entries.associateBy { it.host.lowercase() }
        val size: Int get() = byHost.size

        /** The entry for the host of [url] (a port is ignored), or null when the host is not region-limited. */
        fun lookup(url: String): Entry? {
            val host = Regex("^https?://(?:[^/?#@]*@)?([^/?#:]+)", RegexOption.IGNORE_CASE).find(url)?.groupValues?.get(1)?.lowercase() ?: return null
            return byHost[host]
        }
    }

    /**
     * Whether a camera is offered: [home] is the only country it plays in ("" = anywhere). The phone's network or SIM names the country it
     * is in, or else its position does; [position] is asked only when neither of the two is [home].
     */
    fun shownIn(home: String, network: String?, sim: String?, position: () -> String?): Boolean =
        home.isEmpty() || home.equals(network, true) || home.equals(sim, true) || home.equals(position(), true)

    /** `host<TAB>country<TAB>date` per line; `#` lines and malformed lines are skipped. */
    fun parse(text: String): Table = Table(
        text.lineSequence().filter { it.isNotBlank() && !it.startsWith("#") }.mapNotNull { l ->
            val f = l.split('\t')
            if (f.size >= 2 && f[0].isNotBlank() && f[1].length == 2) Entry(f[0].trim(), f[1].trim().uppercase(), f.getOrElse(2) { "" }.trim()) else null
        }.toList(),
    )

    private const val RESOURCE = "/app/vela/core/data/camera/region-hosts.tsv"

    val table: Table by lazy {
        parse(runCatching { CameraRegion::class.java.getResourceAsStream(RESOURCE)?.use { it.readBytes().toString(Charsets.UTF_8) } }.getOrNull().orEmpty())
    }

    /** What a request to a camera's host came to. Only [TIMEOUT] and [CONNECT_FAILED] can mean "blocked from here". */
    enum class Outcome { OK, TIMEOUT, CONNECT_FAILED, HTTP_ERROR, NOT_IMAGE, OTHER }

    /** The outcome of a request that threw: a timeout or a refused / unreachable connection; a TLS fault, an unknown host or a cancelled call is [Outcome.OTHER]. */
    fun outcomeOf(e: Throwable): Outcome = when {
        e is SSLException || e is UnknownHostException -> Outcome.OTHER
        e is SocketTimeoutException || e is java.io.InterruptedIOException -> Outcome.TIMEOUT
        e.message?.equals("Canceled", ignoreCase = true) == true -> Outcome.OTHER
        e is java.io.IOException -> Outcome.CONNECT_FAILED
        else -> Outcome.OTHER
    }

    enum class Verdict { LIMITED, CLEAR, NONE }

    /** [LIMITED]: mark the camera; [CLEAR]: the listed host answered, show it normally; [NONE]: an ordinary failure (or a host not listed). */
    fun verdict(entry: Entry?, outcome: Outcome): Verdict = when {
        entry == null -> Verdict.NONE
        outcome == Outcome.TIMEOUT || outcome == Outcome.CONNECT_FAILED -> Verdict.LIMITED
        outcome == Outcome.OK -> Verdict.CLEAR
        else -> Verdict.NONE
    }

    /** Failed cameras of one listed host it takes before the whole host is marked, so one unlucky request does not condemn it. */
    const val HOST_MARK_AT = 2

    /** The country of [url]'s host when that host is in [marked] (a [Ledger.snapshot]), else null. */
    fun ccIn(marked: Map<String, String>, url: String, table: Table = CameraRegion.table): String? =
        table.lookup(url)?.let { marked[it.host.lowercase()] }

    /** The listed hosts marked region-limited this session (host to country), fed by request outcomes. */
    class Ledger(private val table: Table = CameraRegion.table) {
        private val marked = LinkedHashMap<String, String>()
        private val failed = HashMap<String, MutableSet<String>>()

        /**
         * Records [outcome] for [url]; true when the marked set changed. A timeout or connection failure marks the host at once when
         * [internet] says the phone reaches other hosts (the known pattern: only this operator is silent), never while it says the
         * phone is offline, and with no answer (null) after [HOST_MARK_AT] different cameras have failed. One reply clears the mark.
         * [internet] runs only for a failure on a host not yet marked, outside the ledger's lock (it may probe the network).
         */
        fun report(url: String, outcome: Outcome, internet: () -> Boolean? = { null }): Boolean {
            val entry = table.lookup(url) ?: return false
            val host = entry.host.lowercase()
            val v = verdict(entry, outcome)
            val net = if (v == Verdict.LIMITED && ccIn(snapshot(), url, table) == null) internet() else null
            return apply(host, entry.cc, url, v, net)
        }

        @Synchronized
        private fun apply(host: String, cc: String, url: String, v: Verdict, net: Boolean?): Boolean = when (v) {
            Verdict.LIMITED -> {
                val seen = failed.getOrPut(host) { HashSet() }
                seen.add(url)
                (net == true || (net == null && seen.size >= HOST_MARK_AT)) && marked.put(host, cc) == null
            }
            Verdict.CLEAR -> { failed.remove(host); marked.remove(host) != null }
            Verdict.NONE -> false
        }

        @Synchronized fun ccFor(url: String): String? = ccIn(marked, url, table)
        @Synchronized fun snapshot(): Map<String, String> = LinkedHashMap(marked)
    }
}
