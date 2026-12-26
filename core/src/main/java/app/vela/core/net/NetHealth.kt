package app.vela.core.net

import okhttp3.Interceptor
import okhttp3.Response

/**
 * Proof of a working connection from Vela's own traffic (user 2026-10-03, "thinks it's offline
 * randomly"). Android's view of the network can say "none" while requests are getting through:
 * an app whose network is briefly blocked (backgrounding, doze, app standby) is handed no active
 * network at all. Any HTTP response, whatever its status, means the internet answered, so the
 * offline latch trusts this over the system's word for [FRESH_MS], unless a request has failed to reach its host since.
 */
object NetHealth {
    const val FRESH_MS = 15_000L

    @Volatile var lastResponseMs = 0L
        private set

    /** Called on every response; the view model clears a latched offline flag from here. */
    @Volatile var onResponse: (() -> Unit)? = null

    /** The last request that could not reach its host at all (no route, DNS, refused, timeout). */
    @Volatile var lastUnreachableMs = 0L
        private set

    /** A response in the last [FRESH_MS] and no unreachable host since: real offline (a failure
     *  after the last answer) is never hidden by stale success. */
    fun recentlyOnline(now: Long = System.currentTimeMillis()): Boolean =
        now - lastResponseMs < FRESH_MS && lastResponseMs > lastUnreachableMs

    /** A request that fails after this long counts as not reaching its host, whatever the
     *  exception: a dropped packet ends in the client's call timeout, which OkHttp reports as a
     *  plain `InterruptedIOException`, not a connect failure. */
    const val SLOW_FAIL_MS = 5_000L

    /** How long a failure with nothing answered since keeps [linkDown] true. */
    const val LINK_DOWN_HOLD_MS = 120_000L

    /** Vela's own requests are failing and nothing has answered since: the system says online,
     *  but a firewall, a dead hotspot or a captive network stops every host. Planning a route
     *  and searching then answer from the downloaded region after a short wait (SPEC 7.4). */
    fun linkDown(now: Long = System.currentTimeMillis()): Boolean =
        lastUnreachableMs > lastResponseMs && lastUnreachableMs > networkChangedMs &&
            now - lastUnreachableMs < LINK_DOWN_HOLD_MS

    /** When the system last handed over a new default network. Failures before it say nothing
     *  about the new one, so [linkDown] ignores them. */
    @Volatile var networkChangedMs = 0L
        private set

    fun networkChanged(now: Long = System.currentTimeMillis()) { networkChangedMs = now }

    /** How long until [recentlyOnline] could turn false by age alone. */
    fun freshForMs(now: Long = System.currentTimeMillis()): Long = (FRESH_MS - (now - lastResponseMs)).coerceAtLeast(0L)

    fun record() {
        lastResponseMs = System.currentTimeMillis()
        onResponse?.invoke()
    }

    /** A failed request that says the host was not reached: no address, refused, no route, a
     *  connect or read timeout, or any failure after [SLOW_FAIL_MS]. */
    internal fun unreachable(e: java.io.IOException, tookMs: Long): Boolean =
        e is java.net.UnknownHostException || e is java.net.ConnectException ||
            e is java.net.NoRouteToHostException || e is java.net.SocketTimeoutException ||
            tookMs >= SLOW_FAIL_MS

    internal fun noteUnreachable(now: Long = System.currentTimeMillis()) { lastUnreachableMs = now }

    /** Outermost interceptor on an HTTP client: records every response that comes back. */
    val interceptor = Interceptor { chain ->
        val askedMs = System.currentTimeMillis()
        val r: Response = try {
            chain.proceed(chain.request())
        } catch (e: java.io.IOException) {
            val now = System.currentTimeMillis()
            if (unreachable(e, now - askedMs)) noteUnreachable(now)
            throw e
        }
        record()
        r
    }
}
