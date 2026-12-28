package app.vela.core.net

import app.vela.core.di.InMemoryCookieJar
import app.vela.core.di.ResettableCookieJar
import okhttp3.Cookie
import okhttp3.HttpUrl

/**
 * A cookie store keyed by URL, the shape of `android.webkit.CookieManager` (the app's
 * implementation wraps it; tests use a map). [get] answers the `Cookie` header value for a URL
 * ("a=1; b=2"), [set] takes one `Set-Cookie` value.
 */
interface CookieStore {
    fun get(url: String): String?
    fun set(url: String, setCookie: String)
    fun flush()
    fun removeAll()
}

/**
 * The one Google session. Every Google request, plain or from a hidden page, reads and writes the same
 * cookies: the WebView's own store on disk, once the app installs it in [store]. So the session a page
 * gets is the one searches use, and it survives a restart.
 *
 * Only Google hosts ([persists]) go to the store. Every other host keeps a jar in memory, so the
 * WebView's store holds Google alone. With no store (unit tests, a phone whose WebView does not load)
 * everything stays in memory.
 *
 * Consent: `SOCS` is seeded for google.com when the store has none, because a request without it is sent
 * to consent.google.com in the EU, and a `CONSENT` that Google sets back to pending is not taken.
 * Writes reach the disk at most every [FLUSH_EVERY_MS] and when the app goes to the background ([flush]).
 */
class SessionCookieJar(
    private val persists: (String) -> Boolean = { GoogleUsage.isGoogle(it) },
    private val clock: () -> Long = System::currentTimeMillis,
) : ResettableCookieJar {
    @Volatile var store: CookieStore? = null
    private val memory = InMemoryCookieJar(clock)
    @Volatile private var lastFlush = 0L

    private fun storeFor(url: HttpUrl): CookieStore? = store?.takeIf { persists(url.host) }

    /** A store that throws (no WebView on the phone, a WebView mid-update) is dropped for the
     *  process, so the session falls back to memory instead of going out cookieless. */
    private fun broken(e: Throwable) { store = null; storeFailure = e.toString() }
    @Volatile var storeFailure: String? = null
        private set

    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        val s = storeFor(url) ?: return memory.loadForRequest(url)
        val raw = try { s.get(url.toString()) } catch (e: Throwable) { broken(e); return memory.loadForRequest(url) }
        val have = raw?.split(';')?.mapNotNull { Cookie.parse(url, it.trim()) }.orEmpty()
        val seed = consentIfMissing(url, have)
        if (seed.isNotEmpty()) runCatching { s.set("https://www.google.com", "SOCS=$SOCS; path=/; domain=.google.com; max-age=$SOCS_MAX_AGE_S; secure") }
        return have + seed
    }

    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        // Never let Google downgrade a recorded consent to a PENDING value.
        val incoming = cookies.filterNot { it.name == "CONSENT" && !it.value.startsWith("YES") }
        if (incoming.isEmpty()) return
        val s = storeFor(url) ?: return memory.saveFromResponse(url, incoming)
        try {
            incoming.forEach { c -> s.set(url.toString(), c.toString()) }
        } catch (e: Throwable) {
            broken(e)
            memory.saveFromResponse(url, incoming)
            return
        }
        val now = clock()
        if (now - lastFlush >= FLUSH_EVERY_MS) { lastFlush = now; runCatching { s.flush() } }
    }

    /** Writes everything to disk now (the app calls this when it goes to the background). */
    fun flush() { runCatching { store?.flush() } }

    /** "Start a new Google session now": both halves empty, consent seeded again on next use. */
    override fun reset() {
        memory.reset()
        runCatching { store?.removeAll(); store?.flush() }
    }

    private fun consentIfMissing(url: HttpUrl, have: List<Cookie>): List<Cookie> =
        if (url.host.endsWith("google.com") && have.none { it.name == "SOCS" }) {
            listOf(Cookie.Builder().domain("google.com").name("SOCS").value(SOCS).path("/").build())
        } else emptyList()

    companion object {
        /** The one jar: the OkHttp client's, the Cronet transport's and the WebView proxy's. */
        val shared = SessionCookieJar()
        const val SOCS = "CAESHAgBEhIaAB"
        private const val SOCS_MAX_AGE_S = 400L * 24 * 3600
        const val FLUSH_EVERY_MS = 30_000L
    }
}
