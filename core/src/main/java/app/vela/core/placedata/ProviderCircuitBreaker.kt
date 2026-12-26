package app.vela.core.placedata

/**
 * Leaves a source alone while it does not answer: after two failures in a row it is not asked for 2 minutes, then 10, then
 * 30, and the first answer clears that. The other sources go on meanwhile. Kept in memory only.
 */
object ProviderCircuitBreaker {
    enum class Source {
        APPLE_SEARCH,
        APPLE_SSR,
        APPLE_MAPKIT,
        BING,
        DUCKDUCKGO,
    }

    private data class State(val failures: Int = 0, val openUntilMs: Long = 0L)

    private const val FIRST_BACKOFF_MS = 2 * 60_000L
    private const val SECOND_BACKOFF_MS = 10 * 60_000L
    private const val MAX_BACKOFF_MS = 30 * 60_000L

    private val states = HashMap<Source, State>()

    @Synchronized
    fun canTry(source: Source, nowMs: Long = System.currentTimeMillis()): Boolean {
        val st = states[source] ?: return true
        return nowMs >= st.openUntilMs
    }

    @Synchronized
    fun recordSuccess(source: Source) {
        states.remove(source)
    }

    /** A failure of [source]: the second one in a row opens the pause, and each later one lengthens it. */
    @Synchronized
    fun recordFailure(source: Source, nowMs: Long = System.currentTimeMillis()) {
        val prev = states[source] ?: State()
        val fails = prev.failures + 1
        val delayMs = when {
            fails < 2 -> 0L
            fails == 2 -> FIRST_BACKOFF_MS
            fails == 3 -> SECOND_BACKOFF_MS
            else -> MAX_BACKOFF_MS
        }
        states[source] = State(fails, if (delayMs > 0L) nowMs + delayMs else prev.openUntilMs)
    }

    /**
     * [inner] for Apple's `/data/search`, with each outcome recorded. Any reply is a success, since "no match"
     * is a normal answer. No reply is one plain failure: [PlaceHttp] carries no HTTP status, so a network
     * blip cannot be told from a refusal.
     */
    fun appleSearch(inner: PlaceHttp, nowMs: Long = System.currentTimeMillis()): PlaceHttp = PlaceHttp { req ->
        inner.fetch(req).also {
            if (it == null) recordFailure(Source.APPLE_SEARCH, nowMs) else recordSuccess(Source.APPLE_SEARCH)
        }
    }

    @Synchronized
    fun failuresOf(source: Source): Int = states[source]?.failures ?: 0

    @Synchronized
    fun reset() {
        states.clear()
    }
}
