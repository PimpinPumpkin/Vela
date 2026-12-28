package app.vela.core.data.google

import app.vela.core.config.CalibrationStore
import app.vela.core.data.google.BrowserHeaders.browserHeaders
import app.vela.core.di.ResettableCookieJar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Cookie warming for the per-user session.
 *
 * Calibration (2026-06-15) showed that both the search and directions endpoints
 * need NO per-user token — only ordinary cookies. So this is deliberately tiny:
 * a single GET of the maps home page so the shared OkHttp cookie jar picks up
 * Google's consent/NID cookies, after which the data requests behave like one
 * logged-out browser. No API key, no extracted token — that's what keeps Vela
 * on the NewPipe footing.
 *
 * The GET is made once per session: at the first request after launch, and again after a new
 * session starts ([SessionHeal.epoch]: Settings > Privacy "Start a new session now", or a 400).
 *
 * In consent-gated regions (much of the EU) a cookieless GET would redirect to a
 * consent wall; the shared cookie jar (SessionCookieJar) pre-seeds SOCS so it does
 * not. The jar is on disk, so this GET joins the session earlier launches used. Posting the consent form is left for the case
 * where reports show the wall persisting anyway.
 */
@Singleton
class GoogleSession @Inject constructor(
    private val http: OkHttpClient,
    private val calibration: CalibrationStore,
) {
    /** The [SessionHeal.epoch] the start page was last opened for; -1 before the first. */
    @Volatile
    private var warmedOn = -1
    private val lock = Any()

    suspend fun ensure() {
        if (warmedOn == SessionHeal.epoch()) return
        withContext(Dispatchers.IO) { warm() }
    }

    /** [ensure] on the calling thread, which may block on the network. A request that waits for
     *  one already under way does not send its own. */
    fun warm() {
        synchronized(lock) {
            val epoch = SessionHeal.epoch()
            if (warmedOn == epoch) return
            runCatching {
                val cal = calibration.current()
                // A real first navigation to maps.google.com: document dest, no Referer,
                // Sec-Fetch-Site "none". The data RPCs that follow use browserXhrHeaders instead.
                val req = Request.Builder()
                    .url(cal.sessionWarmUrl)
                    .browserHeaders(cal.userAgent, cal.secChUa)
                    .build()
                http.newCall(req).execute().use { it.body?.string() }
            }
            warmedOn = epoch
        }
        // One page load for a session that never ran Google's page script.
        runCatching { pageBootstrap?.invoke() }
    }

    /** Empties the app's cookie jar, for a new session when the app has set no
     *  [SessionHeal.startNew]. */
    fun emptyJar() {
        (http.cookieJar as? ResettableCookieJar)?.reset()
    }

    companion object {
        /** Set by the app (`web/SessionBootstrap`) and asked after every start page. Must not block. */
        @Volatile var pageBootstrap: (() -> Unit)? = null
    }
}
